package ru.miacomsoft.cv60.storage;

import android.content.Context;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Local repository for captured photos and videos.
 *
 * <p>Files are stored in the app-specific external directory, which works on
 * Android 4.4+ without requesting storage permissions:</p>
 *
 * <pre>
 * Android/data/ru.miacomsoft.myapplication/files/HuaweiCV60/
 * </pre>
 *
 * The directory is also exposed by the built-in HTTP file browser.
 */
public final class MediaRepository {
    private static final String DIRECTORY_NAME = "HuaweiCV60";

    private final File mediaDirectory;

    public MediaRepository(Context context) {
        File base = context.getExternalFilesDir(null);
        if (base == null) {
            base = context.getFilesDir();
        }
        this.mediaDirectory = new File(base, DIRECTORY_NAME);
        if (!mediaDirectory.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mediaDirectory.mkdirs();
        }
    }

    public File getMediaDirectory() {
        return mediaDirectory;
    }

    public File newPhotoFile() {
        return new File(mediaDirectory, "CV60_" + timestamp() + ".jpg");
    }

    public File newVideoFile() {
        return new File(mediaDirectory, "CV60_" + timestamp() + ".mp4");
    }

    public File newRawVideoFile() {
        return new File(mediaDirectory, "CV60_" + timestamp() + ".h264");
    }

    public File newTempFile(String suffix) {
        return new File(mediaDirectory, ".tmp_" + timestamp() + suffix);
    }

    private static String timestamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
    }
}
