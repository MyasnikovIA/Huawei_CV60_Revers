package ru.miacomsoft.cv60.camera;

import java.io.File;

/**
 * Callbacks from {@link CameraSession}. All methods are called on the main
 * Android thread.
 */
public interface CameraListener {
    void onCameraMessage(String message);

    void onCameraError(String message);

    void onLiveViewStarted(int width, int height, int serverPort, File mediaDirectory);

    void onLiveViewStopped();

    void onPhotoSaved(File file);

    void onRecordingStarted(File file);

    void onRecordingStopped(File file);

    void onSessionStopped();
}
