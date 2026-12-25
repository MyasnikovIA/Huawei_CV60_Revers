package ru.miacomsoft.cv60.h264;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Small H.264 Annex-B helper used for SPS/PPS extraction, keyframe detection
 * and conversion to the length-prefixed AVC format expected by MediaMuxer.
 */
public final class H264NalUtils {
    public static final int NAL_TYPE_IDR = 5;
    public static final int NAL_TYPE_SPS = 7;
    public static final int NAL_TYPE_PPS = 8;

    public static final class Info {
        public byte[] sps;
        public byte[] pps;
        public boolean idr;
    }

    private H264NalUtils() {
    }

    public static Info inspect(byte[] data) {
        Info info = new Info();
        for (byte[] nal : splitNalUnits(data)) {
            int type = nal[0] & 0x1F;
            if (type == NAL_TYPE_SPS) {
                info.sps = nal;
            } else if (type == NAL_TYPE_PPS) {
                info.pps = nal;
            } else if (type == NAL_TYPE_IDR) {
                info.idr = true;
            }
        }
        return info;
    }

    public static int findStartCode(byte[] data, int from) {
        if (data == null) {
            return -1;
        }
        for (int i = Math.max(0, from); i + 2 < data.length; i++) {
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Returns NAL units without start codes.  Trailing zero bytes are removed
     * so a 4-byte start code of the next NAL is not left on the previous one.
     */
    public static List<byte[]> splitNalUnits(byte[] data) {
        List<byte[]> units = new ArrayList<>();
        if (data == null) {
            return units;
        }
        int start = findStartCode(data, 0);
        while (start >= 0) {
            int header = start + 3;
            if (header >= data.length) {
                break;
            }
            int next = findStartCode(data, header);
            int end = next >= 0 ? next : data.length;
            while (end > header && data[end - 1] == 0) {
                end--;
            }
            if (end > header) {
                byte[] nal = new byte[end - header];
                System.arraycopy(data, header, nal, 0, nal.length);
                units.add(nal);
            }
            start = next;
        }
        return units;
    }

    public static boolean isAnnexB(byte[] data) {
        return findStartCode(data, 0) >= 0;
    }

    public static byte[] findNal(byte[] data, int nalType) {
        for (byte[] nal : splitNalUnits(data)) {
            if ((nal[0] & 0x1F) == nalType) {
                return nal;
            }
        }
        return null;
    }

    public static byte[] findSps(byte[] data) {
        return findNal(data, NAL_TYPE_SPS);
    }

    public static byte[] findPps(byte[] data) {
        return findNal(data, NAL_TYPE_PPS);
    }

    public static boolean containsIdr(byte[] data) {
        for (byte[] nal : splitNalUnits(data)) {
            if ((nal[0] & 0x1F) == NAL_TYPE_IDR) {
                return true;
            }
        }
        return false;
    }

    public static boolean isKeyFrame(byte[] data) {
        for (byte[] nal : splitNalUnits(data)) {
            int type = nal[0] & 0x1F;
            if (type == NAL_TYPE_IDR || type == NAL_TYPE_SPS) {
                return true;
            }
        }
        return false;
    }

    public static byte[] withStartCode(byte[] nal) {
        if (nal == null) {
            return null;
        }
        byte[] result = new byte[nal.length + 4];
        result[0] = 0;
        result[1] = 0;
        result[2] = 0;
        result[3] = 1;
        System.arraycopy(nal, 0, result, 4, nal.length);
        return result;
    }

    /**
     * Converts one Annex-B access unit to a 4-byte length-prefixed AVC sample.
     * If the input does not contain an Annex-B start code it is assumed to be
     * already length-prefixed and is returned as a copy.
     */
    public static byte[] toAvcSample(byte[] data) {
        List<byte[]> units = splitNalUnits(data);
        if (units.isEmpty()) {
            return data.clone();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
        for (byte[] nal : units) {
            out.write((nal.length >>> 24) & 0xFF);
            out.write((nal.length >>> 16) & 0xFF);
            out.write((nal.length >>> 8) & 0xFF);
            out.write(nal.length & 0xFF);
            out.write(nal, 0, nal.length);
        }
        return out.toByteArray();
    }
}
