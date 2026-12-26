package ru.miacomsoft.cv60.remote;

import android.content.Context;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

import ru.miacomsoft.cv60.AppSettings;
import ru.miacomsoft.cv60.camera.CameraResolution;
import ru.miacomsoft.cv60.camera.CameraSession;
import ru.miacomsoft.cv60.h264.H264NalUtils;
import ru.miacomsoft.cv60.sensors.MetadataStore;
import ru.miacomsoft.cv60.sensors.PanoMetadata;
import ru.miacomsoft.cv60.sensors.PoseSnapshot;

/**
 * External server integration:
 *
 * <ul>
 *   <li>TCP stream (video + audio) on videoHost:videoPort</li>
 *   <li>JSON-lines telemetry on telemetryHost:telemetryPort</li>
 *   <li>HTTP command polling + statuses + uploads on commandBaseUrl</li>
 * </ul>
 *
 * Protocols are deliberately small and documented in README.md.  Every
 * connection loop retries after a failure, so the device reconnects by itself.
 */
public final class RemoteLink implements AacAudioCapture.Sink {
    private static final String TAG = "CV60-Remote";
    private static final int VIDEO_QUEUE = 120;
    private static final int AUDIO_QUEUE = 240;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final long RECONNECT_DELAY_MS = 2000;

    private final AppSettings settings;
    private final File mediaDirectory;
    private final CameraSession session;
    private final String deviceName;
    private final ArrayBlockingQueue<OutboundVideo> videoQueue =
            new ArrayBlockingQueue<>(VIDEO_QUEUE);
    private final ArrayBlockingQueue<OutboundAudio> audioQueue =
            new ArrayBlockingQueue<>(AUDIO_QUEUE);
    private final Object captureMonitor = new Object();
    private final AacAudioCapture audioCapture;

    private volatile boolean running;
    private volatile Socket videoSocket;
    private volatile Socket telemetrySocket;
    private Thread videoThread;
    private Thread telemetryThread;
    private Thread commandThread;

    private int photoSeq;
    private File lastPhotoFile;
    private int recordStartSeq;
    private File lastRecordingStartFile;
    private int recordStopSeq;
    private File lastRecordingStopFile;

    public RemoteLink(Context context, AppSettings settings, File mediaDirectory,
                      CameraSession session) {
        this.settings = settings;
        this.mediaDirectory = mediaDirectory;
        this.session = session;
        this.deviceName = settings.deviceName;
        this.audioCapture = new AacAudioCapture(context, this);
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        videoThread = new Thread(this::videoLoop, "cv60-remote-video");
        videoThread.setDaemon(true);
        videoThread.start();
        telemetryThread = new Thread(this::telemetryLoop, "cv60-remote-telemetry");
        telemetryThread.setDaemon(true);
        telemetryThread.start();
        commandThread = new Thread(this::commandLoop, "cv60-remote-command");
        commandThread.setDaemon(true);
        commandThread.start();
        if (settings.audioEnabled && !settings.videoHost.trim().isEmpty()
                && settings.videoPort > 0) {
            audioCapture.start();
        }
    }

    public void stop() {
        running = false;
        audioCapture.stop();
        closeQuietly(videoSocket);
        closeQuietly(telemetrySocket);
        Thread current = videoThread;
        if (current != null) {
            current.interrupt();
        }
        current = telemetryThread;
        if (current != null) {
            current.interrupt();
        }
        current = commandThread;
        if (current != null) {
            current.interrupt();
        }
        synchronized (captureMonitor) {
            captureMonitor.notifyAll();
        }
        videoQueue.clear();
        audioQueue.clear();
    }

    public void onVideoFrame(byte[] frame, H264NalUtils.Info info, byte[] sps, byte[] pps) {
        if (!running || frame == null || frame.length == 0) {
            return;
        }
        byte[] copy = new byte[frame.length];
        System.arraycopy(frame, 0, copy, 0, frame.length);
        OutboundVideo packet = new OutboundVideo(copy, info != null && info.idr,
                System.currentTimeMillis(), sps, pps);
        if (!videoQueue.offer(packet)) {
            videoQueue.poll();
            videoQueue.offer(packet);
        }
    }

