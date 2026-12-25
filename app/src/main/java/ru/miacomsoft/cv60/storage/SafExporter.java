package ru.miacomsoft.cv60.storage;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Mirrors completed camera files from the private staging folder into a
 * document tree selected with ACTION_OPEN_DOCUMENT_TREE.  The document tree
 * API is what gives the app access to microSD cards and USB drives without
 * requiring MANAGE_EXTERNAL_STORAGE.
 */
public final class SafExporter {
    private static final String TAG = "CV60-Export";
    private static final long SCAN_INTERVAL_MS = 2000L;

    private static final class DocInfo {
        final String documentId;
        final long size;
        final long lastModified;

        DocInfo(String documentId, long size, long lastModified) {
            this.documentId = documentId;
            this.size = size;
            this.lastModified = lastModified;
        }
    }

    private final ContentResolver resolver;
    private final File sourceDirectory;
    private final Uri treeUri;
    private final Uri parentUri;
    private final Map<String, String> lastStamp = new HashMap<>();
    private final Map<String, String> exportedStamp = new HashMap<>();
    private volatile boolean running;
    private Thread thread;

    public SafExporter(Context context, File sourceDirectory, String treeUri) {
        this.resolver = context.getApplicationContext().getContentResolver();
        this.sourceDirectory = sourceDirectory;
        this.treeUri = Uri.parse(treeUri);
        String treeId = DocumentsContract.getTreeDocumentId(this.treeUri);
        this.parentUri = DocumentsContract.buildDocumentUriUsingTree(this.treeUri, treeId);
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(this::loop, "cv60-saf-export");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
    }

    private void loop() {
        while (running) {
            try {
                scanOnce();
            } catch (Throwable t) {
                Log.w(TAG, "SAF sync failed: " + t.getMessage());
            }
            try {
                Thread.sleep(SCAN_INTERVAL_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void scanOnce() {
        File[] files = sourceDirectory.listFiles();
        if (files == null) {
            return;
        }
        Map<String, DocInfo> children = listChildren();
        for (File file : files) {
            if (!file.isFile() || file.getName().startsWith(".")) {
                continue;
            }
            String name = file.getName();
            long size = file.length();
            long modified = file.lastModified();
            String stamp = size + ":" + modified;
            String previous = lastStamp.put(name, stamp);
            if (previous == null || !previous.equals(stamp)) {
                // Wait until a file has stopped growing (video recording, JPEG
                // rewrite, manifest update) before copying it.
                continue;
            }
            if (stamp.equals(exportedStamp.get(name))) {
                continue;
            }
            DocInfo target = children.get(name);
            if (target != null && target.size == size
                    && target.lastModified > 0 && target.lastModified >= modified) {
                exportedStamp.put(name, stamp);
                continue;
            }
            try {
                Uri documentUri = target != null
                        ? DocumentsContract.buildDocumentUriUsingTree(treeUri, target.documentId)
                        : DocumentsContract.createDocument(resolver, parentUri,
                        mimeType(name), name);
                if (documentUri == null) {
                    continue;
                }
                copy(file, documentUri);
                exportedStamp.put(name, stamp);
                children.put(name, new DocInfo(
                        DocumentsContract.getDocumentId(documentUri),
                        size, System.currentTimeMillis()));
                Log.i(TAG, "Exported " + name);
            } catch (Throwable t) {
                Log.w(TAG, "Export failed for " + name + ": " + t.getMessage());
            }
        }
    }

    private Map<String, DocInfo> listChildren() {
        Map<String, DocInfo> result = new HashMap<>();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri, DocumentsContract.getTreeDocumentId(treeUri));
        String[] projection = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                DocumentsContract.Document.COLUMN_MIME_TYPE
        };
        try (Cursor cursor = resolver.query(childrenUri, projection, null, null, null)) {
            if (cursor == null) {
                return result;
            }
            int idColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
            int modifiedColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
            int mimeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
            while (cursor.moveToNext()) {
                if (mimeColumn >= 0
                        && DocumentsContract.Document.MIME_TYPE_DIR.equals(
                        cursor.getString(mimeColumn))) {
                    continue;
                }
                String id = idColumn >= 0 ? cursor.getString(idColumn) : null;
                String name = nameColumn >= 0 ? cursor.getString(nameColumn) : null;
                if (id == null || name == null) {
                    continue;
                }
                long size = sizeColumn >= 0 && !cursor.isNull(sizeColumn)
                        ? cursor.getLong(sizeColumn) : -1L;
                long modified = modifiedColumn >= 0 && !cursor.isNull(modifiedColumn)
                        ? cursor.getLong(modifiedColumn) : 0L;
                result.put(name, new DocInfo(id, size, modified));
            }
        } catch (Throwable t) {
            Log.w(TAG, "Cannot list SAF children: " + t.getMessage());
        }
        return result;
    }

    private void copy(File source, Uri target) throws Exception {
        try (InputStream input = new FileInputStream(source);
             OutputStream output = resolver.openOutputStream(target, "wt")) {
            if (output == null) {
                throw new java.io.IOException("output stream is null");
            }
            copyStream(input, output);
        } catch (IllegalArgumentException | SecurityException | java.io.FileNotFoundException e) {
            // Some providers do not understand "wt"; "w" is the common fallback.
            try (InputStream input = new FileInputStream(source);
                 OutputStream output = resolver.openOutputStream(target, "w")) {
                if (output == null) {
                    throw new java.io.IOException("output stream is null");
                }
                copyStream(input, output);
            }
        }
    }

    private static void copyStream(InputStream input, OutputStream output) throws Exception {
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            if (read > 0) {
                output.write(buffer, 0, read);
            }
        }
        output.flush();
    }

    private static String mimeType(String name) {
        String lower = name.toLowerCase(java.util.Locale.US);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".json")) {
            return "application/json";
        }
        if (lower.endsWith(".mp4")) {
            return "video/mp4";
        }
        return "application/octet-stream";
    }
}
