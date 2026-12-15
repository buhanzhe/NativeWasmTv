package xiao.bu.tv;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;

/** Worker-thread PNG cache. Callers include the source URL in the identity. */
final class ChannelLogoCache {
    static final long VALID_MS = 24L * 60L * 60L * 1000L;
    static final String DIRECTORY = "channel-logos-v1";
    static final long MAX_BYTES = 32L * 1024L * 1024L;
    static final int MAX_FILES = 4096;
    private static final long RESERVE = 32L * 1024L * 1024L;
    private final File directory;
    private long bytes = -1;
    private int count;

    static final class Entry {
        final Bitmap bitmap;
        final long savedAt;
        Entry(Bitmap bitmap, long savedAt) { this.bitmap = bitmap; this.savedAt = savedAt; }
        boolean fresh(long now) { return now >= savedAt && now - savedAt < VALID_MS; }
    }

    ChannelLogoCache(File cacheDirectory) { directory = new File(cacheDirectory, DIRECTORY); }

    boolean hasRoom() { return directory.getParentFile().getUsableSpace() >= RESERVE; }

    File fileFor(String name) throws IOException {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(name.trim().getBytes("UTF-8"));
            char[] hex = "0123456789abcdef".toCharArray();
            StringBuilder key = new StringBuilder(68);
            for (byte b : hash) { key.append(hex[(b & 255) >>> 4]); key.append(hex[b & 15]); }
            return new File(directory, key.append(".png").toString());
        } catch (Exception error) { throw new IOException("Unable to name logo cache", error); }
    }

    private boolean usable(File file, long saved, long now) {
        long size = file.length();
        return size > 0 && size <= 512 * 1024 && now >= saved && now - saved < VALID_MS;
    }

    // The background sweep need not decode every already cached PNG.
    boolean fresh(String name, long now) {
        try {
            File file = fileFor(name);
            return usable(file, file.lastModified(), now);
        } catch (IOException ignored) { return false; }
    }

    Entry read(String name, long now) {
        try {
            File file = fileFor(name);
            long saved = file.lastModified();
            if (!usable(file, saved, now)) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0
                    || bounds.outWidth > ChannelLogoLoader.MAX_DIMENSION || bounds.outHeight > ChannelLogoLoader.MAX_DIMENSION
                    || !"image/png".equals(bounds.outMimeType)) return null;
            Bitmap bitmap = BitmapFactory.decodeFile(file.getPath());
            return bitmap == null ? null : new Entry(bitmap, saved);
        } catch (Exception ignored) { return null; }
    }

    void write(String name, Bitmap bitmap, long now) throws IOException {
        write(name, bitmap, now, () -> false);
    }
    interface Cancelled { boolean get(); }
    void write(String name, Bitmap bitmap, long now, Cancelled cancelled) throws IOException {
        File target = fileFor(name);
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) throw new IOException("Cannot create logo cache");
        if (!hasRoom()) return;
        File temporary = File.createTempFile("logo-", ".tmp", directory);
        try {
            FileOutputStream output = new FileOutputStream(temporary);
            try {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("Cannot encode logo PNG");
            } finally { output.close(); }
            synchronized (ChannelLogoCache.class) {
                if (cancelled.get()) return;
                long previous = target.length();
                long size = temporary.length();
                if (!temporary.setLastModified(now) || !temporary.renameTo(target))
                    throw new IOException("Cannot publish logo cache");
                if (bytes >= 0) {
                    bytes += size - previous;
                    if (previous == 0) count++;
                }
                if (bytes < 0 || bytes > MAX_BYTES || count > MAX_FILES) trim(now);
            }
        } finally { if (temporary.exists()) temporary.delete(); }
    }

    private void trim(long now) {
        File[] files = directory.listFiles();
        if (files == null) return;
        bytes = 0; count = 0;
        java.util.HashMap<File, Long> dates = new java.util.HashMap<>();
        for (File file : files) {
            if (!file.getName().endsWith(".png")) continue;
            long date = file.lastModified();
            if ((now < date || now - date >= VALID_MS) && file.delete()) continue;
            dates.put(file, date); bytes += file.length(); count++;
        }
        if (bytes <= MAX_BYTES && count <= MAX_FILES) return;
        // Amortize pruning across a batch instead of sorting the directory on every write.
        java.util.ArrayList<File> oldest = new java.util.ArrayList<>(dates.keySet());
        java.util.Collections.sort(oldest, (a,b) -> dates.get(a).compareTo(dates.get(b)));
        for (File file : oldest) {
            if (bytes <= MAX_BYTES * 9 / 10 && count <= MAX_FILES * 9 / 10) break;
            long length = file.length();
            if (file.delete()) { bytes -= length; count--; }
        }
    }
}
