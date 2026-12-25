package ru.miacomsoft.cv60.h264;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.util.Log;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Hardware H.264 decoder whose output is rendered into a SurfaceView.
 *
 * <p>The CV60 live-view stream is an equirectangular 2:1 H.264 stream.  This
 * decoder renders it as a normal flat preview; a full spherical OpenGL
 * renderer is intentionally not part of the simplified app.</p>
 */
public final class H264Decoder {
    private static final String TAG = "CV60-Decoder";
    private static final String MIME_TYPE = "video/avc";

    private final Surface surface;
    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    private MediaCodec codec;
    private boolean configured;
    private byte[] sps;
    private byte[] pps;
    private int configuredWidth;
    private int configuredHeight;
    private long frameIndex;
    private boolean failed;

    public H264Decoder(Surface surface) {
        this.surface = surface;
    }

    public void decode(byte[] frame, int width, int height) {
        if (surface == null || !surface.isValid() || failed) {
            return;
        }
        if (!configured) {
            byte[] frameSps = H264NalUtils.findSps(frame);
            byte[] framePps = H264NalUtils.findPps(frame);
            if (frameSps != null) {
                sps = frameSps;
            }
            if (framePps != null) {
                pps = framePps;
            }
            if (sps == null || pps == null) {
                return;
            }
            configure(sps, pps, width, height);
            if (!configured) {
                return;
            }
        }
        try {
            drainOutput();
            int inputIndex = codec.dequeueInputBuffer(0);
            if (inputIndex < 0) {
                return;
            }
            ByteBuffer input = codec.getInputBuffer(inputIndex);
            if (input == null || input.capacity() < frame.length) {
                Log.w(TAG, "Input buffer too small: " + frame.length);
                codec.queueInputBuffer(inputIndex, 0, 0, frameIndex * 33333L, 0);
                return;
            }
            input.clear();
            input.put(frame);
            int flags = H264NalUtils.containsIdr(frame)
                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
            codec.queueInputBuffer(inputIndex, 0, frame.length, frameIndex * 33333L, flags);
            frameIndex++;
            drainOutput();
        } catch (IllegalStateException e) {
            Log.e(TAG, "Decoder state error", e);
            failed = true;
            release();
        }
    }

    private void configure(byte[] spsNal, byte[] ppsNal, int width, int height) {
        try {
            MediaFormat format = MediaFormat.createVideoFormat(MIME_TYPE, width, height);
            // MediaCodec expects raw NAL units (without Annex-B start codes)
            // in csd-0/csd-1.
            format.setByteBuffer("csd-0", ByteBuffer.wrap(spsNal));
            format.setByteBuffer("csd-1", ByteBuffer.wrap(ppsNal));
            codec = MediaCodec.createDecoderByType(MIME_TYPE);
            codec.configure(format, surface, null, 0);
            codec.start();
            configured = true;
            configuredWidth = width;
            configuredHeight = height;
            frameIndex = 0;
            Log.i(TAG, "Decoder configured " + width + "x" + height);
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Decoder configure failed", e);
            configured = false;
            failed = true;
            release();
        }
    }

    private void drainOutput() {
        if (codec == null) {
            return;
        }
        while (true) {
            int outputIndex = codec.dequeueOutputBuffer(bufferInfo, 0);
            if (outputIndex >= 0) {
                codec.releaseOutputBuffer(outputIndex, true);
            } else if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                Log.d(TAG, "Decoder output format changed, size="
                        + configuredWidth + "x" + configuredHeight);
            } else {
                break;
            }
        }
    }

    public void release() {
        configured = false;
        if (codec != null) {
            try {
                codec.stop();
            } catch (RuntimeException ignored) {
            }
            try {
                codec.release();
            } catch (RuntimeException ignored) {
            }
            codec = null;
        }
    }
}
