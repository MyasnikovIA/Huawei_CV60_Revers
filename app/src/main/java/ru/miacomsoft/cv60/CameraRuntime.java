package ru.miacomsoft.cv60;

import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.os.Build;
import android.view.Surface;

import java.io.File;

import ru.miacomsoft.cv60.camera.CameraListener;
import ru.miacomsoft.cv60.camera.CameraSession;
import ru.miacomsoft.cv60.sensors.PoseSnapshot;

/**
 * Process-wide owner of the single camera session.
 *
 * <p>The Activity only renders the preview and forwards UI commands.  The
 * session itself survives Activity teardown and is kept alive by
 * {@link CameraService}; this is what allows the web viewer, external server
 * streaming and remote commands to continue while the app is in the
 * background.</p>
 */
public final class CameraRuntime {
    public static final int DEFAULT_LIVE_SETTING =
            ru.miacomsoft.cv60.camera.CameraResolution.LIVE_1280x640;

    private static CameraRuntime instance;

    private final Context context;
    private volatile CameraSession session;
    private volatile SessionBridge bridge;
    private volatile CameraListener listener;
    private volatile Surface previewSurface;
    private volatile boolean liveViewActive;
    private volatile boolean recordingActive;
    private volatile boolean stopping;
    private volatile File recordingFile;
    private volatile File mediaDirectory;
    private volatile int liveWidth;
    private volatile int liveHeight;
    private volatile int serverPort = -1;

    private CameraRuntime(Context context) {
        this.context = context.getApplicationContext();
    }

    public static synchronized CameraRuntime get(Context context) {
        if (instance == null) {
            instance = new CameraRuntime(context);
        }
        return instance;
    }

    public synchronized boolean startSession(UsbDevice device, int liveResolution,
                                             Surface surface, CameraListener listener,
                                             boolean startService) {
        if (session != null && session.isRunning()) {
            if (listener != null) {
                this.listener = listener;
            }
            attachPreview(surface);
            if (startService) {
                startService();
            }
            return true;
        }
        if (session != null && stopping) {
            return false;
        }
        this.previewSurface = surface;
        if (listener != null) {
            this.listener = listener;
        }
        CameraSession newSession = new CameraSession(
                context, device, surface, liveResolution, null);
        SessionBridge newBridge = new SessionBridge();
        newBridge.source = newSession;
        newSession.setListener(newBridge);
        this.bridge = newBridge;
        this.session = newSession;
        this.mediaDirectory = newSession.getMediaDirectory();
        this.liveWidth = newSession.getLiveWidth();
        this.liveHeight = newSession.getLiveHeight();
        this.serverPort = -1;
        this.liveViewActive = false;
        this.recordingActive = false;
        this.recordingFile = null;
        this.stopping = false;
        newSession.start();
        if (startService) {
            startService();
        }
        return true;
    }

    public boolean isSessionRunning() {
        CameraSession current = session;
        return current != null && current.isRunning();
    }

    public boolean isStopping() {
        return stopping;
    }

    public CameraSession getSession() {
        return session;
    }

    public void setListener(CameraListener listener) {
        if (this.listener == listener) {
            return;
        }
        this.listener = listener;
        if (listener != null) {
            replayState(listener);
        }
    }

    public void attachPreview(Surface surface) {
        this.previewSurface = surface;
        CameraSession current = session;
        if (current != null) {
            current.setPreviewSurface(surface);
        }
    }

    public void detachPreview() {
        attachPreview(null);
    }

    public void startService() {
        Intent intent = new Intent(context, CameraService.class);
        intent.setAction(CameraService.ACTION_ENSURE);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (RuntimeException ignored) {
            // If the platform refuses a background start, the Activity path
            // will start the service while it is in the foreground.
        }
    }

    public void stop(boolean stopService) {
        stopping = true;
        CameraSession current = session;
        if (current != null) {
            current.stop();
        } else {
            stopping = false;
        }
        if (stopService) {
            try {
                context.stopService(new Intent(context, CameraService.class));
            } catch (RuntimeException ignored) {
            }
        }
    }

    public boolean isLiveViewActive() {
        return liveViewActive;
    }

    public boolean isRecordingActive() {
        return recordingActive;
    }

