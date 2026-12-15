package xiao.bu.channel.files;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Keeps the picture decoder and video retriever off the browser and playback threads. */
final class FileThumbnails {
    private static final class Request {
        final ArrayList<WeakReference<FileUi.Card>> cards = new ArrayList<>();
        Future<?> task;
        void watch(FileUi.Card card) {
            for (WeakReference<FileUi.Card> view : cards) if (view.get() == card) return;
            cards.add(new WeakReference<>(card));
        }
    }
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor images = worker("files-picture-thumb");
    private final ThreadPoolExecutor videos = worker("files-video-thumb");
    private final Map<BrowserEntry,Request> pending = new HashMap<>();
    private final Map<BrowserEntry,Boolean> unavailable = new LinkedHashMap<BrowserEntry,Boolean>(40,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<BrowserEntry,Boolean> entry) { return size() > 96; }
    };
    private final LruCache<BrowserEntry,Bitmap> cache = new LruCache<BrowserEntry,Bitmap>(
            (int)Math.min(5L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 12)) {
        @Override protected int sizeOf(BrowserEntry entry,Bitmap image) { return image.getRowBytes() * image.getHeight(); }
    };
    private volatile boolean closed;

    FileThumbnails(Context context) { this.context = context.getApplicationContext(); }

    private static ThreadPoolExecutor worker(String name) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(24),
                r -> new Thread(r, name));
    }

    void show(FileUi.Card card, BrowserEntry entry, SmbSession smb, boolean allowDecode) {
        if (closed || (entry.type != BrowserEntry.Type.IMAGE && entry.type != BrowserEntry.Type.VIDEO)) return;
        Bitmap found = cache.get(entry);
        if (found != null) { card.setThumbnail(entry, found); return; }
        if (!allowDecode || unavailable.get(entry) != null || (entry.kind == 2 && smb == null)) return;
        Request job = pending.get(entry);
        if (job != null) { job.watch(card); return; }
        Request request = new Request();
        request.watch(card);
        pending.put(entry, request);
        try {
            ThreadPoolExecutor pool = entry.type == BrowserEntry.Type.IMAGE ? images : videos;
            request.task = pool.submit(() -> {
                Bitmap decoded;
                try { decoded = MediaPreview.thumbnail(context, entry, smb); }
                catch (Exception | LinkageError | OutOfMemoryError unsupported) { decoded = null; }
                Bitmap result = decoded;
                if (!closed) main.post(() -> receive(entry, request, result));
            });
        } catch (RejectedExecutionException busy) {
            pending.remove(entry);
        }
    }
    Bitmap cached(BrowserEntry entry) { return cache.get(entry); }

    private void receive(BrowserEntry entry, Request request, Bitmap result) {
        if (closed || pending.get(entry) != request) return;
        pending.remove(entry);
        if (result == null) { unavailable.put(entry, true); return; }
        cache.put(entry, result);
        for (WeakReference<FileUi.Card> weak : request.cards) {
            FileUi.Card card = weak.get();
            if (card != null) card.setThumbnail(entry, result);
        }
    }

    void cancel() {
        for (Request request : pending.values()) request.task.cancel(true);
        pending.clear();
        images.purge();
        videos.purge();
    }

    void retain(List<BrowserEntry> visible) {
        Iterator<Map.Entry<BrowserEntry,Request>> iterator = pending.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<BrowserEntry,Request> item = iterator.next();
            if (!visible.contains(item.getKey())) {
                item.getValue().task.cancel(true);
                iterator.remove();
            }
        }
        images.purge();
        videos.purge();
    }

    void clear() { unavailable.clear();cache.evictAll(); }

    void close() {
        closed = true;
        cancel();
        images.shutdownNow();
        videos.shutdownNow();
        main.removeCallbacksAndMessages(null);
        clear();
    }
}
