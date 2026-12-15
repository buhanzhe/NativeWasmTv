package xiao.bu.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Build;
import android.view.View;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** Keep status bars hidden; use device defaults unless the user chooses immersive startup. */
final class FullscreenPolicy {
    static final String PREFERENCE = "fullscreen_startup";
    private static final AtomicBoolean FEATURE_QUERY_STARTED = new AtomicBoolean();
    private static volatile DeviceFeatures features;

    private static final class DeviceFeatures {
        final boolean leanback;
        final boolean television;
        final boolean touchscreen;

        DeviceFeatures(PackageManager packages) {
            leanback = packages.hasSystemFeature("android.software.leanback");
            television = packages.hasSystemFeature("android.hardware.type.television");
            touchscreen = packages.hasSystemFeature("android.hardware.touchscreen");
        }
    }

    private FullscreenPolicy() { }

    static void warm(Context context) {
        if (!FEATURE_QUERY_STARTED.compareAndSet(false, true)) return;
        Context app = context.getApplicationContext();
        Thread worker = new Thread(() -> {
            try {
                features = new DeviceFeatures(app.getPackageManager());
            } catch (RuntimeException unavailable) {
                // Some firmware temporarily loses package service during boot.
                // Resource configuration remains available for the window policy.
            }
        }, "device-features");
        worker.setDaemon(true);
        worker.start();
    }

    static boolean isEnabled(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(MainActivity.PREFERENCES, Context.MODE_PRIVATE);
        if (preferences.contains(PREFERENCE)) return preferences.getBoolean(PREFERENCE, false);
        return !isTelevision(context);
    }

    static boolean hasTelevisionUi(Context context) {
        int mode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK;
        DeviceFeatures known = features;
        return mode == Configuration.UI_MODE_TYPE_TELEVISION || known != null && known.leanback;
    }

    static boolean isTelevision(Context context) {
        if (hasTelevisionUi(context)) return true;
        String identity = (Build.MODEL + " " + Build.DEVICE + " " + Build.PRODUCT)
                .toLowerCase(Locale.US);
        // Older set-top boxes often report a normal UI mode and a generic model.
        if (identity.contains("tv")) return true;
        DeviceFeatures known = features;
        if (known != null) return known.leanback || known.television || !known.touchscreen;
        warm(context);
        return context.getResources().getConfiguration().touchscreen == Configuration.TOUCHSCREEN_NOTOUCH;
    }

    static int flags(Context context, boolean layoutBehindBars) {
        boolean immersive = isEnabled(context);
        int flags = View.SYSTEM_UI_FLAG_FULLSCREEN;
        if (immersive) flags |= View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
        if (layoutBehindBars && Build.VERSION.SDK_INT >= 16) {
            flags |= View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
            if (immersive) flags |= View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        }
        if (immersive && Build.VERSION.SDK_INT >= 19) flags |= View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        return flags;
    }
}
