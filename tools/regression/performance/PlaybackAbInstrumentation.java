package xiao.bu.tv;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.WindowManager;
import android.webkit.WebView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLConnection;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import tv.danmaku.ijk.media.player.AndroidMediaPlayer;
import tv.danmaku.ijk.media.player.IMediaPlayer;
import tv.danmaku.ijk.media.player.IjkMediaPlayer;

/** Only for the two disposable debug application IDs built by performance_ab.py. */
public final class PlaybackAbInstrumentation extends Instrumentation {
    private static final int SAMPLE_MS = 80;
    private static final String READ_WEB_MEDIA = "JSON.stringify((function(){var a=document.querySelectorAll('video,audio');"
            + "for(var i=0;i<a.length;i++){var m=a[i];if(m.readyState>=2 && m.currentTime>0.12 && !m.paused)"
            + "return {position:Math.round(m.currentTime*1000),width:m.videoWidth||0,height:m.videoHeight||0};}return {};})())";

    private Bundle args;
    private volatile MainActivity activity;
    private ChannelCatalog.Group[] fixtureCatalog;
    private Method selectChannel;
    private Field requestId, activeChannel, player, prepared, rendered, systemFirstFrame;
    private Field loading, buffering, loadError, loadErrorRequest, webSource, webView, webEngine, continuousTs, timing, currentGroup, currentChannel, catalogGeneration;
    private volatile int previousRequest;

    @Override public void onCreate(Bundle value) {
        super.onCreate(value);
        args = value == null ? new Bundle() : value;
        start();
    }

    @Override public void callActivityOnCreate(Activity created, Bundle state) {
        if (created instanceof MainActivity) created.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        super.callActivityOnCreate(created, state);
    }

    @Override public void callActivityOnResume(Activity resumed) {
        super.callActivityOnResume(resumed);
        if (resumed instanceof MainActivity) activity = (MainActivity) resumed;
    }

    @Override public void onStart() {
        Context context = getTargetContext();
        PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock awake = power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                | PowerManager.ACQUIRE_CAUSES_WAKEUP, "ntv:playback-ab");
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        UsbLoopbackBridge bridge = null;
        try {
            String app = context.getPackageName();
            if (!app.equals("xiao.bu.tv.perf182") && !app.equals("xiao.bu.tv.perfcurrent"))
                throw new IllegalStateException("Refusing to modify non-test package " + app);
            awake.acquire(900000L);
            if ("true".equals(args.getString("usbBridge"))) bridge = new UsbLoopbackBridge();
            initializeFields();
            String batch = args.getString("batch");
            JSONArray input = new JSONArray(read(args.getString("plan")));
            for (int i = 0; i < input.length(); i++) {
                JSONObject source = input.getJSONObject(i);
                if (source.getString("id").startsWith("cjs-")) {
                    CjsPluginRuntime.initialize(context);
                    CjsPluginRuntime.prepareSource(source.getString("url"));
                    break;
                }
            }
            SharedPreferences preferences = context.getSharedPreferences(MainActivity.PREFERENCES, Context.MODE_PRIVATE);
            boolean saved = preferences.edit().putString("player_engine", "ijk").putString("decode_mode", "auto")
                    .putString("web_source_engine", "system").putBoolean("remember_channel_web_engine", false)
                    .putBoolean("web_view_auto_play", true).remove("continuous_ts_enabled")
                    .putBoolean("auto_switch_source", false).putInt("auto_switch_source_seconds", 0)
                    .putBoolean("neighbor_probe_enabled", false).putBoolean("show_debug_info", false)
                    .putBoolean("auto_update_channel_list", false).commit();
            if (!saved) throw new IllegalStateException("Cannot save test settings");
            Channel[] channels = new Channel[input.length()];
            for (int i = 0; i < channels.length; i++) {
                JSONObject source = input.getJSONObject(i);
                channels[i] = new Channel(String.valueOf(i + 1), source.getString("id"), "ab",
                        source.getString("url"), null, null);
            }
            context.startActivity(new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            long resumeDeadline = SystemClock.elapsedRealtime() + 18000L;
            while (activity == null && SystemClock.elapsedRealtime() < resumeDeadline) SystemClock.sleep(80);
            if (activity == null) throw new IllegalStateException("MainActivity did not resume");
            SystemClock.sleep(1300);
            runOnMainSync(() -> {
                try {
                    ((AtomicInteger) catalogGeneration.get(activity)).incrementAndGet();
                    fixtureCatalog = new ChannelCatalog.Group[]{
                            new ChannelCatalog.Group("Playback A/B", ChannelCatalog.SOURCE_CUSTOM, channels)};
                    ChannelCatalog.GROUPS = fixtureCatalog;
                    currentGroup.setInt(activity, 0);
                    currentChannel.setInt(activity, channels.length - 1);
                } catch (Exception failure) { throw new IllegalStateException(failure); }
            });
            for (int i = 0; i < input.length(); i++) {
                JSONObject target = input.getJSONObject(i);
                JSONObject row = measure(i, channels[i], target);
                row.put("round", batch).put("android", Build.VERSION.RELEASE)
                        .put("package", context.getPackageName()).put("versionName", BuildConfig.VERSION_NAME)
                        .put("effectiveWebEngine", webEngine.get(activity))
                        .put("continuousTs", continuousTs == null ? JSONObject.NULL : continuousTs.getBoolean(activity));
                Bundle progress = new Bundle();
                progress.putString("stream", "AB_CASE " + row + "\n");
                sendStatus(0, progress);
            }
            status = Activity.RESULT_OK;
            result.putString("stream", "AB_COMPLETE=" + input.length() + "\n");
        } catch (Throwable failure) {
            result.putString("stream", "AB_SETUP_ERROR=" + android.util.Log.getStackTraceString(failure) + "\n");
        } finally {
            if (bridge != null) bridge.close();
            if (awake.isHeld()) awake.release();
            if (activity != null) runOnMainSync(() -> activity.finish());
            finish(status, result);
        }
    }

