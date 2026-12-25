package ru.miacomsoft.cv60.h264;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Records the camera live-view H.264 stream.
 *
 * <p>An MP4 is produced with MediaMuxer.  A raw Annex-B {@code .h264} copy is
 * written at the same time as a fallback for devices/codecs where muxing
 * fails.  On a successful MP4 finish the fallback is removed.</p>
 */
public final class H264Recorder {
    private static final String TAG = "CV60-Recorder";
    private static final String MIME_TYPE = "video/avc";

    private final File rawFile;
    private final File mp4File;
    private final FileOutputStream rawOutput;
    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    private MediaMuxer muxer;
    private int trackIndex = -1;
    private boolean muxerStarted;
    private boolean mp4Failed;
    private boolean rawFailed;
    private boolean finished;
    private long frameIndex;

    public H264Recorder(File rawFile, File mp4File, byte[] sps, byte[] pps,
                        int width, int height) throws IOException {
        this.rawFile = rawFile;
        this.mp4File = mp4File;
        this.rawOutput = new FileOutputStream(rawFile);
        try {
            if (sps != null) {
                rawOutput.write(H264NalUtils.withStartCode(sps));
            }
            if (pps != null) {
                rawOutput.write(H264NalUtils.withStartCode(pps));
            }
        } catch (IOException e) {
            rawFailed = true;
            Log.w(TAG, "Raw video header write failed", e);
        }
        if (sps == null || pps == null || width <= 0 || height <= 0) {
            mp4Failed = true;
            return;
        }
        try {
            MediaFormat format = MediaFormat.createVideoFormat(MIME_TYPE, width, height);
            // The camera stream is Annex-B.  MediaMuxer on this platform uses
            // the same representation as the original app: CSD with start
            // codes and Annex-B samples passed through to writeSampleData().
            format.setByteBuffer("csd-0", ByteBuffer.wrap(H264NalUtils.withStartCode(sps)));
            format.setByteBuffer("csd-1", ByteBuffer.wrap(H264NalUtils.withStartCode(pps)));
            muxer = new MediaMuxer(mp4File.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            trackIndex = muxer.addTrack(format);
            if (trackIndex < 0) {
                throw new IOException("MediaMuxer.addTrack() failed");
            }
            muxer.start();
            muxerStarted = true;
        } catch (RuntimeException | IOException e) {
            Log.w(TAG, "MP4 muxer initialization failed, raw fallback will be kept", e);
            mp4Failed = true;
            releaseMuxer();
        }
    }

    public void addFrame(byte[] frame, boolean keyFrame) {
        if (finished) {
            return;
        }
        if (!rawFailed) {
            try {
                rawOutput.write(frame);
            } catch (IOException e) {
                rawFailed = true;
                Log.w(TAG, "Raw video write failed", e);
            }
        }
        if (mp4Failed || muxer == null) {
            return;
        }
        try {
            if (frame.length == 0) {
                return;
            }
            bufferInfo.set(0, frame.length, frameIndex * 33333L,
                    keyFrame ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
            muxer.writeSampleData(trackIndex, ByteBuffer.wrap(frame), bufferInfo);
            frameIndex++;
        } catch (RuntimeException e) {
            Log.w(TAG, "MP4 write failed, switching to raw fallback", e);
            mp4Failed = true;
            releaseMuxer();
            //noinspection ResultOfMethodCallIgnored
            mp4File.delete();
        }
    }

    /**
     * @return the MP4 when muxing succeeded, otherwise the raw H.264 file
     */
    public File finish() {
        if (finished) {
            return mp4Failed ? rawFile : mp4File;
        }
        finished = true;
        try {
            rawOutput.flush();
        } catch (IOException ignored) {
        }
        try {
            rawOutput.close();
        } catch (IOException ignored) {
        }
        if (!mp4Failed && muxer != null) {
            try {
                if (muxerStarted) {
                    muxer.stop();
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "MP4 stop failed, raw fallback will be kept", e);
                mp4Failed = true;
            } finally {
                try {
                    muxer.release();
                } catch (RuntimeException ignored) {
                }
                muxer = null;
                muxerStarted = false;
            }
        }
        if (mp4Failed) {
            //noinspection ResultOfMethodCallIgnored
            mp4File.delete();
            return rawFile;
        }
        //noinspection ResultOfMethodCallIgnored
        rawFile.delete();
        return mp4File;
    }

    public void close() {
        finish();
    }

    private void releaseMuxer() {
        if (muxer != null) {
            try {
                if (muxerStarted) {
                    muxer.stop();
                }
            } catch (RuntimeException ignored) {
            }
            try {
                muxer.release();
            } catch (RuntimeException ignored) {
            }
            muxer = null;
            muxerStarted = false;
        }
    }
}
