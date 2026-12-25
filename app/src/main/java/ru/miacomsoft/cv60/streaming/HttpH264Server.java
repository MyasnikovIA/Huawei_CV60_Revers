package ru.miacomsoft.cv60.streaming;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import ru.miacomsoft.cv60.h264.H264NalUtils;
import ru.miacomsoft.cv60.util.NetworkUtils;

/**
 * Tiny HTTP server:
 *
 * <ul>
 *   <li>{@code /live.h264} - continuous raw H.264 stream for VLC</li>
 *   <li>{@code /live.m3u} - VLC playlist pointing to the stream</li>
 *   <li>{@code /} - status page</li>
 *   <li>{@code /files/} - local photo/video browser</li>
 * </ul>
 *
 * <p>Every stream client waits for the next key frame.  This makes a VLC
 * connection opened at an arbitrary moment immediately decodable.  The server
 * never blocks the camera worker; slow clients are disconnected when their
 * queue fills.</p>
 */
public final class HttpH264Server implements AutoCloseable {
    private static final String TAG = "CV60-HTTP";
    private static final int START_PORT = 8080;
    private static final int PORT_TRIES = 10;
    private static final int STREAM_QUEUE_DEPTH = 60;

    private final File mediaDirectory;
    private final String canonicalMediaDirectory;
    private final List<StreamClient> clients = new CopyOnWriteArrayList<>();

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean running;
    private volatile byte[] cachedSpsWithStartCode;
    private volatile byte[] cachedPpsWithStartCode;

    public HttpH264Server(File mediaDirectory) throws IOException {
        this.mediaDirectory = mediaDirectory;
        this.canonicalMediaDirectory = mediaDirectory.getCanonicalPath() + File.separator;
    }

