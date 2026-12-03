package xiao.bu.tv;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowManager;
import android.widget.ListView;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import tv.danmaku.ijk.media.player.IMediaPlayer;

/** Measures actual TV guide/card updates against the large local XMLTV benchmark. */
public final class EpgProgressInstrumentation extends Instrumentation {
    private static final String BASE = "http://127.0.0.1:39739";
    private static final Class<?>[] NO_TYPES = new Class<?>[0];
    private MainActivity activity;
    private EpgManager manager;
    private int rounds;
    private String lastSource;
    private String repairSource;
    private String cacheSource;
    private Channel[] benchmarkChannels;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        rounds = Integer.parseInt(arguments.getString("rounds", "5"));
        repairSource = arguments.getString("repairSource");
        cacheSource = arguments.getString("cacheSource");
        start();
    }

    private interface Query<T> { T get() throws Exception; }

    private <T> T ui(Query<T> query) throws Exception {
        AtomicReference<T> result = new AtomicReference<T>();
        AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        runOnMainSync(() -> {
            try { result.set(query.get()); }
            catch (Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) throw new AssertionError(failure.get());
        return result.get();
    }

    private Field field(String name) throws Exception {
        Field field = MainActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private Object get(String name) throws Exception { return field(name).get(activity); }
    private void set(String name, Object value) throws Exception { field(name).set(activity, value); }

    private Object call(String name, Class<?>[] types, Object... arguments) throws Exception {
        Method method = MainActivity.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(activity, arguments);
    }

    private static void require(boolean condition, String failure) {
        if (!condition) throw new AssertionError(failure);
    }

    private Channel channel(int index) {
        return new Channel(Integer.toString(index + 1), "Perf sample " + index,
                "progress-" + index, BASE + "/clip.mp4", null, null, null, "test-" + index);
    }

    private long playingPosition() throws Exception {
        IMediaPlayer player = (IMediaPlayer) get("player");
        return player != null && (Boolean) get("prepared") && (Boolean) get("videoRenderingStarted")
                && player.isPlaying() ? player.getCurrentPosition() : -1;
    }

    private boolean visibleProgrammeRows(int firstChannel) throws Exception {
        ListView list = (ListView) get("channelList");
        if (list.getChildCount() < 2) return false;
        for (int offset = 0; offset < 2; offset++) {
            TextView programme = (TextView) list.getChildAt(offset).findViewById(R.id.channel_item_program);
            if (programme == null || programme.getVisibility() != View.VISIBLE
                    || !programme.getText().toString().contains("Channel " + (firstChannel + offset) + " programme"))
                return false;
        }
        return true;
    }

    private long restartVideo() throws Exception {
        int previousRequest = ui(() -> {
            int request = (Integer) get("playRequestId");
            call("closeChannelList", NO_TYPES);
            set("currentGroupIndex", 0);
            set("currentChannelIndex", 0);
            set("currentSourceIndex", 0);
            call("startChannel", new Class<?>[]{int.class}, 0);
            return request;
        });
        long waitForVideo = SystemClock.elapsedRealtime() + 30000L;
        while (ui(() -> (Integer) get("playRequestId") == previousRequest || playingPosition() < 200)
                && SystemClock.elapsedRealtime() < waitForVideo)
            SystemClock.sleep(150);
        long initialPosition = ui(this::playingPosition);
        require(ui(() -> (Integer) get("playRequestId") != previousRequest) && initialPosition >= 200,
                "Fixture video did not render");
        return initialPosition;
    }

    private JSONObject measureRound(int round) throws Exception {
        int group = (round - 1) % 2;
        long initialPosition = restartVideo();
        String source = BASE + "/guide.xml.gz?progress=" + SystemClock.elapsedRealtime();
        lastSource = source;
        long started = ui(() -> {
            long now = SystemClock.elapsedRealtime();
            call("handleWebSettings", new Class<?>[]{JSONObject.class},
                    new JSONObject().put("epgEnabled", true).put("epgUrls", new JSONArray().put(source)));
            call("openChannelList", new Class<?>[]{boolean.class}, false);
            ((View) get("epgToggle")).performClick();
            require((Boolean) get("epgExpanded"), "Loading guide could not be opened");
            if (group != 0) call("showChannelMenu", new Class<?>[]{int.class}, group);
            call("focusEpgList", NO_TYPES);
            TextView status = (TextView) get("epgStatus");
            require(status.isShown() && status.getText().toString().contains("正在加载"),
                    "Missing loading placeholder after group selection");
            require(status.hasFocus(), "Remote focus did not enter the loading placeholder");
            return now;
        });

        long firstProgramme = -1, groupReady = -1, complete = -1;
        long deadline = started + 175000L;
        while (SystemClock.elapsedRealtime() < deadline) {
            int state = ui(() -> {
                require((Boolean) get("epgExpanded"), "Guide closed while the user was reading it");
                require((Integer) get("browsingGroupIndex") == group, "Browse group changed during refresh");
                TextView card = (TextView) get("channelEpg");
                int result = card.getVisibility() == View.VISIBLE
                        && card.getText().toString().contains("Channel 0 programme") ? 1 : 0;
                if (visibleProgrammeRows(group * 2)) result |= 2;
                if (((EpgListAdapter) get("epgAdapter")).getCount() > 0) {
                    if (manager.isLoading() && ((TextView) get("epgStatus"))
                            .getText().toString().contains("正在更新")) result |= 4;
                    if (((View) get("epgList")).hasFocus()) result |= 8;
                }
                if (!manager.isLoading() && source.equals(manager.getLoadedUrl())) result |= 16;
                return result;
            });
            long elapsed = SystemClock.elapsedRealtime() - started;
            if (firstProgramme < 0 && (state & 1) != 0) firstProgramme = elapsed;
            if (groupReady < 0 && (state & 14) == 14) groupReady = elapsed;
            if ((state & 16) != 0) { complete = elapsed; break; }
            SystemClock.sleep(175);
        }
        require(firstProgramme >= 0 && groupReady >= 0 && complete > groupReady,
                "Card, focused guide or visible rows did not update before persistence: "
                        + firstProgramme + "/" + groupReady + "/" + complete + " " + manager.getLastError());
        long playbackDeadline = SystemClock.elapsedRealtime() + 15000L;
        long played = ui(this::playingPosition) - initialPosition;
        while (played < 10000 && SystemClock.elapsedRealtime() < playbackDeadline) {
            SystemClock.sleep(150);
            played = ui(this::playingPosition) - initialPosition;
        }
        require(played >= 10000, "Playback did not advance by ten seconds");
        return new JSONObject().put("round", round).put("group", group + 1)
                .put("currentMs", firstProgramme).put("groupMs", groupReady)
                .put("completeMs", complete).put("playbackMs", played);
    }

    private JSONObject measureCachePriority() throws Exception {
        final long started = SystemClock.elapsedRealtime();
        AtomicLong prioritized = new AtomicLong(-1L);
        EpgManager[] cold = new EpgManager[1];
        cold[0] = new EpgManager(getTargetContext(), () -> {
            require(!cold[0].programsFor(benchmarkChannels[0]).isEmpty()
                    && !cold[0].programsFor(benchmarkChannels[1]).isEmpty()
                    && cold[0].programsFor(benchmarkChannels[4]).isEmpty(), "SQLite did not prioritize the selected rows");
            prioritized.set(SystemClock.elapsedRealtime() - started);
        });
        cold[0].setPriorityChannels(new Channel[]{benchmarkChannels[0], benchmarkChannels[1]});
        cold[0].restoreCached(new String[]{lastSource}, null);
        long deadline = started + 120000L;
        while (cold[0].isLoading() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100);
        require(prioritized.get() >= 0 && !cold[0].programsFor(benchmarkChannels[4]).isEmpty(),
                "Warm cache did not publish priority rows and then the complete guide, previewMs="
                        + prioritized.get() + " loading=" + cold[0].isLoading());
        return new JSONObject().put("priorityMs", prioritized.get())
                .put("completeMs", SystemClock.elapsedRealtime() - started);
    }

    private void verifyLegacyRepair(Context context) throws Exception {
        EpgManager repaired = new EpgManager(context);
        repaired.restoreCached(new String[]{repairSource}, null);
        long deadline = SystemClock.elapsedRealtime() + 175000L;
        while (repaired.isLoading() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(150);
        require(!repaired.programsFor(benchmarkChannels[0]).isEmpty()
                && !repaired.programsFor(benchmarkChannels[4]).isEmpty(),
                "Previously malformed legacy cache was not rebuilt from its XML backup");
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        try {
            Context context = getTargetContext();
            require(context.getPackageName().endsWith(".epgprogress"), "Isolated test package required");
            context.getSharedPreferences(MainActivity.PREFERENCES, 0).edit()
                    .putBoolean("epg_enabled", false).putString("player_engine", "ijk")
                    .putString("decode_mode", "software").commit();
            TvUiPlugin.select(context, "builtin");
            benchmarkChannels = new Channel[]{channel(0), channel(1), channel(2), channel(3), channel(400)};
            if (repairSource != null) {
                verifyLegacyRepair(context);
                Bundle progress = new Bundle();
                progress.putString("stream", "PASS legacy SQLite repair from XML backup\n");
                sendStatus(2, progress);
            }
            activity = (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            ui(() -> {
                activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                ((java.util.concurrent.atomic.AtomicInteger) get("catalogLoadGeneration")).incrementAndGet();
                ChannelCatalog.GROUPS = new ChannelCatalog.Group[]{
                    new ChannelCatalog.Group("Fixture One", ChannelCatalog.SOURCE_CUSTOM,
                            new Channel[]{benchmarkChannels[0], benchmarkChannels[1]}),
                    new ChannelCatalog.Group("Fixture Two", ChannelCatalog.SOURCE_CUSTOM,
                            new Channel[]{benchmarkChannels[2], benchmarkChannels[3]})};
                manager = (EpgManager) get("epgManager");
                return null;
            });
            JSONArray records = new JSONArray();
            if (cacheSource != null) {
                lastSource = cacheSource;
                restartVideo();
            }
            for (int round = 1; cacheSource == null && round <= rounds; round++) {
                JSONObject row = measureRound(round);
                records.put(row);
                Bundle progress = new Bundle();
                progress.putString("stream", "EPG round " + row + "\n");
                sendStatus(2, progress);
            }
            result.putString("stream", new JSONObject().put("rounds", records)
                    .put("sqlite", measureCachePriority()).toString() + "\n");
            status = Activity.RESULT_OK;
        } catch (Throwable error) {
            result.putString("stream", android.util.Log.getStackTraceString(error));
        } finally {
            if (activity != null) runOnMainSync(() -> activity.finish());
            finish(status, result);
        }
    }
}
