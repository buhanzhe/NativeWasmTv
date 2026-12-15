package xiao.bu.tv;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Visible rows have their own queue. A single low-priority scan shares in-flight requests. */
final class ChannelLogoLoader {
    static final int MEMORY_BYTES = android.os.Build.VERSION.SDK_INT <= 19 ? 512 * 1024 : 1024 * 1024;
    static final int MAX_DIMENSION = 512;
    private static final int FIRST_SCREEN = 12;
    // Reserve room for a screen of ARGB thumbnails at the 56:30 display aspect.
    private static final int HOT_EDGE = (int) Math.sqrt(MEMORY_BYTES * 56d / (FIRST_SCREEN * 30 * 4)) - 1;
    private static int targetEdge(android.content.Context context) {
        float scale = context instanceof xiao.bu.tv.skin.SharedTvUi.Viewport
                ? ((xiao.bu.tv.skin.SharedTvUi.Viewport) context).themeScale()
                : context.getResources().getDisplayMetrics().density;
        int requested = Math.max(64, Math.min(256, Math.round(56f * scale * 1.5f)));
        int edge = 64; while (edge < requested) edge *= 2;
        return Math.min(edge, Math.max(HOT_EDGE, Math.round(56f * scale)));
    }
    static String cacheKey(android.content.Context context, String name, String url) {
        return key(url.trim(), targetEdge(context));
    }
    private static String key(String url, int edge) { return "size-v3\n" + url + "\n" + edge; }
    private static Bitmap thumbnail(Bitmap source, int edge) {
        // Sampled decodes can still be nearly twice the desired width and height.
        // Crop first so transparent padding cannot shrink the visible artwork.
        Bitmap cropped = trimTransparent(source);
        int width = cropped.getWidth(), height = cropped.getHeight();
        float factor = Math.min(edge / (float) width, (edge * 30f / 56f) / height);
        if (factor >= 1f) return cropped;
        Bitmap result = Bitmap.createScaledBitmap(cropped, Math.max(1, Math.round(width * factor)),
                Math.max(1, Math.round(height * factor)), true);
        if (result != cropped) cropped.recycle();
        return result;
    }
    private static Bitmap trimTransparent(Bitmap source) {
        if (!source.hasAlpha()) return source;
        int width = source.getWidth(), height = source.getHeight();
        int[] pixels = new int[width * height];
        source.getPixels(pixels, 0, width, 0, 0, width, height);
        int left = width, right = -1, top = height, bottom = -1;
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            if ((pixels[y * width + x] >>> 24) == 0) continue;
            left = Math.min(left, x); right = Math.max(right, x);
            top = Math.min(top, y); bottom = Math.max(bottom, y);
        }
        if (right < left || left == 0 && top == 0 && right == width - 1 && bottom == height - 1) return source;
        Bitmap cropped = Bitmap.createBitmap(right - left + 1, bottom - top + 1, Bitmap.Config.ARGB_8888);
        new android.graphics.Canvas(cropped).drawBitmap(source,
                new android.graphics.Rect(left, top, right + 1, bottom + 1),
                new android.graphics.Rect(0, 0, cropped.getWidth(), cropped.getHeight()), null);
        source.recycle(); return cropped;
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, ChannelLogoCache.Entry> cache = new LruCache<String, ChannelLogoCache.Entry>(MEMORY_BYTES) {
        @Override protected int sizeOf(String key, ChannelLogoCache.Entry entry) {
            return entry.bitmap.getRowBytes() * entry.bitmap.getHeight();
        }
    };
    private final LruCache<String, Long> failures = new LruCache<String, Long>(64);
    private final HashMap<String, Job> pending = new HashMap<String, Job>();
    private final ThreadPoolExecutor worker;
    private final ThreadPoolExecutor warmer = new ThreadPoolExecutor(1, 1, 10L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<Runnable>(2), r -> new Thread(r, "channel-logo-prefetch"));
    private volatile Sweep sweep;
    private ChannelLogoCache disk;
    private boolean closed;
    private volatile int generation;
    ChannelLogoLoader() {
        int threads = android.os.Build.VERSION.SDK_INT <= 19 ? 1 : 2;
        worker = new ThreadPoolExecutor(threads, threads, 10L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(24), new ThreadPoolExecutor.AbortPolicy());
        worker.allowCoreThreadTimeOut(true);
        warmer.allowCoreThreadTimeOut(true);
    }
    void prepare(android.content.Context context, ChannelCatalog.Group[] groups, EpgManager epg,
                 int group, int selected) {
        if (closed || groups.length == 0) return;
        if (disk == null) disk = new ChannelLogoCache(context.getApplicationContext().getCacheDir());
        if (sweep != null) warmer.remove(sweep);
        sweep = new Sweep(groups, epg, Math.max(0, Math.min(group, groups.length - 1)),
                selected, targetEdge(context), disk);
        warmer.execute(sweep);
    }

