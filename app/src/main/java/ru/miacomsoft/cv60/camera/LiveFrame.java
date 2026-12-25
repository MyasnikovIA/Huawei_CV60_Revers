package ru.miacomsoft.cv60.camera;

/**
 * One complete H.264 access unit received from the camera live-view stream.
 */
public final class LiveFrame {
    public final byte[] data;
    public final int width;
    public final int height;
    public final int resolutionCode;
    public final long timestampMs;

    public LiveFrame(byte[] data, int width, int height, int resolutionCode, long timestampMs) {
        this.data = data;
        this.width = width;
        this.height = height;
        this.resolutionCode = resolutionCode;
        this.timestampMs = timestampMs;
    }
}