    public void start() throws IOException {
        if (serverSocket != null) {
            return;
        }
        IOException lastError = null;
        for (int attempt = 0; attempt < PORT_TRIES; attempt++) {
            ServerSocket candidate = null;
            try {
                candidate = new ServerSocket();
                candidate.setReuseAddress(true);
                candidate.bind(new InetSocketAddress(START_PORT + attempt));
                serverSocket = candidate;
                break;
            } catch (IOException e) {
                lastError = e;
                if (candidate != null) {
                    try {
                        candidate.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
        if (serverSocket == null) {
            throw new IOException("Не удалось занять TCP-порт для HTTP-сервера", lastError);
        }
        running = true;
        acceptThread = new Thread(this::acceptLoop, "cv60-http-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        Log.i(TAG, "HTTP server started on port " + serverSocket.getLocalPort());
    }

    public int getPort() {
        return serverSocket == null ? -1 : serverSocket.getLocalPort();
    }

    public void publishFrame(byte[] frame, boolean keyFrame) {
        if (frame == null || frame.length == 0) {
            return;
        }
        H264NalUtils.Info info = H264NalUtils.inspect(frame);
        if (info.sps != null) {
            cachedSpsWithStartCode = H264NalUtils.withStartCode(info.sps);
        }
        if (info.pps != null) {
            cachedPpsWithStartCode = H264NalUtils.withStartCode(info.pps);
        }
        boolean isKeyFrame = keyFrame || info.idr;
        byte[] sps = cachedSpsWithStartCode;
        byte[] pps = cachedPpsWithStartCode;
        for (StreamClient client : clients) {
            client.offerFrame(frame, isKeyFrame, sps, pps);
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                Thread handler = new Thread(() -> handleClient(socket), "cv60-http-request");
                handler.setDaemon(true);
                handler.start();
            } catch (SocketException e) {
                if (running) {
                    Log.w(TAG, "accept() failed", e);
                }
                break;
            } catch (IOException e) {
                if (running) {
                    Log.w(TAG, "accept() failed", e);
                }
            }
        }
    }

    private void handleClient(Socket socket) {
        boolean streamStarted = false;
        try {
            socket.setSoTimeout(5000);
            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.ISO_8859_1));
            String requestLine = reader.readLine();
            if (requestLine == null) {
                return;
            }
            String[] requestParts = requestLine.split(" ");
            if (requestParts.length < 2) {
                sendSimpleResponse(socket, 400, "Bad Request", "text/plain; charset=utf-8",
                        "Bad request".getBytes(StandardCharsets.UTF_8), false);
                return;
            }
            String method = requestParts[0];
            String target = requestParts[1];
            String path = target;
            int queryIndex = path.indexOf('?');
            if (queryIndex >= 0) {
                path = path.substring(0, queryIndex);
            }
            boolean head = "HEAD".equalsIgnoreCase(method);
            String host = null;
            String rangeHeader = null;
            String header;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                int colon = header.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String name = header.substring(0, colon).trim().toLowerCase(Locale.US);
                String value = header.substring(colon + 1).trim();
                if ("host".equals(name)) {
                    host = value;
                } else if ("range".equals(name)) {
                    rangeHeader = value;
                }
            }

            if ("/live.h264".equals(path) || "/live".equals(path)
                    || "/stream".equals(path)) {
                if (head) {
                    writeStreamHeaders(socket.getOutputStream());
                    return;
                }
                OutputStream output = socket.getOutputStream();
                writeStreamHeaders(output);
                socket.setSoTimeout(0);
                StreamClient client = new StreamClient(socket, output);
                clients.add(client);
                streamStarted = true;
                Log.i(TAG, "Stream client connected, clients=" + clients.size());
                return;
            }
            if ("/live.m3u".equals(path)) {
                String base = host != null ? "http://" + host
                        : "http://" + NetworkUtils.getPrimaryIpv4Address() + ":" + getPort();
                String playlist = "#EXTM3U\n"
                        + "#EXTINF:-1,Huawei CV60 Live\n"
                        + base + "/live.h264\n";
                sendSimpleResponse(socket, 200, "OK", "audio/x-mpegurl",
                        playlist.getBytes(StandardCharsets.UTF_8), head);
                return;
            }
            if ("/files".equals(path) || "/files/".equals(path)) {
                byte[] html = buildFileListPage().getBytes(StandardCharsets.UTF_8);
                sendSimpleResponse(socket, 200, "OK", "text/html; charset=utf-8", html, head);
                return;
            }
            if (path.startsWith("/files/")) {
                String encodedName = path.substring("/files/".length());
                String name;
                try {
                    name = URLDecoder.decode(encodedName, "UTF-8");
                } catch (Exception e) {
                    sendSimpleResponse(socket, 400, "Bad Request", "text/plain; charset=utf-8",
                            "Bad file name".getBytes(StandardCharsets.UTF_8), head);
                    return;
                }
                if (name.isEmpty() || name.contains("/") || name.contains("\\")
                        || name.startsWith(".")) {
                    sendSimpleResponse(socket, 404, "Not Found", "text/plain; charset=utf-8",
                            "Not found".getBytes(StandardCharsets.UTF_8), head);
                    return;
                }
                File file = new File(mediaDirectory, name);
                String canonical = file.getCanonicalPath();
                if (!canonical.startsWith(canonicalMediaDirectory) || !file.isFile()) {
                    sendSimpleResponse(socket, 404, "Not Found", "text/plain; charset=utf-8",
                            "Not found".getBytes(StandardCharsets.UTF_8), head);
                    return;
                }
                sendFile(socket, file, head, rangeHeader);
                return;
            }
            if ("/".equals(path) || "/index.html".equals(path)) {
                byte[] html = buildIndexPage().getBytes(StandardCharsets.UTF_8);
                sendSimpleResponse(socket, 200, "OK", "text/html; charset=utf-8", html, head);
                return;
            }
            sendSimpleResponse(socket, 404, "Not Found", "text/plain; charset=utf-8",
                    "Not found".getBytes(StandardCharsets.UTF_8), head);
        } catch (Exception e) {
            Log.w(TAG, "HTTP client error", e);
        } finally {
            if (!streamStarted) {
                closeQuietly(socket);
            }
        }
    }

    private void writeStreamHeaders(OutputStream output) throws IOException {
        String headers = "HTTP/1.0 200 OK\r\n"
                + "Content-Type: video/h264\r\n"
                + "Cache-Control: no-cache, no-store\r\n"
                + "Pragma: no-cache\r\n"
                + "Connection: close\r\n"
                + "\r\n";
        output.write(headers.getBytes(StandardCharsets.US_ASCII));
        output.flush();
    }

    private void sendSimpleResponse(Socket socket, int status, String reason,
                                    String contentType, byte[] body, boolean head) throws IOException {
        OutputStream output = socket.getOutputStream();
        String headers = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-cache\r\n"
                + "Connection: close\r\n"
                + "\r\n";
        output.write(headers.getBytes(StandardCharsets.US_ASCII));
        if (!head) {
            output.write(body);
        }
        output.flush();
    }

    private void sendFile(Socket socket, File file, boolean head, String rangeHeader)
            throws IOException {
        long fileLength = file.length();
        long start = 0;
        long end = fileLength - 1;
        boolean partial = false;
        boolean rangeRequested = rangeHeader != null && rangeHeader.startsWith("bytes=");
        if (rangeRequested && fileLength > 0) {
            boolean valid = false;
            String value = rangeHeader.substring("bytes=".length()).split(",")[0].trim();
            int dash = value.indexOf('-');
            if (dash >= 0) {
                try {
                    String startText = value.substring(0, dash).trim();
                    String endText = value.substring(dash + 1).trim();
                    if (startText.isEmpty()) {
                        long suffix = Long.parseLong(endText);
                        if (suffix > 0) {
                            start = Math.max(0, fileLength - suffix);
                            end = fileLength - 1;
                            valid = true;
                        }
                    } else {
                        start = Long.parseLong(startText);
                        if (!endText.isEmpty()) {
                            end = Long.parseLong(endText);
                        }
                        if (end >= fileLength) {
                            end = fileLength - 1;
                        }
                        valid = start >= 0 && start < fileLength && end >= start;
                    }
                } catch (NumberFormatException ignored) {
                    valid = false;
                }
            }
            if (!valid) {
                sendRangeNotSatisfiable(socket, fileLength, head);
                return;
            }
            partial = true;
        }
        if (partial && !(start >= 0 && end >= start && end < fileLength)) {
            sendRangeNotSatisfiable(socket, fileLength, head);
            return;
        }
        long contentLength = fileLength == 0 ? 0 : (end - start + 1);
        String contentType = guessContentType(file.getName());
        OutputStream output = socket.getOutputStream();
        StringBuilder headers = new StringBuilder();
        if (partial) {
            headers.append("HTTP/1.1 206 Partial Content\r\n");
        } else {
            headers.append("HTTP/1.1 200 OK\r\n");
        }
        headers.append("Content-Type: ").append(contentType).append("\r\n");
        headers.append("Content-Length: ").append(contentLength).append("\r\n");
        headers.append("Accept-Ranges: bytes\r\n");
        if (partial) {
            headers.append("Content-Range: bytes ").append(start).append("-")
                    .append(end).append("/").append(fileLength).append("\r\n");
        }
        headers.append("Cache-Control: no-cache\r\n");
        headers.append("Connection: close\r\n\r\n");
        output.write(headers.toString().getBytes(StandardCharsets.US_ASCII));
        if (!head && contentLength > 0) {
            try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
                input.seek(start);
                byte[] buffer = new byte[64 * 1024];
                long remaining = contentLength;
                while (remaining > 0) {
                    int read = input.read(buffer, 0,
                            (int) Math.min(buffer.length, remaining));
                    if (read <= 0) {
                        break;
                    }
                    output.write(buffer, 0, read);
                    remaining -= read;
                }
            }
        }
        output.flush();
    }

