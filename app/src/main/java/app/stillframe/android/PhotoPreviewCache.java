package app.stillframe.android;

import android.graphics.Bitmap;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Set;

// Used on Sender.RELAY_WORKER so listing changes and preview downloads are serialized.
final class PhotoPreviewCache {
    private static final long MAX_BYTES = 48L * 1024 * 1024;
    private static final long MAX_ENTRY_BYTES = 8L * 1024 * 1024;
    private static final int MAX_ENTRIES = 512;
    private static final String SUFFIX = ".preview";
    private final File cacheDir;
    private final File directory;
    private final String prefix;

    PhotoPreviewCache(File cacheDir, String frame) {
        this.cacheDir = cacheDir;
        directory = new File(cacheDir, "gallery-previews");
        prefix = frameHash(frame) + "-";
    }

    Bitmap load(String key, int edge, Fetch fetch) throws Exception {
        File cached = entry(key);
        if (cached.isFile()) {
            try {
                Bitmap bitmap = PhotoFiles.decode(cached, edge);
                cached.setLastModified(System.currentTimeMillis());
                return bitmap;
            } catch (IOException | RuntimeException error) {
                cached.delete();
            }
        }

        File temporary = File.createTempFile("frame-preview-", ".tmp", cacheDir);
        try {
            fetch.into(temporary);
            Bitmap bitmap = PhotoFiles.decode(temporary, edge);
            if (temporary.length() <= MAX_ENTRY_BYTES && (directory.isDirectory() || directory.mkdir())
                    && temporary.renameTo(cached)) {
                trim();
            }
            return bitmap;
        } finally {
            temporary.delete();
        }
    }

    void retain(Set<String> keys) {
        File[] cached = directory.listFiles((dir, name) -> name.startsWith(prefix) && name.endsWith(SUFFIX));
        if (cached == null) return;
        for (File file : cached) {
            String name = file.getName();
            String key = name.substring(prefix.length(), name.length() - SUFFIX.length());
            if (!keys.contains(key)) file.delete();
        }
    }

    void remove(String key) {
        entry(key).delete();
    }

    void clear() {
        retain(Collections.emptySet());
    }

    private File entry(String key) {
        return new File(directory, prefix + key + SUFFIX);
    }

    private void trim() {
        File[] cached = directory.listFiles((dir, name) -> name.endsWith(SUFFIX));
        if (cached == null) return;
        long bytes = 0;
        for (File file : cached) bytes += file.length();
        int count = cached.length;
        if (bytes <= MAX_BYTES && count <= MAX_ENTRIES) return;
        Arrays.sort(cached, Comparator.comparingLong(File::lastModified));
        for (File file : cached) {
            long size = file.length();
            if (file.delete()) {
                bytes -= size;
                count--;
                if (bytes <= MAX_BYTES && count <= MAX_ENTRIES) break;
            }
        }
    }

    private static String frameHash(String frame) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(frame.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                hex.append(Character.forDigit((value & 0xff) >>> 4, 16));
                hex.append(Character.forDigit(value & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new AssertionError(error);
        }
    }

    interface Fetch {
        void into(File destination) throws Exception;
    }
}
