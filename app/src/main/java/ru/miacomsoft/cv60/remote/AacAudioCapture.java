package ru.miacomsoft.cv60.remote;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaRecorder;
import android.util.Log;

import java.nio.ByteBuffer;

/**
 * Microphone -> AAC-LC (ADTS) capture for the external video stream.
 * Frames are pushed to {@link Sink}; timestamps are wall-clock milliseconds.
 */
public final class AacAudioCapture {
    private static final String TAG = "CV60-Audio";
    private static final int SAMPLE_RATE = 44100;
    private static final int CHANNELS = 1;
    private static final int BIT_RATE = 64000;

    public interface Sink {
        void onAudioFrame(byte[] adts, long timestampMs);
    }

    private final Context context;
    private final Sink sink;
    private volatile boolean running;
    private Thread thread;
    private volatile AudioRecord audioRecord;

    public AacAudioCapture(Context context, Sink sink) {
        this.context = context.getApplicationContext();
        this.sink = sink;
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(this::loop, "cv60-audio");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        AudioRecord record = audioRecord;
        if (record != null) {
            try {
                record.stop();
            } catch (IllegalStateException ignored) {
            }
        }
        Thread current = thread;
        if (current != null) {
            current.interrupt();
        }
    }

    private void loop() {
        while (running) {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED) {
                sleep(1000);
                continue;
            }
            try {
                capture();
            } catch (Exception e) {
                Log.w(TAG, "Audio capture failed: " + e.getMessage());
            }
            if (running) {
                sleep(1000);
            }
        }
    }

    private void capture() throws Exception {
        int minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuffer <= 0) {
            throw new IllegalStateException("AudioRecord buffer unavailable");
        }
        int bufferSize = Math.max(minBuffer * 2, 8192);
        AudioRecord record = new AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize);
        if (record.getState() != AudioRecord.STATE_INITIALIZED) {
            record.release();
            throw new IllegalStateException("AudioRecord not initialised");
        }
        MediaCodec codec = null;
        try {
            MediaFormat format = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS);
            format.setInteger(MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            record.startRecording();
            audioRecord = record;

            byte[] pcm = new byte[4096];
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long presentationUs = 0;
            while (running) {
                int read = record.read(pcm, 0, pcm.length);
                if (read <= 0) {
                    continue;
                }
                int offset = 0;
                while (offset < read && running) {
                    int inputIndex = codec.dequeueInputBuffer(10_000);
                    if (inputIndex < 0) {
                        break;
                    }
                    ByteBuffer input = codec.getInputBuffer(inputIndex);
                    if (input == null) {
                        codec.queueInputBuffer(inputIndex, 0, 0, presentationUs, 0);
                        break;
                    }
                    input.clear();
                    int size = Math.min(input.remaining(), read - offset);
                    input.put(pcm, offset, size);
                    codec.queueInputBuffer(inputIndex, 0, size, presentationUs, 0);
                    offset += size;
                    presentationUs += size * 1_000_000L
                            / (SAMPLE_RATE * CHANNELS * 2L);
                    drain(codec, info);
                }
                drain(codec, info);
            }
            try {
                int inputIndex = codec.dequeueInputBuffer(10_000);
                if (inputIndex >= 0) {
                    codec.queueInputBuffer(inputIndex, 0, 0, presentationUs,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                }
            } catch (RuntimeException ignored) {
            }
        } finally {
            audioRecord = null;
            try {
                record.stop();
            } catch (RuntimeException ignored) {
            }
            record.release();
            if (codec != null) {
                try {
                    codec.stop();
                } catch (RuntimeException ignored) {
                }
                try {
                    codec.release();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private void drain(MediaCodec codec, MediaCodec.BufferInfo info) {
        while (running) {
            int outputIndex = codec.dequeueOutputBuffer(info, 0);
            if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                return;
            }
            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                continue;
            }
            if (outputIndex < 0) {
                continue;
            }
            if (info.size > 0
                    && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                ByteBuffer output = codec.getOutputBuffer(outputIndex);
                if (output != null) {
                    byte[] aac = new byte[info.size];
                    output.position(info.offset);
                    output.get(aac, 0, info.size);
                    byte[] adts = addAdts(aac);
                    if (adts != null) {
                        sink.onAudioFrame(adts, System.currentTimeMillis());
                    }
                }
            }
            codec.releaseOutputBuffer(outputIndex, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                return;
            }
        }
    }

    private static byte[] addAdts(byte[] aac) {
        int frameLength = aac.length + 7;
        if (frameLength > 0x1FFF) {
            return null;
        }
        int profile = 2; // AAC LC
        int frequencyIndex = 4; // 44100 Hz
        int channelConfig = CHANNELS;
        byte[] adts = new byte[frameLength];
        adts[0] = (byte) 0xFF;
        adts[1] = (byte) 0xF1;
        adts[2] = (byte) (((profile - 1) << 6)
                | (frequencyIndex << 2) | (channelConfig >> 2));
        adts[3] = (byte) (((channelConfig & 3) << 6) | (frameLength >> 11));
        adts[4] = (byte) ((frameLength & 0x7FF) >> 3);
        adts[5] = (byte) (((frameLength & 7) << 5) | 0x1F);
        adts[6] = (byte) 0xFC;
        System.arraycopy(aac, 0, adts, 7, aac.length);
        return adts;
    }

    private static void sleep(long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