    public File getRecordingFile() {
        return recordingFile;
    }

    public File getLastPhotoOrNull() {
        return null;
    }

    public File getMediaDirectory() {
        return mediaDirectory;
    }

    public int getLiveWidth() {
        return liveWidth;
    }

    public int getLiveHeight() {
        return liveHeight;
    }

    public int getServerPort() {
        return serverPort;
    }

    public PoseSnapshot getPoseSnapshot() {
        CameraSession current = session;
        return current == null ? null : current.getPoseSnapshot();
    }

    public void startTour() {
        CameraSession current = session;
        if (current != null) {
            current.startTour();
        }
    }

    public void stopTour() {
        CameraSession current = session;
        if (current != null) {
            current.stopTour();
        }
    }

    public boolean isTourActive() {
        CameraSession current = session;
        return current != null && current.isTourActive();
    }

    private void replayState(CameraListener target) {
        if (liveViewActive) {
            target.onLiveViewStarted(liveWidth, liveHeight, serverPort, mediaDirectory);
        }
        if (recordingActive && recordingFile != null) {
            target.onRecordingStarted(recordingFile);
        }
        if (!liveViewActive && (session == null || !session.isRunning())) {
            target.onSessionStopped();
        }
    }

    private void handleSessionMessage(CameraSession source, String message) {
        if (source != session) {
            return;
        }
        CameraListener current = listener;
        if (current != null) {
            current.onCameraMessage(message);
        }
    }

    private void handleSessionError(CameraSession source, String message) {
        if (source != session) {
            return;
        }
        CameraListener current = listener;
        if (current != null) {
            current.onCameraError(message);
        }
    }

    private void handleLiveStarted(CameraSession source, int width, int height, int port,
                                   File directory) {
        if (source != session) {
            return;
        }
        liveWidth = width;
        liveHeight = height;
        serverPort = port;
        mediaDirectory = directory;
        liveViewActive = true;
        CameraListener current = listener;
        if (current != null) {
            current.onLiveViewStarted(width, height, port, directory);
        }
    }

    private void handleLiveStopped(CameraSession source) {
        if (source != session) {
            return;
        }
        liveViewActive = false;
        serverPort = -1;
        CameraListener current = listener;
        if (current != null) {
            current.onLiveViewStopped();
        }
    }

    private void handlePhoto(CameraSession source, File file) {
        if (source != session) {
            return;
        }
        CameraListener current = listener;
        if (current != null) {
            current.onPhotoSaved(file);
        }
    }

    private void handleRecordingStarted(CameraSession source, File file) {
        if (source != session) {
            return;
        }
        recordingActive = true;
        recordingFile = file;
        CameraListener current = listener;
        if (current != null) {
            current.onRecordingStarted(file);
        }
    }

    private void handleRecordingStopped(CameraSession source, File file) {
        if (source != session) {
            return;
        }
        recordingActive = false;
        recordingFile = file;
        CameraListener current = listener;
        if (current != null) {
            current.onRecordingStopped(file);
        }
    }

    private void handleSessionStopped(CameraSession source) {
        if (source != session) {
            return;
        }
        session = null;
        bridge = null;
        liveViewActive = false;
        recordingActive = false;
        serverPort = -1;
        stopping = false;
        CameraListener current = listener;
        if (current != null) {
            current.onSessionStopped();
        }
    }

    private final class SessionBridge implements CameraListener {
        CameraSession source;

        @Override
        public void onCameraMessage(String message) {
            handleSessionMessage(source, message);
        }

        @Override
        public void onCameraError(String message) {
            handleSessionError(source, message);
        }

        @Override
        public void onLiveViewStarted(int width, int height, int port, File directory) {
            handleLiveStarted(source, width, height, port, directory);
        }

        @Override
        public void onLiveViewStopped() {
            handleLiveStopped(source);
        }

        @Override
        public void onPhotoSaved(File file) {
            handlePhoto(source, file);
        }

        @Override
        public void onRecordingStarted(File file) {
            handleRecordingStarted(source, file);
        }

        @Override
        public void onRecordingStopped(File file) {
            handleRecordingStopped(source, file);
        }

        @Override
        public void onSessionStopped() {
            handleSessionStopped(source);
        }
    }
}