    public void onPhotoSaved(File file) {
        if (file == null) {
            return;
        }
        synchronized (captureMonitor) {
            photoSeq++;
            lastPhotoFile = file;
            captureMonitor.notifyAll();
        }
    }

    public void onRecordingStarted(File file) {
        if (file == null) {
            return;
        }
        synchronized (captureMonitor) {
            recordStartSeq++;
            lastRecordingStartFile = file;
            captureMonitor.notifyAll();
        }
    }

    public void onRecordingStopped(File file) {
        if (file == null) {
            return;
        }
        synchronized (captureMonitor) {
            recordStopSeq++;
            lastRecordingStopFile = file;
            captureMonitor.notifyAll();
        }
    }

    @Override
    public void onAudioFrame(byte[] adts, long timestampMs) {
        if (!running || adts == null) {
            return;
        }
        OutboundAudio packet = new OutboundAudio(adts, timestampMs);
        if (!audioQueue.offer(packet)) {
            audioQueue.poll();
            audioQueue.offer(packet);
        }
    }

    private void videoLoop() {
        String host = settings.videoHost.trim();
        if (host.isEmpty() || settings.videoPort <= 0) {
            return;
        }
        while (running) {
            Socket socket = new Socket();
            try {
                videoSocket = socket;
                socket.connect(new InetSocketAddress(host, settings.videoPort),
                        CONNECT_TIMEOUT_MS);
                socket.setTcpNoDelay(true);
                OutputStream raw = socket.getOutputStream();
                DataOutputStream output = new DataOutputStream(raw);
                videoQueue.clear();
                audioQueue.clear();
                writeHandshake(output);
                boolean videoStarted = false;
                while (running) {
                    OutboundAudio audio = audioQueue.poll();
                    if (audio != null) {
                        writePacket(output, 2, 0, audio.timestampMs, audio.adts);
                        continue;
                    }
                    OutboundVideo video = videoQueue.poll(60, TimeUnit.MILLISECONDS);
                    if (video == null) {
                        continue;
                    }
                    if (!videoStarted) {
                        if (!video.keyFrame) {
                            continue;
                        }
                        videoStarted = true;
                    }
                    byte[] payload = videoPayload(video);
                    writePacket(output, 1, video.keyFrame ? 1 : 0,
                            video.timestampMs, payload);
                }
            } catch (Exception e) {
                if (running) {
                    Log.w(TAG, "Video link lost: " + e.getMessage());
                }
            } finally {
                closeQuietly(socket);
                if (videoSocket == socket) {
                    videoSocket = null;
                }
            }
            if (running) {
                sleep(RECONNECT_DELAY_MS);
            }
        }
    }

