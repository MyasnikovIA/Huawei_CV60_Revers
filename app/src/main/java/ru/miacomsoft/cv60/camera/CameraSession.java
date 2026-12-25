package ru.miacomsoft.cv60.camera;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.LinkedBlockingQueue;

import ru.miacomsoft.cv60.h264.H264Decoder;
import ru.miacomsoft.cv60.h264.H264NalUtils;
import ru.miacomsoft.cv60.h264.H264Recorder;
import ru.miacomsoft.cv60.storage.MediaRepository;
import ru.miacomsoft.cv60.streaming.HttpH264Server;

/**
 * Owns the camera worker thread, the H.264 preview decoder, the HTTP stream
 * server and local recording.
 */
public final class CameraSession {
    private static final String TAG = "CV60-Session";

    private final Context context;
    private final UsbDevice device;
    private final Surface previewSurface;
    private final int liveResolutionSetting;
    private final CameraListener listener;
    private final MediaRepository repository;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LinkedBlockingQueue<Action> actions = new LinkedBlockingQueue<>();

    private Thread workerThread;
    private volatile boolean running;
    private volatile boolean stopRequested;
    private volatile boolean recordingActive;
    private volatile int serverPort = -1;
    private volatile int liveWidth;
    private volatile int liveHeight;

    public CameraSession(Context context, UsbDevice device, Surface previewSurface,
                         int liveResolutionSetting, CameraListener listener) {
        this.context = context.getApplicationContext();
        this.device = device;
        this.previewSurface = previewSurface;
        this.liveResolutionSetting = liveResolutionSetting;
        this.listener = listener;
        this.repository = new MediaRepository(this.context);
        this.liveWidth = CameraResolution.liveWidth(liveResolutionSetting);
        this.liveHeight = CameraResolution.liveHeight(liveResolutionSetting);
    }

    public void start() {
        if (running) {
            return;
        }
        stopRequested = false;
        running = true;
        workerThread = new Thread(this::runWorker, "cv60-camera-worker");
        workerThread.start();
    }

    public void stop() {
        stopRequested = true;
        actions.offer(Action.stop());
    }

    public void capturePhoto(int photoResolutionSetting) {
        if (running) {
            actions.offer(Action.capture(photoResolutionSetting));
        }
    }

    public void startRecording() {
        if (running) {
            actions.offer(Action.startRecording());
        }
    }

    public void stopRecording() {
        if (running) {
            actions.offer(Action.stopRecording());
        }
    }

    public boolean isRunning() {
        return running;
    }

    public boolean isRecording() {
        return recordingActive;
    }

    public int getServerPort() {
        return serverPort;
    }

    public int getLiveWidth() {
        return liveWidth;
    }

    public int getLiveHeight() {
        return liveHeight;
    }

    public File getMediaDirectory() {
        return repository.getMediaDirectory();
    }

