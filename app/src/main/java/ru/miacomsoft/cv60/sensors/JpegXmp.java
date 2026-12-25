package ru.miacomsoft.cv60.sensors;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Inserts/replaces an XMP APP1 segment in a JPEG without decoding the image.
 * The metadata JSON is stored in {@code cv60:metadata} as CDATA.
 */
public final class JpegXmp {
    private static final byte[] XMP_NAMESPACE =
            "http://ns.adobe.com/xap/1.0/\0".getBytes(StandardCharsets.US_ASCII);

    private JpegXmp() {
    }

    public static void embed(File jpeg, String json) throws IOException {
        byte[] original = readAll(jpeg);
        if (original.length < 2
                || (original[0] & 0xFF) != 0xFF
                || (original[1] & 0xFF) != 0xD8) {
            throw new IOException("Файл не является JPEG: " + jpeg.getName());
        }
        byte[] xmpSegment = buildXmpSegment(json);
        byte[] result = insertSegment(original, xmpSegment);

        try (FileOutputStream output = new FileOutputStream(jpeg, false)) {
            output.write(result);
            output.flush();
        }
    }

    private static byte[] buildXmpSegment(String json) throws IOException {
        String safe = json.replace("]]>", "]]]]><![CDATA[>");
        String packet = "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n"
                + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">\n"
                + " <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n"
                + "  <rdf:Description rdf:about=\"\" "
                + "xmlns:cv60=\"https://miacomsoft.ru/cv60/1.0/\">\n"
                + "   <cv60:metadata><![CDATA[" + safe + "]]></cv60:metadata>\n"
                + "  </rdf:Description>\n"
                + " </rdf:RDF>\n"
                + "</x:xmpmeta>\n"
                + "<?xpacket end=\"w\"?>";
        byte[] packetBytes = packet.getBytes(StandardCharsets.UTF_8);
        int payloadLength = XMP_NAMESPACE.length + packetBytes.length;
        if (payloadLength + 2 > 65535) {
            throw new IOException("XMP-блок метаданных слишком большой");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(payloadLength + 4);
        out.write(0xFF);
        out.write(0xE1);
        out.write((payloadLength + 2) >> 8);
        out.write((payloadLength + 2) & 0xFF);
        out.write(XMP_NAMESPACE);
        out.write(packetBytes);
        return out.toByteArray();
    }

    private static byte[] insertSegment(byte[] jpeg, byte[] xmpSegment) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(jpeg.length + xmpSegment.length + 32);
        out.write(jpeg, 0, 2);
        int pos = 2;
        int firstNonMetadata = jpeg.length;
        while (pos + 4 <= jpeg.length) {
            if ((jpeg[pos] & 0xFF) != 0xFF) {
                firstNonMetadata = pos;
                break;
            }
            int marker = jpeg[pos + 1] & 0xFF;
            if (marker == 0xDA) {
                firstNonMetadata = pos;
                break;
            }
            if (!((marker >= 0xE0 && marker <= 0xEF) || marker == 0xFE)) {
                firstNonMetadata = pos;
                break;
            }
            int segmentLength = ((jpeg[pos + 2] & 0xFF) << 8) | (jpeg[pos + 3] & 0xFF);
            if (segmentLength < 2 || pos + 2 + segmentLength > jpeg.length) {
                firstNonMetadata = pos;
                break;
            }
            int segmentEnd = pos + 2 + segmentLength;
            if (!(marker == 0xE1 && isXmpSegment(jpeg, pos, segmentLength))) {
                out.write(jpeg, pos, segmentEnd - pos);
            }
            pos = segmentEnd;
        }
        if (firstNonMetadata == jpeg.length && pos < jpeg.length) {
            // The loop ended without finding a non-APP marker; copy what is
            // left after the parsed metadata segments.
            firstNonMetadata = pos;
        }
        out.write(xmpSegment);
        if (firstNonMetadata < jpeg.length) {
            out.write(jpeg, firstNonMetadata, jpeg.length - firstNonMetadata);
        }
        return out.toByteArray();
    }

    private static boolean isXmpSegment(byte[] jpeg, int segmentStart, int segmentLength) {
        int payloadLength = segmentLength - 2;
        if (payloadLength < XMP_NAMESPACE.length) {
            return false;
        }
        int payloadStart = segmentStart + 4;
        for (int i = 0; i < XMP_NAMESPACE.length; i++) {
            if (jpeg[payloadStart + i] != XMP_NAMESPACE[i]) {
                return false;
            }
        }
        return true;
    }

    private static byte[] readAll(File file) throws IOException {
        long length = file.length();
        if (length > 64L * 1024 * 1024) {
            throw new IOException("JPEG слишком большой: " + length);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) length);
        try (java.io.FileInputStream input = new java.io.FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    out.write(buffer, 0, read);
                }
            }
        }
        return out.toByteArray();
    }
}