    private void writeHandshake(DataOutputStream output) throws IOException, JSONException {
        JSONObject handshake = new JSONObject();
        handshake.put("protocol", "cv60-stream-v1");
        handshake.put("device", deviceName);
        handshake.put("token", settings.deviceToken);
        handshake.put("video", "h264");
        handshake.put("audio", settings.audioEnabled ? "aac" : "none");
        handshake.put("audioCodec", settings.audioEnabled ? "aac-adts" : "none");
        handshake.put("audioSampleRate", 44100);
        handshake.put("audioChannels", 1);
        handshake.put("width", session.getLiveWidth());
        handshake.put("height", session.getLiveHeight());
        handshake.put("fps", 25);
        handshake.put("timestamp", System.currentTimeMillis());
        output.write((handshake.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        output.flush();
    }

    private byte[] videoPayload(OutboundVideo video) {
        if (!video.keyFrame || (video.sps == null && video.pps == null)) {
            return video.data;
        }
        java.io.ByteArrayOutputStream combined = new java.io.ByteArrayOutputStream(
                video.data.length + 64);
        if (video.sps != null) {
            byte[] sps = H264NalUtils.withStartCode(video.sps);
            if (sps != null) {
                combined.write(sps, 0, sps.length);
            }
        }
        if (video.pps != null) {
            byte[] pps = H264NalUtils.withStartCode(video.pps);
            if (pps != null) {
                combined.write(pps, 0, pps.length);
            }
        }
        combined.write(video.data, 0, video.data.length);
        return combined.toByteArray();
    }

    private static void writePacket(DataOutputStream output, int type, int flags,
                                    long timestampMs, byte[] payload) throws IOException {
        output.writeByte(type);
        output.writeByte(flags);
        output.writeShort(0);
        output.writeInt(payload.length);
        output.writeLong(timestampMs);
        output.write(payload);
        output.flush();
    }

    private void telemetryLoop() {
        String host = settings.telemetryHost.trim();
        if (host.isEmpty() || settings.telemetryPort <= 0) {
            return;
        }
        while (running) {
            Socket socket = new Socket();
            try {
                telemetrySocket = socket;
                socket.connect(new InetSocketAddress(host, settings.telemetryPort),
                        CONNECT_TIMEOUT_MS);
                socket.setTcpNoDelay(true);
                OutputStream output = socket.getOutputStream();
                while (running) {
                    byte[] line = (telemetryJson().toString() + "\n")
                            .getBytes(StandardCharsets.UTF_8);
                    output.write(line);
                    output.flush();
                    sleep(1000);
                }
            } catch (Exception e) {
                if (running) {
                    Log.w(TAG, "Telemetry link lost: " + e.getMessage());
                }
            } finally {
                closeQuietly(socket);
                if (telemetrySocket == socket) {
                    telemetrySocket = null;
                }
            }
            if (running) {
                sleep(RECONNECT_DELAY_MS);
            }
        }
    }

    private JSONObject telemetryJson() throws JSONException {
        JSONObject root = new JSONObject();
        root.put("protocol", "cv60-telemetry-v1");
        root.put("device", deviceName);
        root.put("timestamp", System.currentTimeMillis());
        root.put("cameraRunning", session.isRunning());
        root.put("live", session.isLiveViewStarted());
        root.put("recording", session.isRecording());
        root.put("tourActive", session.isTourActive());
        root.put("width", session.getLiveWidth());
        root.put("height", session.getLiveHeight());
        root.put("localServerPort", session.getServerPort());
        PoseSnapshot pose = session.getPoseSnapshot();
        if (pose != null) {
            root.put("pose", PanoMetadata.poseObject(pose));
            root.put("gpsValid", pose.gpsValid);
            root.put("headingDeg", pose.headingDeg);
            root.put("steps", pose.stepsSinceStart);
            String source;
            if (pose.hasFreshGps()) {
                source = "gps";
            } else if (pose.stepsSinceStart > 0) {
                source = "dead_reckoning";
            } else {
                source = "none";
            }
            root.put("positionSource", source);
        }
        return root;
    }

    private void commandLoop() {
        String base = settings.commandBaseUrl.trim();
        if (base.isEmpty()) {
            return;
        }
        while (running) {
            try {
                JSONObject command = fetchCommand(base);
                if (command == null) {
                    sleep(1500);
                } else {
                    handleCommand(base, command);
                }
            } catch (Exception e) {
                if (running) {
                    Log.w(TAG, "Command loop error: " + e.getMessage());
                }
                sleep(3000);
            }
        }
    }

    private JSONObject fetchCommand(String base) throws IOException, JSONException {
        String url = joinUrl(base, "/api/v1/devices/"
                + encodePath(deviceName) + "/commands/next");
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(10000);
        connection.setRequestMethod("GET");
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("X-CV60-Token", settings.deviceToken);
        try {
            int code = connection.getResponseCode();
            if (code == 204 || code < 200 || code >= 300) {
                return null;
            }
            String body = readFully(connection.getInputStream());
            if (body.trim().isEmpty()) {
                return null;
            }
            JSONObject root = new JSONObject(body);
            JSONObject nested = root.optJSONObject("command");
            if (nested != null) {
                return nested;
            }
            if (root.has("type") && root.has("id")) {
                return root;
            }
            return null;
        } finally {
            connection.disconnect();
        }
    }

    private void handleCommand(String base, JSONObject command) {
        String id = command.optString("id", "");
        String type = command.optString("type", "");
        JSONObject params = command.optJSONObject("params");
        if (params == null) {
            params = new JSONObject();
        }
        postStatus(base, id, "read", null);
        postStatus(base, id, "started", null);
        boolean ok = false;
        String error = null;
        JSONObject result = new JSONObject();
        try {
            result = performCommand(type, params);
            ok = true;
        } catch (Exception e) {
            error = e.getMessage();
            if (error == null || error.isEmpty()) {
                error = e.getClass().getSimpleName();
            }
            Log.w(TAG, "Command " + type + " failed: " + error);
        }
        try {
            JSONObject finished = new JSONObject();
            finished.put("ok", ok);
            if (!ok) {
                finished.put("error", error);
            }
            postStatus(base, id, "finished", finished);
            JSONObject resultBody = new JSONObject();
            resultBody.put("ok", ok);
            if (ok) {
                resultBody.put("result", result);
            } else {
                resultBody.put("error", error);
            }
            postStatus(base, id, "result", resultBody);
        } catch (JSONException e) {
            Log.w(TAG, "Command result encoding failed", e);
        }
    }

    private void postStatus(String base, String commandId, String status,
                            JSONObject extra) {
        if (commandId == null || commandId.isEmpty()) {
            return;
        }
        try {
            String url = joinUrl(base, "/api/v1/devices/"
                    + encodePath(deviceName) + "/commands/"
                    + encodePath(commandId) + "/status");
            JSONObject body = new JSONObject();
            body.put("status", status);
            body.put("timestamp", System.currentTimeMillis());
            if (extra != null) {
                Iterator<String> keys = extra.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    body.put(key, extra.get(key));
                }
            }
            postJson(url, body);
        } catch (Exception e) {
            Log.w(TAG, "Status " + status + " failed: " + e.getMessage());
        }
    }

    private JSONObject performCommand(String type, JSONObject params) throws Exception {
        String normalized = type == null ? "" : type.trim().toLowerCase(Locale.US);
        if (normalized.equals("take_photo") || normalized.equals("photo")
                || normalized.equals("capture_photo")
                || normalized.equals("take_and_send_photo")) {
            boolean upload = normalized.equals("take_and_send_photo")
                    || params.optBoolean("upload", false);
            int resolution = params.optInt("photoResolution",
                    CameraResolution.PHOTO_5376x2688);
            if (resolution != CameraResolution.PHOTO_5376x2688
                    && resolution != CameraResolution.PHOTO_3840x1920) {
                resolution = CameraResolution.PHOTO_5376x2688;
            }
            int before;
            synchronized (captureMonitor) {
                before = photoSeq;
            }
            session.capturePhoto(resolution);
            File photo = waitForPhoto(before, 60000);
            if (photo == null) {
                throw new IOException("Фото не создано");
            }
            JSONObject result = new JSONObject();
            result.put("file", photo.getName());
            File meta = MetadataStore.jsonFileFor(photo);
            result.put("json", meta.getName());
            if (upload) {
                uploadMediaAndMeta(baseCommandBase(), "photo", "photo_meta",
                        photo, meta);
                result.put("uploaded", true);
            }
            return result;
        }
        if (normalized.equals("send_photo") || normalized.equals("upload_photo")) {
            File photo = resolveMediaFile(params, true);
            if (photo == null) {
                throw new IOException("Фото не найдено");
            }
            File meta = MetadataStore.jsonFileFor(photo);
            uploadMediaAndMeta(baseCommandBase(), "photo", "photo_meta", photo, meta);
            JSONObject result = new JSONObject();
            result.put("file", photo.getName());
            result.put("uploaded", true);
            return result;
        }
        if (normalized.equals("start_recording") || normalized.equals("record_start")
                || normalized.equals("start_record")) {
            if (session.isRecording()) {
                throw new IOException("Запись уже ведётся");
            }
            int before;
            synchronized (captureMonitor) {
                before = recordStartSeq;
            }
            session.startRecording();
            File file = waitForRecordingStart(before, 15000);
            if (file == null) {
                throw new IOException("Запись не началась");
            }
            JSONObject result = new JSONObject();
            result.put("file", file.getName());
            return result;
        }
        if (normalized.equals("stop_recording") || normalized.equals("record_stop")
                || normalized.equals("stop_record")
                || normalized.equals("stop_and_send_video")) {
            boolean upload = normalized.equals("stop_and_send_video")
                    || params.optBoolean("upload", false);
            if (!session.isRecording()) {
                throw new IOException("Запись не ведётся");
            }
            int before;
            synchronized (captureMonitor) {
                before = recordStopSeq;
            }
            session.stopRecording();
            File file = waitForRecordingStop(before, 45000);
            if (file == null) {
                throw new IOException("Видео не завершено");
            }
            File meta = MetadataStore.jsonFileFor(file);
            JSONObject result = new JSONObject();
            result.put("file", file.getName());
            result.put("json", meta.getName());
            if (upload) {
                uploadMediaAndMeta(baseCommandBase(), "video", "video_meta",
                        file, meta);
                result.put("uploaded", true);
            }
            return result;
        }
        if (normalized.equals("send_video") || normalized.equals("upload_video")) {
            File video = resolveMediaFile(params, false);
            if (video == null) {
                throw new IOException("Видео не найдено");
            }
            File meta = MetadataStore.jsonFileFor(video);
            uploadMediaAndMeta(baseCommandBase(), "video", "video_meta", video, meta);
            JSONObject result = new JSONObject();
            result.put("file", video.getName());
            result.put("uploaded", true);
            return result;
        }
        if (normalized.equals("start_tour")) {
            session.startTour();
            JSONObject result = new JSONObject();
            result.put("tour", "started");
            return result;
        }
        if (normalized.equals("stop_tour")) {
            session.stopTour();
            JSONObject result = new JSONObject();
            result.put("tour", "stopped");
            return result;
        }
        if (normalized.equals("status") || normalized.equals("ping")) {
            JSONObject result = new JSONObject();
            result.put("cameraRunning", session.isRunning());
            result.put("live", session.isLiveViewStarted());
            result.put("recording", session.isRecording());
            result.put("tourActive", session.isTourActive());
            result.put("serverPort", session.getServerPort());
            return result;
        }
        if (normalized.equals("verify_password") || normalized.equals("auth")) {
            JSONObject result = new JSONObject();
            String expected = AppSettings.sha256Hex(settings.devicePassword);
            String attempt = params.optString("passwordHash",
                    params.optString("password", ""));
            result.put("match", expected.equalsIgnoreCase(attempt));
            result.put("networkControl", settings.networkControl);
            return result;
        }
        if (normalized.equals("list_files") || normalized.equals("files")) {
            JSONObject result = new JSONObject();
            JSONArray array = new JSONArray();
            File[] files = mediaDirectory.listFiles();
            if (files != null) {
                java.util.Arrays.sort(files,
                        (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                for (File file : files) {
                    if (!file.isFile() || file.getName().startsWith(".")) {
                        continue;
                    }
                    String name = file.getName();
                    String lower = name.toLowerCase(Locale.US);
                    JSONObject item = new JSONObject();
                    item.put("name", name);
                    item.put("size", file.length());
                    item.put("modified", file.lastModified());
                    item.put("type", lower.endsWith(".json") ? "json"
                            : (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) ? "photo"
                            : (lower.endsWith(".mp4") || lower.endsWith(".h264")) ? "video"
                            : "file");
                    array.put(item);
                }
            }
            result.put("files", array);
            return result;
        }
        if (normalized.equals("send_file") || normalized.equals("download_file")) {
            String name = params.optString("file", "");
            if (name.isEmpty() || name.contains("/") || name.contains("\\")
                    || name.contains("..")) {
                throw new IOException("Некорректное имя файла");
            }
            File file = new File(mediaDirectory, name);
            if (!file.isFile()) {
                throw new IOException("Файл не найден");
            }
            String lower = name.toLowerCase(Locale.US);
            String kind = lower.endsWith(".json") ? "json"
                    : (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) ? "photo"
                    : (lower.endsWith(".mp4") || lower.endsWith(".h264")) ? "video"
                    : "file";
            uploadFile(baseCommandBase(), kind, file);
            JSONObject result = new JSONObject();
            result.put("file", name);
            result.put("kind", kind);
            result.put("uploaded", true);
            return result;
        }
        if (normalized.equals("delete_file") || normalized.equals("delete_files")
                || normalized.equals("delete_media")) {
            JSONArray requested = params.optJSONArray("files");
            if (requested == null) {
                requested = new JSONArray();
                String single = params.optString("file", "");
                if (!single.isEmpty()) {
                    requested.put(single);
                }
            }
            if (requested.length() == 0) {
                throw new IOException("Не указаны файлы для удаления");
            }
            JSONArray deleted = new JSONArray();
            JSONArray failed = new JSONArray();
            Set<String> removed = new HashSet<>();
            for (int i = 0; i < requested.length(); i++) {
                String name = requested.optString(i, "").trim();
                if (name.isEmpty() || name.contains("/") || name.contains("\\")
                        || name.contains("..")) {
                    failed.put(name);
                    continue;
                }
                if (removed.contains(name)) {
                    deleted.put(name);
                    continue;
                }
                File file = new File(mediaDirectory, name);
                if (!file.isFile() || !file.delete()) {
                    failed.put(name);
                    continue;
                }
                deleted.put(name);
                removed.add(name);
                String lower = name.toLowerCase(Locale.US);
                boolean media = lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                        || lower.endsWith(".mp4") || lower.endsWith(".h264");
                if (media) {
                    int dot = name.lastIndexOf('.');
                    String stem = dot > 0 ? name.substring(0, dot) : name;
                    for (String ext : new String[]{".json", ".xmp"}) {
                        String sidecar = stem + ext;
                        File meta = new File(mediaDirectory, sidecar);
                        if (meta.isFile() && meta.delete()) {
                            removed.add(sidecar);
                            deleted.put(sidecar);
                        }
                    }
                }
            }
            JSONObject result = new JSONObject();
            result.put("deleted", deleted);
            result.put("failed", failed);
            result.put("files", deleted);
            return result;
        }
        throw new IOException("Неизвестная команда: " + type);
    }

    private File waitForPhoto(int beforeSeq, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (captureMonitor) {
            while (running && photoSeq <= beforeSeq) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    return null;
                }
                try {
                    captureMonitor.wait(Math.min(remaining, 500));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            return photoSeq > beforeSeq ? lastPhotoFile : null;
        }
    }

    private File waitForRecordingStart(int beforeSeq, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (captureMonitor) {
            while (running && recordStartSeq <= beforeSeq) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    return null;
                }
                try {
                    captureMonitor.wait(Math.min(remaining, 500));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            return recordStartSeq > beforeSeq ? lastRecordingStartFile : null;
        }
    }

    private File waitForRecordingStop(int beforeSeq, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (captureMonitor) {
            while (running && recordStopSeq <= beforeSeq) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    return null;
                }
                try {
                    captureMonitor.wait(Math.min(remaining, 500));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            return recordStopSeq > beforeSeq ? lastRecordingStopFile : null;
        }
    }

    private File resolveMediaFile(JSONObject params, boolean photo) {
        String requested = params.optString("file", "");
        if (!requested.isEmpty()) {
            if (requested.contains("/") || requested.contains("\\")
                    || requested.contains("..")) {
                return null;
            }
            File file = new File(mediaDirectory, requested);
            if (file.isFile()) {
                return file;
            }
        }
        File[] files = mediaDirectory.listFiles();
        File best = null;
        long bestTime = 0;
        if (files != null) {
            for (File file : files) {
                if (!file.isFile()) {
                    continue;
                }
                String lower = file.getName().toLowerCase(Locale.US);
                boolean matches = photo
                        ? (lower.endsWith(".jpg") || lower.endsWith(".jpeg"))
                        : (lower.endsWith(".mp4") || lower.endsWith(".h264"));
                if (!matches) {
                    continue;
                }
                if (file.lastModified() > bestTime) {
                    bestTime = file.lastModified();
                    best = file;
                }
            }
        }
        return best;
    }

    private String baseCommandBase() {
        return settings.commandBaseUrl.trim();
    }

    private void uploadMediaAndMeta(String base, String mediaKind, String metaKind,
                                    File media, File meta) throws Exception {
        if (media == null || !media.isFile()) {
            throw new IOException("Файл не найден");
        }
        uploadFile(base, mediaKind, media);
        if (meta != null && meta.isFile()) {
            uploadFile(base, metaKind, meta);
        }
    }

    private void uploadFile(String base, String kind, File file) throws IOException {
        String url = joinUrl(base, "/api/v1/devices/" + encodePath(deviceName)
                + "/upload?kind=" + encodeQuery(kind)
                + "&name=" + encodeQuery(file.getName()));
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(30000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/octet-stream");
        connection.setRequestProperty("X-CV60-Token", settings.deviceToken);
        connection.setRequestProperty("Content-Length", String.valueOf(file.length()));
        connection.setFixedLengthStreamingMode(file.length());
        try {
            try (OutputStream output = connection.getOutputStream();
                 InputStream input = new FileInputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    if (read > 0) {
                        output.write(buffer, 0, read);
                    }
                }
            }
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("Upload HTTP " + code);
            }
        } finally {
            connection.disconnect();
        }
    }

    private void postJson(String url, JSONObject body) throws IOException {
        byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(10000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        connection.setRequestProperty("X-CV60-Token", settings.deviceToken);
        connection.setFixedLengthStreamingMode(data.length);
        try {
            try (OutputStream output = connection.getOutputStream()) {
                output.write(data);
            }
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String readFully(InputStream input) throws IOException {
        try (InputStream stream = input;
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = stream.read(buffer)) >= 0) {
                if (read > 0) {
                    output.write(buffer, 0, read);
                }
            }
            return output.toString("UTF-8");
        }
    }

    private static String joinUrl(String base, String path) {
        String normalized = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return normalized + (path.startsWith("/") ? path : "/" + path);
    }

    private static String encodePath(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8")
                    .replace("+", "%20");
        } catch (Exception e) {
            return "";
        }
    }

    private static String encodeQuery(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void sleep(long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class OutboundVideo {
        final byte[] data;
        final boolean keyFrame;
        final long timestampMs;
        final byte[] sps;
        final byte[] pps;

        OutboundVideo(byte[] data, boolean keyFrame, long timestampMs,
                      byte[] sps, byte[] pps) {
            this.data = data;
            this.keyFrame = keyFrame;
            this.timestampMs = timestampMs;
            this.sps = sps;
            this.pps = pps;
        }
    }

    private static final class OutboundAudio {
        final byte[] adts;
        final long timestampMs;

        OutboundAudio(byte[] adts, long timestampMs) {
            this.adts = adts;
            this.timestampMs = timestampMs;
        }
    }
}
