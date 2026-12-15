package xiao.bu.tv;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** Management worker only. Count and remove the same allowlisted files, never the whole sandbox. */
final class SystemCache {
    private static final AtomicBoolean clearing = new AtomicBoolean();
    private static final long STALE_MS = 24L * 60 * 60 * 1000;
    private final Context app;
    private final File cache;
    private final File activeMedia;
    private final long staleBefore = System.currentTimeMillis() - STALE_MS;
    private boolean failed;

    SystemCache(Context context, File activeMedia) throws IOException {
        app = context.getApplicationContext();
        cache = app.getCacheDir().getCanonicalFile();
        this.activeMedia = activeMedia == null ? null : activeMedia.getCanonicalFile();
    }

    private static final class Size {
        long images, epg, web, other;
        long total() { return images + epg + web + other; }
        JSONObject json() throws Exception {
            return new JSONObject().put("bytes", total()).put("images", images)
                    .put("epg", epg).put("web", web).put("other", other);
        }
    }

    JSONObject request(boolean clear, EpgManager guide, Runnable resetImages,
                       BrowserCacheClear.Action clearWeb) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("Cache I/O on UI");
        if (!clear) return measure().json();
        if (!clearing.compareAndSet(false, true)) throw new ControlRequestException(409, "正在清理缓存，请稍候");
        try {
            Size before = measure();
            CountDownLatch ready = new CountDownLatch(1);
            new Handler(Looper.getMainLooper()).post(() -> {
                resetImages.run();
                ready.countDown();
            });
            if (!ready.await(3, TimeUnit.SECONDS)) throw new IOException("设备繁忙，请稍后重试");
            synchronized (ChannelLogoCache.class) { logos(true); }
            try { AlbumArtLoader.clearCache(app); }
            catch (IOException e) { failed = true; AppLog.w("SystemCache", "Cover cache", e); }
            other(true);
            boolean busy = false;
            if (before.epg > 0) {
                try { busy = guide == null || !guide.clearDiskIfIdle(); }
                catch (Exception e) { failed = true; AppLog.w("SystemCache", "Guide cache", e); }
            }
            if (before.web > 0) {
                BrowserCacheClear.Result result = BrowserCacheClear.clear(app, clearWeb);
                if (result.busy || result.error != null) failed = true;
            }
            Size after = measure();
            return after.json().put("clearedBytes", Math.max(0, before.total() - after.total()))
                    .put("warning", failed ? "部分缓存未清理，请稍后重试" : busy ? "节目单正在更新，已跳过其缓存" : "");
        } finally { clearing.set(false); }
    }

    private Size measure() throws IOException {
        Size size = new Size();
        size.web = BrowserCacheClear.measure(app);
        size.images = logos(false);
        for (File f : children(new File(cache, "album-art-v1")))
            if (!f.getName().startsWith("journal")) size.images += file(f, false);
        for (File f : children(app.getFilesDir().getCanonicalFile()))
            if (EpgManager.isCacheXml(f.getName())) size.epg += file(f, false);
        File db = app.getDatabasePath(EpgManager.DATABASE_NAME);
        for (String suffix : new String[]{"", "-wal", "-shm", "-journal"})
            size.epg += file(new File(db.getParentFile().getCanonicalFile(), db.getName() + suffix), false);
        size.other = other(false);
        return size;
    }

    private long logos(boolean clear) throws IOException {
        long bytes = 0;
        for (File f : children(new File(cache, ChannelLogoCache.DIRECTORY)))
            if (f.getName().endsWith(".png") || staleTemp(f)) bytes += file(f, clear);
        return bytes;
    }

    private boolean staleTemp(File f) {
        return f.getName().endsWith(".tmp") && f.lastModified() < staleBefore;
    }

    private long other(boolean clear) throws IOException {
        long bytes = 0;
        for (File f : children(new File(cache, "ku9-scripts")))
            if (f.getName().endsWith(".js") || staleTemp(f)) bytes += file(f, clear);
        for (File f : children(new File(cache, "folia-metadata")))
            if (f.getName().endsWith(".json") || staleTemp(f)) bytes += file(f, clear);
        for (File session : children(new File(cache, "playback-replay"))) {
            if (PlaybackReplayCache.active(session) || !session.getName().matches("[a-f0-9-]{36}")) continue;
            for (File f : children(session)) if (f.getName().matches("[0-9]+")) bytes += file(f, clear);
            if (clear && session.equals(session.getCanonicalFile())) session.delete();
        }
        for (File f : children(cache)) {
            String name = f.getName();
            if (f.equals(activeMedia) || f.lastModified() >= staleBefore) continue;
            if (name.startsWith("epg-download-") || name.startsWith("file-preview-")
                    || name.startsWith("video-frame-") || name.startsWith("ijk-source-")
                    || name.startsWith("quick-media-") || name.startsWith("splash-upload-")
                    || name.startsWith("ntv-heif-")) bytes += file(f, clear);
        }
        return bytes + abandonedBlBuffer(clear);
    }

    private long abandonedBlBuffer(boolean clear) throws IOException {
        File buffer = new File(cache, "bl-vod.buffer"), lease = new File(cache, "bl-vod.lock");
        if (!buffer.isFile() || !lease.isFile() || !lease.equals(lease.getCanonicalFile())) return 0;
        // Dalvik may allow a second lock in the same process. Never open the lease for
        // a buffer written this session (old filesystems round modification times).
        long cutoff = NtvApplication.STARTED_AT - 2000;
        if (buffer.lastModified() >= cutoff) return 0;
        // Cooperate with BlDiskBuffer's exclusive lease in other processes.
        try (RandomAccessFile lock = new RandomAccessFile(lease, "rw")) {
            FileLock held = lock.getChannel().tryLock();
            if (held == null) return 0;
            try { return buffer.lastModified() < cutoff ? file(buffer, clear) : 0; }
            finally { held.release(); }
        } catch (OverlappingFileLockException active) { return 0; }
    }

    private static File[] children(File dir) throws IOException {
        File[] entries = dir.isDirectory() && dir.equals(dir.getCanonicalFile()) ? dir.listFiles() : null;
        return entries == null ? new File[0] : entries;
    }

    private long file(File file, boolean clear) throws IOException {
        if (!file.isFile() || !file.equals(file.getCanonicalFile())) return 0;
        long length = file.length();
        if (clear && !file.delete() && file.exists()) failed = true;
        return length;
    }
}
