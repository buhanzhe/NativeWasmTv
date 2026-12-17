package xiao.bu.tv;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;

/** User-initiated boot preference. All receivers and MainActivity use the main process. */
public final class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "BootReceiver";
    private static final String QUICK_BOOT = "android.intent.action.QUICKBOOT_POWERON";
    private static final String RETRY = "xiao.bu.tv.BOOT_RETRY";
    private static final long STARTUP_MS = 120_000L;
    private static final long RETRY_MS = 6_000L;
    private static final long EXPIRE_MS = 30_000L;
    private static final String SESSION = "auto_start_session";
    private static final String REQUESTED_AT = "auto_start_requested_at";
    private static final String ATTEMPTS = "auto_start_attempts";
    private static final int WAITING_FOR_DESKTOP = -1;
    private static final String DELAY_SECONDS = "auto_start_delay_seconds";
    private static String session;
    private static Boolean receiversEnabled;

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || QUICK_BOOT.equals(action)
                || RETRY.equals(action)) {
            start(context, action);
        }
    }

    /** Vendor screen-on broadcasts are not proof of a reboot. Never accept them later. */
    public static final class TvStartup extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            if (SystemClock.elapsedRealtime() > STARTUP_MS) return;
            String action = intent == null ? null : intent.getAction();
            if ("android.intent.action.LETV_SCREENON".equals(action)
                    || "com.duokan.duokanplayer.BOOT_COMPLETED".equals(action)) {
                start(context, action);
            }
        }
    }

    /** Old firmware can miss BOOT_COMPLETED but still announce a usable LAN link. */
    public static final class NetworkReady extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            if (Build.VERSION.SDK_INT >= 26 || SystemClock.elapsedRealtime() > STARTUP_MS
                    || intent == null || !enabled(context)) return;
            String action = intent.getAction();
            if (!"android.net.wifi.STATE_CHANGE".equals(action)
                    && !"android.net.conn.CONNECTIVITY_CHANGE".equals(action)
                    && !"android.net.ethernet.ETH_STATE_CHANGED".equals(action)
                    && !"mitv.network.ethernet.action.ETHERNET_STATE_CHANGED".equals(action)) return;
            try {
                ConnectivityManager cm = (ConnectivityManager)
                        context.getSystemService(Context.CONNECTIVITY_SERVICE);
                NetworkInfo link = cm == null ? null : cm.getActiveNetworkInfo();
                if (link != null && link.isConnected()
                        && (link.getType() == ConnectivityManager.TYPE_WIFI
                        || link.getType() == ConnectivityManager.TYPE_ETHERNET)) {
                    start(context, action);
                }
            } catch (RuntimeException error) {
                AppLog.w(TAG, "Cannot check startup network", error);
            }
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(MainActivity.PREFERENCES, Context.MODE_PRIVATE);
    }

    private static boolean enabled(Context context) {
        return prefs(context).getBoolean(MainActivity.AUTO_START, false);
    }

    static int delaySeconds(Context context) {
        if (Build.VERSION.SDK_INT >= 29) return 0;
        return prefs(context).getInt(DELAY_SECONDS, Build.VERSION.SDK_INT >= 26 ? 6 : 0);
    }

    static void setDelaySeconds(Context context, int seconds) {
        if (Build.VERSION.SDK_INT >= 29 || (seconds != 0 && seconds != 3 && seconds != 6 && seconds != 10))
            throw new IllegalArgumentException("不支持的开机延时");
        prefs(context).edit().putInt(DELAY_SECONDS, seconds).apply();
    }

    static synchronized void setEnabled(Context context, boolean enabled) {
        SharedPreferences.Editor editor = prefs(context).edit().putBoolean(MainActivity.AUTO_START, enabled);
        if (enabled) {
            // Enabling the switch via the web UI takes effect on the next boot.
            editor.putString(SESSION, session(context)).putInt(ATTEMPTS, 0)
                    .putLong(REQUESTED_AT, SystemClock.elapsedRealtime()).apply();
        } else {
            editor.remove(SESSION).remove(REQUESTED_AT).remove(ATTEMPTS).apply();
        }
        updateAlarm(context, 0);
        configureReceivers(context, enabled);
    }

    static synchronized void onForeground(Context context) {
        boolean enabled = enabled(context);
        configureReceivers(context, enabled);
        if (!enabled) return;
        SharedPreferences p = prefs(context);
        boolean current = session(context).equals(p.getString(SESSION, ""));
        if (current && p.getInt(ATTEMPTS, 0) == 0) return;
        if (current) {
            updateAlarm(context, 0);
            long elapsed = SystemClock.elapsedRealtime() - p.getLong(REQUESTED_AT, 0);
            if (elapsed <= EXPIRE_MS) AppLog.i(TAG, "Boot activity resumed after " + elapsed + "ms");
        }
        p.edit().putString(SESSION, session).putInt(ATTEMPTS, 0)
                .putLong(REQUESTED_AT, SystemClock.elapsedRealtime()).apply();
    }

    private static void configureReceivers(Context context, boolean enable) {
        if (receiversEnabled != null && receiversEnabled == enable) return;
        // Keep the original boot receiver available on upgrade. After the first
        // visit, opt-out also prevents Android from cold-starting Application.
        try {
            setReceiver(context, BootReceiver.class, enable, true);
            setReceiver(context, TvStartup.class, enable, true);
            setReceiver(context, NetworkReady.class, enable && Build.VERSION.SDK_INT < 26, false);
            receiversEnabled = enable;
        } catch (RuntimeException error) {
            AppLog.w(TAG, "Cannot configure startup receivers", error);
        }
    }

    private static void setReceiver(Context context, Class<?> receiver, boolean enabled,
            boolean manifestDefault) {
        ComponentName name = new ComponentName(context, receiver);
        PackageManager pm = context.getPackageManager();
        int state = enabled == manifestDefault ? PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                : enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        if (pm.getComponentEnabledSetting(name) != state) {
            pm.setComponentEnabledSetting(name, state, PackageManager.DONT_KILL_APP);
        }
    }

    private static synchronized void start(Context context, String action) {
        if (!enabled(context)) return;
        SharedPreferences p = prefs(context);
        long now = SystemClock.elapsedRealtime();
        boolean current = session(context).equals(p.getString(SESSION, ""));
        long since = now - p.getLong(REQUESTED_AT, 0);
        boolean alarm = RETRY.equals(action);
        int attempts = p.getInt(ATTEMPTS, 0);
        boolean retry = alarm && attempts == 1;
        if (alarm) {
            if (!current || Build.VERSION.SDK_INT >= 29 || since > EXPIRE_MS) return;
            if (retry ? since < RETRY_MS
                    : attempts != WAITING_FOR_DESKTOP || since < delaySeconds(context) * 1000L) return;
        } else if (current && !(QUICK_BOOT.equals(action) && since > STARTUP_MS)) {
            return;
        }
        if (((NtvApplication) context.getApplicationContext()).hasVisibleActivities()) {
            onForeground(context);
            return;
        }
        // Some TV desktops take focus after BOOT_COMPLETED. Wait without holding a
        // receiver or service open. Manual launch and opt-out cancel the same alarm.
        if (!alarm) {
            long delay = delaySeconds(context) * 1000L;
            if (delay > 0 && updateAlarm(context, delay)) {
                p.edit().putString(SESSION, session).putLong(REQUESTED_AT, now)
                        .putInt(ATTEMPTS, WAITING_FOR_DESKTOP).apply();
                AppLog.i(TAG, "Waiting for desktop action=" + action + " delayMs=" + delay);
                return;
            }
        }
        // Claim the boot before starting. Wi-Fi, Ethernet and the launcher can report it
        // back-to-back, even across a main-process restart. Only a resume confirms success.
        p.edit().putString(SESSION, session).putLong(REQUESTED_AT, now)
                .putInt(ATTEMPTS, retry ? 2 : 1).apply();
        if (!retry && Build.VERSION.SDK_INT < 29) updateAlarm(context, RETRY_MS);
        Intent launch = new Intent(context, MainActivity.class)
                .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(launch);
            AppLog.i(TAG, "Requested boot launch action=" + action + " uptimeMs=" + now);
        } catch (RuntimeException error) {
            AppLog.w(TAG, "Boot launch rejected action=" + action, error);
        }
    }

    private static boolean updateAlarm(Context context, long delayMs) {
        if (Build.VERSION.SDK_INT >= 29) return false;
        try {
            AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (alarms == null) return false;
            boolean schedule = delayMs > 0;
            int flags = schedule ? PendingIntent.FLAG_CANCEL_CURRENT : PendingIntent.FLAG_NO_CREATE;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pending = PendingIntent.getBroadcast(context, 0,
                    new Intent(context, BootReceiver.class).setAction(RETRY), flags);
            if (schedule) {
                long due = SystemClock.elapsedRealtime() + delayMs;
                if (Build.VERSION.SDK_INT >= 19) alarms.setExact(AlarmManager.ELAPSED_REALTIME, due, pending);
                else alarms.set(AlarmManager.ELAPSED_REALTIME, due, pending);
            } else if (pending != null) {
                alarms.cancel(pending);
                pending.cancel();
            }
            return true;
        } catch (RuntimeException error) {
            AppLog.w(TAG, "Cannot update startup alarm", error);
            return false;
        }
    }

    // Unlike wall time, the boot counter and legacy kernel ID survive network time sync.
    private static String session(Context context) {
        if (session != null) return session;
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                int count = Settings.Global.getInt(context.getContentResolver(),
                        Settings.Global.BOOT_COUNT, -1);
                if (count >= 0) return session = "boot-" + count;
            } catch (RuntimeException ignored) { }
        }
        try (BufferedReader reader = new BufferedReader(
                new FileReader("/proc/sys/kernel/random/boot_id"))) {
            String id = reader.readLine();
            if (id != null && !id.isEmpty()) return session = id;
        } catch (IOException | SecurityException ignored) { }
        long origin = System.currentTimeMillis() - SystemClock.elapsedRealtime();
        long saved = prefs(context).getLong("auto_start_origin", 0);
        if (Math.abs(origin - saved) > 5000L) {
            prefs(context).edit().putLong("auto_start_origin", origin).apply();
            saved = origin;
        }
        return session = "time-" + saved;
    }
}