    private void sendRangeNotSatisfiable(Socket socket, long fileLength, boolean head)
            throws IOException {
        OutputStream output = socket.getOutputStream();
        String body = "Range not satisfiable";
        String headers = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                + "Content-Range: bytes */" + fileLength + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length() + "\r\n"
                + "Connection: close\r\n\r\n";
        output.write(headers.getBytes(StandardCharsets.US_ASCII));
        if (!head) {
            output.write(body.getBytes(StandardCharsets.UTF_8));
        }
        output.flush();
    }

    private String guessContentType(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".mp4")) {
            return "video/mp4";
        }
        if (lower.endsWith(".h264") || lower.endsWith(".264")) {
            return "video/h264";
        }
        if (lower.endsWith(".m3u") || lower.endsWith(".m3u8")) {
            return "audio/x-mpegurl";
        }
        return "application/octet-stream";
    }

    private String buildIndexPage() {
        String ip = NetworkUtils.getPrimaryIpv4Address();
        int port = getPort();
        return "<!doctype html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>CV60 Java Camera</title></head>"
                + "<body style=\"font-family:sans-serif;background:#1e1e1e;color:#eee;padding:24px\">"
                + "<h1>Huawei 360 Camera (Java)</h1>"
                + "<p>VLC: <a style=\"color:#4dd0e1\" href=\"/live.h264\">"
                + "http://" + ip + ":" + port + "/live.h264</a></p>"
                + "<p>Плейлист VLC: <a style=\"color:#4dd0e1\" href=\"/live.m3u\">"
                + "http://" + ip + ":" + port + "/live.m3u</a></p>"
                + "<p>Сохранённые файлы: <a style=\"color:#4dd0e1\" href=\"/files/\">"
                + "http://" + ip + ":" + port + "/files/</a></p>"
                + "<p>Поток идёт в формате raw H.264 Annex-B. В VLC выберите "
                + "«Медиа → Открыть поток» и укажите ссылку выше.</p>"
                + "</body></html>";
    }

    private String buildFileListPage() {
        File[] files = mediaDirectory.listFiles();
        List<File> visible = new ArrayList<>();
        if (files != null) {
            for (File file : files) {
                if (file.isFile() && !file.getName().startsWith(".")) {
                    visible.add(file);
                }
            }
        }
        visible.sort(new Comparator<File>() {
            @Override
            public int compare(File left, File right) {
                return Long.compare(right.lastModified(), left.lastModified());
            }
        });
        StringBuilder html = new StringBuilder();
        html.append("<!doctype html><html><head><meta charset=\"utf-8\">")
                .append("<title>CV60 files</title></head>")
                .append("<body style=\"font-family:sans-serif;background:#1e1e1e;color:#eee;padding:24px\">")
                .append("<h1>Файлы камеры</h1>")
                .append("<p><a style=\"color:#4dd0e1\" href=\"/\">На главную</a></p><ul>");
        if (visible.isEmpty()) {
            html.append("<li>Пока нет сохранённых файлов.</li>");
        } else {
            for (File file : visible) {
                String encoded;
                try {
                    encoded = URLEncoder.encode(file.getName(), "UTF-8")
                            .replace("+", "%20");
                } catch (Exception e) {
                    encoded = escapeHtml(file.getName());
                }
                html.append("<li><a style=\"color:#4dd0e1\" href=\"/files/")
                        .append(encoded).append("\">").append(escapeHtml(file.getName()))
                        .append("</a> — ").append(Math.max(1, file.length() / 1024))
                        .append(" КБ</li>");
            }
        }
        html.append("</ul></body></html>");
        return html.toString();
    }

    private static String escapeHtml(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    @Override
    public void close() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        for (StreamClient client : clients) {
            client.close();
        }
        clients.clear();
        if (acceptThread != null) {
            acceptThread.interrupt();
            acceptThread = null;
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

    private final class StreamClient {
        private final Socket socket;
        private final OutputStream output;
        private final BlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(STREAM_QUEUE_DEPTH);
        private final Thread writerThread;
        private volatile boolean waitingForKeyFrame = true;
        private volatile boolean closed;

        private StreamClient(Socket socket, OutputStream output) {
            this.socket = socket;
            this.output = output;
            this.writerThread = new Thread(this::writeLoop, "cv60-http-stream");
            this.writerThread.setDaemon(true);
            this.writerThread.start();
        }

        private void offerFrame(byte[] frame, boolean keyFrame, byte[] sps, byte[] pps) {
            if (closed) {
                return;
            }
            if (waitingForKeyFrame) {
                if (!keyFrame) {
                    return;
                }
                int needed = 1 + (sps != null ? 1 : 0) + (pps != null ? 1 : 0);
                if (queue.remainingCapacity() < needed) {
                    close();
                    return;
                }
                waitingForKeyFrame = false;
                if (sps != null) {
                    queue.offer(sps);
                }
                if (pps != null) {
                    queue.offer(pps);
                }
            }
            if (!queue.offer(frame)) {
                close();
            }
        }

        private void writeLoop() {
            try {
                while (!closed) {
                    byte[] frame = queue.poll(500, TimeUnit.MILLISECONDS);
                    if (frame == null) {
                        continue;
                    }
                    output.write(frame);
                    output.flush();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                Log.d(TAG, "Stream client disconnected: " + e.getMessage());
            } finally {
                close();
            }
        }

        private void close() {
            if (closed) {
                return;
            }
            closed = true;
            clients.remove(this);
            writerThread.interrupt();
            closeQuietly(socket);
        }
    }
}
