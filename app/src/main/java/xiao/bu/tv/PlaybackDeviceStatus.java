package xiao.bu.tv;

import android.app.ActivityManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.SystemClock;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Samples system services without waiting for Binder on the playback thread. */
final class PlaybackDeviceStatus {
    private static final Executor WORKER = Executors.newFixedThreadPool(2, task -> {
        Thread thread = new Thread(task, "playback-device-status");
        thread.setDaemon(true);
        return thread;
    });

    private static volatile long totalMemoryBytes;

    private static final Probe<Boolean> NETWORK = new Probe<>(2000L, context -> {
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) return null;
        NetworkInfo network = manager.getActiveNetworkInfo();
        return network == null || !network.isConnected();
    });

    private static final Probe<ActivityManager.MemoryInfo> MEMORY = new Probe<>(5000L, context -> {
        ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (manager == null) return null;
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(info);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
            long total = Api16.totalMemory(info);
            if (total > 0) totalMemoryBytes = total;
        }
        return info;
    });

    private PlaybackDeviceStatus() { }

    static boolean isNetworkDisconnected(Context context) {
        return Boolean.TRUE.equals(NETWORK.read(context));
    }

    static ActivityManager.MemoryInfo memory(Context context) {
        return MEMORY.read(context);
    }

    static long totalMemoryBytes() {
        return totalMemoryBytes;
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.JELLY_BEAN)
    private static final class Api16 {
        static long totalMemory(ActivityManager.MemoryInfo info) { return info.totalMem; }
    }

    private interface Reader<T> {
        T read(Context context);
    }

    private static final class Probe<T> {
        private final long interval;
        private final Reader<T> reader;
        private boolean pending;
        private long refreshAt;
        private T value;

        Probe(long interval, Reader<T> reader) {
            this.interval = interval;
            this.reader = reader;
        }

        synchronized T read(Context context) {
            long now = SystemClock.elapsedRealtime();
            if (!pending && now >= refreshAt) {
                Context app = context.getApplicationContext();
                pending = true;
                WORKER.execute(() -> refresh(app));
            }
            // Use the last observation while a normal refresh is in flight.
            return now < refreshAt + interval ? value : null;
        }

        private void refresh(Context context) {
            T next = null;
            try {
                next = reader.read(context);
            } catch (RuntimeException ignored) {
                // A broken service is an unknown result. Try again after the interval.
            } finally {
                synchronized (this) {
                    value = next;
                    refreshAt = SystemClock.elapsedRealtime() + interval;
                    pending = false;
                }
            }
        }
    }
}