    private void runWorker() {
        WorkerState state = new WorkerState();
        boolean liveViewStarted = false;
        try {
            state.camera = new Huawei360Camera(context);
            notifyMessage("Открытие USB-камеры...");
            state.camera.open(device);
            if (stopRequested) {
                return;
            }

            notifyMessage("Запуск HTTP-сервера...");
            try {
                state.server = new HttpH264Server(repository.getMediaDirectory());
                state.server.start();
                serverPort = state.server.getPort();
            } catch (IOException e) {
                Log.w(TAG, "HTTP server did not start", e);
                notifyMessage("HTTP-сервер не запущен: " + e.getMessage());
                state.server = null;
                serverPort = -1;
            }

            state.decoder = new H264Decoder(previewSurface);
            notifyMessage("Запуск live-view " + CameraResolution.liveDimensions(
                    liveResolutionSetting) + "...");
            state.camera.startLiveView(liveResolutionSetting);
            liveViewStarted = true;
            state.liveStarted = true;
            notifyLiveViewStarted(liveWidth, liveHeight, serverPort, repository.getMediaDirectory());

            while (!stopRequested) {
                Action action = actions.poll();
                if (action == null) {
                    if (!state.liveStarted) {
                        try {
                            action = actions.take();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    } else {
                        LiveFrame frame;
                        try {
                            frame = state.camera.readLiveViewFrame();
                        } catch (CameraException e) {
                            notifyError("Ошибка live-view: " + e.getMessage());
                            break;
                        }
                        deliverFrame(state, frame);
                        continue;
                    }
                }
                if (action.type == Action.Type.STOP) {
                    break;
                }
                handleAction(state, action);
            }
        } catch (Exception e) {
            Log.e(TAG, "Camera worker failed", e);
            notifyError("Ошибка камеры: " + e.getMessage());
        } finally {
            cleanup(state, liveViewStarted);
            running = false;
            notifySessionStopped();
        }
    }

    private void deliverFrame(WorkerState state, LiveFrame frame) {
        H264NalUtils.Info info = H264NalUtils.inspect(frame.data);
        if (info.sps != null) {
            state.sps = info.sps;
        }
        if (info.pps != null) {
            state.pps = info.pps;
        }
        if (state.server != null) {
            try {
                state.server.publishFrame(frame.data, info.idr);
            } catch (RuntimeException e) {
                Log.w(TAG, "HTTP publish failed", e);
            }
        }
        if (state.recordPending && info.idr && state.sps != null && state.pps != null) {
            startRecorder(state, frame.width, frame.height);
            if (state.recordActive && state.recorder != null) {
                state.recorder.addFrame(frame.data, true);
            }
        } else if (state.recordActive && state.recorder != null) {
            state.recorder.addFrame(frame.data, info.idr);
        }
        if (state.decoder != null) {
            try {
                state.decoder.decode(frame.data, frame.width, frame.height);
            } catch (RuntimeException e) {
                Log.w(TAG, "Preview decoder failed", e);
            }
        }
    }

    private void startRecorder(WorkerState state, int width, int height) {
        File rawFile = repository.newRawVideoFile();
        File mp4File = new File(rawFile.getParentFile(),
                rawFile.getName().substring(0, rawFile.getName().length() - 5) + ".mp4");
        try {
            state.recorder = new H264Recorder(rawFile, mp4File, state.sps, state.pps,
                    width, height);
            state.recordPending = false;
            state.recordActive = true;
            recordingActive = true;
            notifyRecordingStarted(mp4File);
            notifyMessage("Запись запущена: " + mp4File.getName());
        } catch (IOException e) {
            Log.w(TAG, "Recorder start failed", e);
            state.recordPending = false;
            state.recorder = null;
            recordingActive = false;
            deleteQuietly(rawFile);
            deleteQuietly(mp4File);
            notifyMessage("Не удалось начать запись: " + e.getMessage());
        }
    }

    private void handleAction(WorkerState state, Action action) {
        switch (action.type) {
            case CAPTURE:
                capturePhoto(state, action.photoResolution);
                break;
            case START_RECORDING:
                if (!state.liveStarted) {
                    notifyMessage("Live-view ещё не запущен");
                } else if (state.recordActive || state.recordPending) {
                    notifyMessage("Запись уже ведётся");
                } else {
                    state.recordPending = true;
                    notifyMessage("Ожидание ключевого кадра для начала записи...");
                }
                break;
            case STOP_RECORDING:
                if (state.recordActive && state.recorder != null) {
                    File finalFile = state.recorder.finish();
                    state.recorder = null;
                    state.recordActive = false;
                    recordingActive = false;
                    notifyRecordingStopped(finalFile);
                    notifyMessage("Видео сохранено: " + finalFile.getName());
                } else if (state.recordPending) {
                    state.recordPending = false;
                    notifyMessage("Запись отменена");
                } else {
                    notifyMessage("Запись не ведётся");
                }
                break;
            default:
                break;
        }
    }

    private void capturePhoto(WorkerState state, int photoResolution) {
        if (!state.liveStarted) {
            notifyMessage("Live-view ещё не запущен");
            return;
        }
        notifyMessage("Съёмка " + CameraResolution.photoDimensions(photoResolution) + "...");
        File tempFile = repository.newTempFile(".jpg");
        try (FileOutputStream output = new FileOutputStream(tempFile)) {
            state.camera.capturePhoto(output, 0, photoResolution);
        } catch (Exception e) {
            Log.w(TAG, "Photo capture failed", e);
            deleteQuietly(tempFile);
            notifyMessage("Ошибка съёмки: " + e.getMessage());
            return;
        }
        File finalFile = repository.newPhotoFile();
        if (!tempFile.renameTo(finalFile)) {
            try {
                copyFile(tempFile, finalFile);
                deleteQuietly(tempFile);
            } catch (IOException e) {
                deleteQuietly(tempFile);
                notifyMessage("Не удалось сохранить снимок: " + e.getMessage());
                return;
            }
        }
        notifyPhotoSaved(finalFile);
    }

    private void cleanup(WorkerState state, boolean liveViewStarted) {
        if (state.recordActive && state.recorder != null) {
            File finalFile = state.recorder.finish();
            state.recorder = null;
            state.recordActive = false;
            recordingActive = false;
            notifyRecordingStopped(finalFile);
        }
        state.recordPending = false;
        if (state.decoder != null) {
            state.decoder.release();
            state.decoder = null;
        }
        if (state.server != null) {
            state.server.close();
            state.server = null;
        }
        if (state.camera != null) {
            state.camera.close();
            state.camera = null;
        }
        if (liveViewStarted) {
            notifyLiveViewStopped();
        }
    }

    private void notifyMessage(String message) {
        mainHandler.post(() -> listener.onCameraMessage(message));
    }

    private void notifyError(String message) {
        mainHandler.post(() -> listener.onCameraError(message));
    }

    private void notifyLiveViewStarted(int width, int height, int port, File directory) {
        mainHandler.post(() -> listener.onLiveViewStarted(width, height, port, directory));
    }

    private void notifyLiveViewStopped() {
        mainHandler.post(listener::onLiveViewStopped);
    }

    private void notifyPhotoSaved(File file) {
        mainHandler.post(() -> listener.onPhotoSaved(file));
    }

    private void notifyRecordingStarted(File file) {
        mainHandler.post(() -> listener.onRecordingStarted(file));
    }

    private void notifyRecordingStopped(File file) {
        mainHandler.post(() -> listener.onRecordingStopped(file));
    }

    private void notifySessionStopped() {
        mainHandler.post(listener::onSessionStopped);
    }

    private static void copyFile(File from, File to) throws IOException {
        try (FileInputStream input = new FileInputStream(from);
             FileOutputStream output = new FileOutputStream(to)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    output.write(buffer, 0, read);
                }
            }
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static final class WorkerState {
        Huawei360Camera camera;
        HttpH264Server server;
        H264Decoder decoder;
        H264Recorder recorder;
        byte[] sps;
        byte[] pps;
        boolean liveStarted;
        boolean recordPending;
        boolean recordActive;
    }

    private static final class Action {
        enum Type {
            STOP, CAPTURE, START_RECORDING, STOP_RECORDING
        }

        final Type type;
        final int photoResolution;

        private Action(Type type, int photoResolution) {
            this.type = type;
            this.photoResolution = photoResolution;
        }

        static Action stop() {
            return new Action(Type.STOP, 0);
        }

        static Action capture(int photoResolution) {
            return new Action(Type.CAPTURE, photoResolution);
        }

        static Action startRecording() {
            return new Action(Type.START_RECORDING, 0);
        }

        static Action stopRecording() {
            return new Action(Type.STOP_RECORDING, 0);
        }
    }
}