    private JSONObject measure(int index, Channel target, JSONObject spec) throws Exception {
        final long[] start = new long[1];
        runOnMainSync(() -> {
            try {
                if (ChannelCatalog.GROUPS != fixtureCatalog) {
                    ((AtomicInteger) catalogGeneration.get(activity)).incrementAndGet();
                    ChannelCatalog.GROUPS = fixtureCatalog;
                    currentChannel.setInt(activity, fixtureCatalog[0].channels.length - 1);
                }
                currentGroup.setInt(activity, 0);
                previousRequest = requestId.getInt(activity);
                start[0] = SystemClock.elapsedRealtime();
                selectChannel.invoke(activity, index, 0);
            } catch (Exception failure) { throw new IllegalStateException(failure); }
        });
        long began = start[0];
        long timeout = spec.optLong("timeoutMs", 14000L);
        long hold = spec.optLong("holdMs", 2200L);
        String url = spec.getString("url");
        String page = url.startsWith("webview://") ? url.substring("webview://".length()) : "";
        Snapshot state = sample(target, page);
        while (!state.ready && (state.error.isEmpty() || state.loading || SystemClock.elapsedRealtime() - began < 900L)
                && SystemClock.elapsedRealtime() - began < timeout) {
            SystemClock.sleep(SAMPLE_MS);
            state = sample(target, page);
        }
        JSONObject row = new JSONObject().put("case", spec.getString("id"));
        if (!state.ready) return row.put("status", "no-first-frame").put("elapsedMs", SystemClock.elapsedRealtime() - began)
                .put("error", state.error).put("timing", timing(state.request));

        long first = SystemClock.elapsedRealtime();
        int firstRequest = state.request;
        String backend = state.backend;
        String readiness = state.readiness;
        int width = state.width, height = state.height;
        long lastPosition = state.position, active = 0L, lastMovement = first, maxGap = 0L;
        long bufferSince = 0L, maxBuffer = 0L;
        int fpsSamples = 0;
        double fpsSum = 0;
        long watchDeadline = first + hold;
        while (SystemClock.elapsedRealtime() < watchDeadline && state.error.isEmpty()) {
            SystemClock.sleep(SAMPLE_MS);
            state = sample(target, page);
            if (state.request != firstRequest) {
                state.error = "Playback request changed during observation";
                break;
            }
            long now = SystemClock.elapsedRealtime();
            if (now - first >= 2000 && state.outputFps >= 0 && state.outputFps < 1000) {
                fpsSum += state.outputFps;
                fpsSamples++;
            }
            if (state.ready && state.position > lastPosition + 18) {
                active += Math.min(1200L, state.position - lastPosition);
                maxGap = Math.max(maxGap, now - lastMovement);
                lastMovement = now;
                lastPosition = state.position;
            } else if (state.ready && state.position < lastPosition - 400L) {
                lastPosition = state.position;
            }
            if (state.buffering) {
                if (bufferSince == 0L) bufferSince = now;
                maxBuffer = Math.max(maxBuffer, now - bufferSince + SAMPLE_MS);
            } else bufferSince = 0L;
        }
        maxGap = Math.max(maxGap, SystemClock.elapsedRealtime() - lastMovement);
        if (fpsSamples > 0) row.put("meanOutputFps", Math.round(10 * fpsSum / fpsSamples) / 10.0);
        boolean stable = state.ready && state.error.isEmpty() && active >= hold * 0.72
                && maxGap < 2500L && maxBuffer < 2200L;
        return row.put("status", stable ? "stable" : "interrupted").put("firstMs", first - began)
                .put("watchMs", SystemClock.elapsedRealtime() - first).put("playedMs", active)
                .put("maxGapMs", maxGap).put("maxBufferMs", maxBuffer).put("backend", backend)
                .put("width", width).put("height", height).put("error", state.error).put("readiness", readiness)
                .put("timing", timing(state.request));
    }