    // Only one candidate at a time, even with thousands of imported channels. Group
    // snapshots are immutable; matching aliases and checking files never touch Views.
    private final class Sweep implements Runnable {
        final ChannelCatalog.Group[] groups;
        final EpgManager epg;
        final int first, start, edge;
        final ChannelLogoCache store;
        final java.util.HashSet<String> seen = new java.util.HashSet<>();
        int groupOffset, offset;
        Sweep(ChannelCatalog.Group[] groups, EpgManager epg, int first, int selected, int edge,
              ChannelLogoCache store) {
            this.groups = groups; this.epg = epg; this.first = first; this.edge = edge; this.store = store;
            start = Math.max(0, Math.min(selected - 4, groups[first].channels.length - FIRST_SCREEN));
        }
        @Override public void run() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            while (sweep == this && groupOffset < groups.length) {
                Channel[] rows = groups[(first + groupOffset) % groups.length].channels;
                if (offset >= rows.length) { groupOffset++; offset = 0; continue; }
                boolean hot = groupOffset == 0 && offset < FIRST_SCREEN;
                if (!hot && (offset == FIRST_SCREEN || offset % 64 == 0) && !store.hasRoom()) break;
                Channel channel = rows[((groupOffset == 0 ? start : 0) + offset++) % rows.length];
                String url = (epg == null ? channel.logoUrl : epg.logoFor(channel)).trim();
                if ((!url.startsWith("https://") && !url.startsWith("http://")) || !seen.add(url)) continue;
                String key = key(url, edge);
                if (!hot && store.fresh(key, System.currentTimeMillis())) continue;
                main.post(() -> enqueue(key, url, hot));
                return;
            }
            main.post(() -> { if (sweep == this) sweep = null; });
        }
        void enqueue(String key, String url, boolean hot) {
            if (sweep != this) return;
            ChannelLogoCache.Entry entry = cache.get(key);
            Long failed = failures.get(key);
            long now = System.currentTimeMillis();
            if (entry != null && entry.fresh(now) || failed != null && failed > now) {
                warmer.execute(this);
                return;
            }
            Job existing = pending.get(key);
            if (existing != null) {
                existing.pass = this;
                existing.hot = hot;
                return;
            }
            Job job = new Job(key, url, edge, generation, store);
            job.pass = this; job.hot = hot;
            pending.put(key, job);
            warmer.execute(job);
        }
    }
    private static final class Request {
        final ChannelLogoLoader owner;
        final String name, key;
        final WeakReference<ImageView> view;
        boolean cancelled;
        long savedAt;
        Job job;
        Request(ChannelLogoLoader owner, ImageView target, String name, String key) {
            this.owner = owner;
            view = new WeakReference<ImageView>(target); this.name = name; this.key = key;
        }
    }
    boolean matchesChannel(ImageView view, String name) {
        Object tag = view.getTag();
        return tag instanceof Request && ((Request) tag).name.equals(name == null ? "" : name.trim());
    }
    void clear(ImageView view) {
        Object old = view.getTag(); view.setTag(null);
        if (old instanceof Request) {
            Request request = (Request) old; request.cancelled = true;
            Job job = request.job;
            if (job != null && job.pass == null && !job.hasTargets()) {
                job.cancelled = true; worker.remove(job);
                if (pending.get(job.key) == job) pending.remove(job.key);
            }
        }
        view.setImageDrawable(null); view.setVisibility(View.GONE);
    }
    void load(ImageView view, String channelName, String value) {
        String name = channelName == null ? "" : channelName.trim();
        String url = value == null ? "" : value.trim();
        String key = cacheKey(view.getContext(), name, url);
        long now = System.currentTimeMillis(); Object tag = view.getTag();
        ChannelLogoCache.Entry hit = cache.get(key); Long failedUntil = failures.get(key);
        if (tag instanceof Request) {
            Request old = (Request) tag;
            if (old.owner == this && !old.cancelled && old.key.equals(key)
                    && (old.job != null && !old.job.cancelled && pending.get(key) == old.job
                    || old.savedAt > 0 && now >= old.savedAt && now - old.savedAt < ChannelLogoCache.VALID_MS
                    || hit != null && hit.fresh(now) || failedUntil != null && now < failedUntil
                    || !url.startsWith("https://") && !url.startsWith("http://"))) return;
        }
        clear(view);
        if (closed || name.length() == 0) return;
        // Only a real decoded logo takes horizontal space in a channel row.
        view.setVisibility(View.GONE);
        Request request = new Request(this, view, name, key); view.setTag(request);
        if (hit != null && hit.fresh(now)) { show(request, hit); return; }
        cache.remove(key);
        if (failedUntil != null && now < failedUntil) return;
        if (!url.startsWith("https://") && !url.startsWith("http://")) return;
        Job job = pending.get(key);
        if (job == null) {
            if (disk == null) disk = new ChannelLogoCache(view.getContext().getApplicationContext().getCacheDir());
            job = new Job(key, url, targetEdge(view.getContext()), generation, disk); pending.put(key, job);
            request.job = job; job.targets.add(request);
            try { worker.execute(job); }
            catch (java.util.concurrent.RejectedExecutionException full) { pending.remove(key); job.cancelled = true; }
        } else { request.job = job; job.targets.add(request); }
    }
    private void show(Request request, ChannelLogoCache.Entry entry) {
        ImageView target = request.view.get();
        if (target == null || target.getTag() != request || request.cancelled) return;
        request.savedAt = entry.savedAt;
        target.setImageBitmap(entry.bitmap); target.setVisibility(View.VISIBLE);
    }
    private final class Job implements Runnable {
        final String key, url; final int edge, epoch; final ChannelLogoCache store;
        Sweep pass;
        boolean hot;
        final ArrayList<Request> targets = new ArrayList<Request>();
        volatile boolean cancelled;
        Job(String key, String url, int edge, int epoch, ChannelLogoCache store) { this.key = key; this.url = url; this.edge = edge; this.epoch = epoch; this.store = store; }
        // Main only. Workers never inspect View state.
        boolean hasTargets() {
            for (Request target : targets) {
                ImageView view = target.view.get();
                if (!target.cancelled && view != null && view.getTag() == target) return true;
            }
            return false;
        }
        boolean stopped() { return cancelled || epoch != generation || Thread.currentThread().isInterrupted(); }
        @Override public void run() {
            if (stopped()) return;
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            ChannelLogoCache.Entry found = null;
            HttpURLConnection connection = null;
            try {
                found = store.read(key, System.currentTimeMillis());
                if (found == null && !stopped()) {
                    // A total deadline also covers DNS, redirects and proxy retries.
                    connection = NetworkClient.openComponent(new URL(url), false, 4000);
                    connection.setConnectTimeout(2000); connection.setReadTimeout(2000);
                    byte[] data;
                    try (InputStream input = connection.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                        byte[] buffer = new byte[4096]; int count;
                        while ((count = input.read(buffer)) != -1) {
                            if (stopped()) return;
                            if (bytes.size() + count > 512 * 1024) throw new java.io.IOException("Large logo");
                            bytes.write(buffer, 0, count);
                        }
                        data = bytes.toByteArray();
                    }
                    if (stopped()) return;
                    BitmapFactory.Options options = new BitmapFactory.Options(); options.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(data, 0, data.length, options);
                    if (options.outWidth <= 0 || options.outHeight <= 0
                            || options.outWidth > 8192 || options.outHeight > 8192
                            || (long) options.outWidth * options.outHeight > 16L * 1024 * 1024)
                        throw new java.io.IOException("Invalid logo dimensions");
                    options.inSampleSize = 1;
                    // Retain more source pixels than the physical display slot;
                    // reducing 300px logos to 75px then enlarging them causes blur.
                    while (Math.max(options.outWidth, options.outHeight) / (2L * options.inSampleSize) >= edge) options.inSampleSize *= 2;
                    options.inJustDecodeBounds = false;
                    Bitmap decoded = BitmapFactory.decodeByteArray(data, 0, data.length, options);
                    if (decoded != null && !stopped()) {
                        decoded = thumbnail(decoded, edge);
                        long saved = System.currentTimeMillis(); found = new ChannelLogoCache.Entry(decoded, saved);
                        try { store.write(key, decoded, saved, this::stopped); } catch (java.io.IOException ignored) { }
                    }
                }
            } catch (Exception ignored) { /* Leave this row without a logo. */ }
            catch (OutOfMemoryError lowMemory) {
                // Stop optional downloads on memory-constrained TV boxes.
                main.post(() -> { if (epoch == generation) { sweep = null; cache.evictAll(); } });
            } finally { if (connection != null) connection.disconnect(); }
            final ChannelLogoCache.Entry result = found;
            main.post(new Runnable() { @Override public void run() {
                if (closed || stopped() || pending.get(key) != Job.this) return;
                pending.remove(key);
                if (result == null) failures.put(key, System.currentTimeMillis() + 60000L);
                else {
                    if (pass == null || hot || hasTargets()) cache.put(key, result);
                    else result.bitmap.recycle(); // Disk-only image, never handed to any View.
                    failures.remove(key);
                }
                for (Request target : targets) { target.job = null; if (result != null) show(target, result); }
                if (pass != null && pass == sweep) warmer.execute(pass);
            }});
        }
    }
    void cancelVisible() {
        java.util.Iterator<Job> jobs = pending.values().iterator();
        while (jobs.hasNext()) {
            Job job = jobs.next();
            if (job.pass == null) { job.cancelled = true; worker.remove(job); jobs.remove(); }
            for (Request target : job.targets) target.cancelled = true;
            job.targets.clear();
        }
    }
    void cancelPending() {
        sweep = null; warmer.getQueue().clear();
        generation++; for (Job job : pending.values()) job.cancelled = true;
        pending.clear(); worker.getQueue().clear();
    }
    void reset() {
        cancelPending(); disk = null;
        cache.evictAll(); failures.evictAll();
    }
    void close() {
        closed = true; reset(); worker.shutdownNow(); warmer.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }
}
