package ru.miacomsoft.cv60.sensors;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Writes JSON sidecars and keeps the same JSON embedded in JPEG XMP.
 */
public final class MetadataStore {
    private MetadataStore() {
    }

    public static File jsonFileFor(File jpeg) {
        String name = jpeg.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        return new File(jpeg.getParentFile(), base + ".json");
    }

    public static void writePhoto(File jpeg, File json, JSONObject metadata)
            throws IOException, JSONException {
        String text = PanoMetadata.toJson(metadata);
        writeText(json, text);
        JpegXmp.embed(jpeg, text);
    }

    public static void writeVideo(File video, JSONObject metadata) throws IOException {
        File json = jsonFileFor(video);
        writeText(json, PanoMetadata.toJson(metadata));
    }

    public static JSONObject readJson(File json) throws IOException, JSONException {
        return new JSONObject(readText(json));
    }

    public static void writeText(File file, String text) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file, false)) {
            output.write(text.getBytes(StandardCharsets.UTF_8));
            output.flush();
        }
    }

    public static String readText(File file) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream((int) file.length());
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[32 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    output.write(buffer, 0, read);
                }
            }
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }
}