    private Snapshot sample(Channel target, String page) throws Exception {
        Snapshot state = new Snapshot();
        CountDownLatch webDone = new CountDownLatch(1);
        runOnMainSync(() -> {
            try {
                state.request = requestId.getInt(activity);
                state.loading = loading.getBoolean(activity);
                if (state.request == previousRequest) return;
                state.buffering = buffering.getBoolean(activity);
                if (loadErrorRequest.getInt(activity) == state.request) {
                    Object value = loadError.get(activity);
                    state.error = value == null ? "" : value.toString();
                }
                IMediaPlayer media = (IMediaPlayer) player.get(activity);
                if (media != null && target == activeChannel.get(activity) && prepared.getBoolean(activity)) {
                    state.position = media.getCurrentPosition();
                    state.width = media.getVideoWidth();
                    state.height = media.getVideoHeight();
                    boolean callback = media instanceof AndroidMediaPlayer
                            ? systemFirstFrame.getInt(activity) == state.request : rendered.getBoolean(activity);
                    boolean clockReady = state.position >= 100 && media.isPlaying();
                    boolean legacyInferred = Build.VERSION.SDK_INT <= 15 && media instanceof AndroidMediaPlayer
                            && rendered.getBoolean(activity) && clockReady;
                    state.ready = (callback || legacyInferred) && state.width > 0 && state.height > 0;
                    if (state.ready) {
                        state.backend = media.getClass().getSimpleName();
                        state.readiness = callback ? "frame-callback" : "legacy-video-clock";
                        if (media instanceof IjkMediaPlayer)
                            state.outputFps = ((IjkMediaPlayer) media).getVideoOutputFramesPerSecond();
                    }
                }
                if (state.ready || page.isEmpty() || Build.VERSION.SDK_INT < 19) return;
                WebSourceView panel = (WebSourceView) webSource.get(activity);
                if (panel == null || !panel.isPageVisible()) return;
                WebView browser = (WebView) webView.get(panel);
                if (browser == null || browser.getUrl() == null || !browser.getUrl().startsWith(page)) return;
                state.webRequest = true;
                browser.evaluateJavascript(READ_WEB_MEDIA, value -> {
                    try {
                        Object decoded = new JSONTokener(value).nextValue();
                        JSONObject mediaState = new JSONObject(String.valueOf(decoded));
                        state.position = mediaState.optLong("position");
                        state.width = mediaState.optInt("width");
                        state.height = mediaState.optInt("height");
                        state.ready = state.position > 120 && state.width > 0 && state.height > 0;
                        state.backend = "WebView";
                        state.readiness = "web-media-clock";
                    } catch (Exception ignored) { }
                    webDone.countDown();
                });
            } catch (Exception failure) {
                state.error = failure.getClass().getSimpleName();
            }
        });
        if (state.webRequest) webDone.await(330L, TimeUnit.MILLISECONDS);
        return state;
    }

    private String timing(int request) throws IllegalAccessException {
        ChannelStartupTiming tracker = (ChannelStartupTiming) timing.get(activity);
        return tracker == null ? "" : tracker.format(request);
    }

    private static final class Snapshot {
        int request, width, height;
        long position;
        float outputFps = -1;
        boolean ready, loading, buffering, webRequest;
        String backend = "", error = "", readiness = "";
    }

    private void initializeFields() throws Exception {
        selectChannel = MainActivity.class.getDeclaredMethod("switchChannel", int.class, int.class);
        selectChannel.setAccessible(true);
        requestId = field(MainActivity.class, "playRequestId");
        activeChannel = field(MainActivity.class, "activePlayerChannel");
        player = field(MainActivity.class, "player");
        prepared = field(MainActivity.class, "prepared");
        rendered = field(MainActivity.class, "videoRenderingStarted");
        systemFirstFrame = field(MainActivity.class, "systemFirstFrameRequestId");
        loading = field(MainActivity.class, "loadingActive");
        buffering = field(MainActivity.class, "buffering");
        loadError = field(MainActivity.class, "loadError");
        loadErrorRequest = field(MainActivity.class, "loadErrorRequestId");
        webSource = field(MainActivity.class, "webSourceView");
        webView = field(WebSourceView.class, "webView");
        webEngine = field(MainActivity.class, "webSourceEngine");
        try { continuousTs = field(MainActivity.class, "continuousTsEnabled"); }
        catch (NoSuchFieldException ignored) { }
        timing = field(MainActivity.class, "channelStartupTiming");
        currentGroup = field(MainActivity.class, "currentGroupIndex");
        currentChannel = field(MainActivity.class, "currentChannelIndex");
        catalogGeneration = field(MainActivity.class, "catalogLoadGeneration");
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field value = owner.getDeclaredField(name);
        value.setAccessible(true);
        return value;
    }

    private static String read(String url) throws Exception {
        URLConnection plan = new URL(url).openConnection();
        plan.setConnectTimeout(5000);
        plan.setReadTimeout(5000);
        try (InputStream input = plan.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > 65536) throw new IllegalArgumentException("Plan too large");
                output.write(buffer, 0, count);
            }
            return output.toString("UTF-8");
        }
    }
}
