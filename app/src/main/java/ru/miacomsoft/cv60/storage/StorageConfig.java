package ru.miacomsoft.cv60.storage;

import android.content.Context;

import java.io.File;

import ru.miacomsoft.cv60.AppSettings;

/**
 * Resolves the directory used by the repository.
 *
 * <p>Direct mode writes to the shared DCIM/Huawei360 folder (or a path chosen
 * by the user).  SAF mode writes to an app-private staging folder and mirrors
 * every completed file into the folder tree selected through the system
 * picker (external SD card, USB drive, etc.).</p>
 */
public final class StorageConfig {
    public static final class Root {
        public final File directory;
        public final String treeUri;
        public final boolean saf;
        public final boolean fallback;

        Root(File directory, String treeUri, boolean saf, boolean fallback) {
            this.directory = directory;
            this.treeUri = treeUri;
            this.saf = saf;
            this.fallback = fallback;
        }
    }

    private StorageConfig() {
    }

    public static File stagingDirectory(Context context) {
        File base = context.getExternalFilesDir(null);
        if (base == null) {
            base = context.getFilesDir();
        }
        File directory = new File(base, "HuaweiCV60");
        if (!directory.exists()) {
            //noinspection ResultOfMethodCallIgnored
            directory.mkdirs();
        }
        return directory;
    }

    public static Root resolve(Context context, AppSettings settings) {
        if (AppSettings.STORAGE_SAF.equals(settings.storageMode)
                && settings.storageUri != null && !settings.storageUri.isEmpty()) {
            return new Root(stagingDirectory(context), settings.storageUri, true, false);
        }
        String path = settings.storagePath;
        if (path == null || path.isEmpty()) {
            path = AppSettings.defaultStorageDirectory().getAbsolutePath();
        }
        File direct = new File(path);
        if (!direct.exists()) {
            //noinspection ResultOfMethodCallIgnored
            direct.mkdirs();
        }
        if (direct.isDirectory() && direct.canWrite()) {
            return new Root(direct, null, false, false);
        }
        // Work in the private folder until the user grants shared-storage access.
        return new Root(stagingDirectory(context), null, false, true);
    }
}
