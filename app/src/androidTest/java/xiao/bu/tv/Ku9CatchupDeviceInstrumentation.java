package xiao.bu.tv;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLConnection;

import tv.danmaku.ijk.media.player.IMediaPlayer;

/** Exercises a script-backed M3U archive entry through the programme list. */
public final class Ku9CatchupDeviceInstrumentation extends Instrumentation {
    private volatile MainActivity activity;
    private Bundle args;
    private Channel channel;
    private ChannelCatalog.Group[] fixture;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        args = arguments;
        start();
    }

    @Override public void callActivityOnResume(Activity resumed) {
        super.callActivityOnResume(resumed);
        if (resumed instanceof MainActivity) activity = (MainActivity) resumed;
    }

    private Object field(String name) throws Exception {
        Field field = MainActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(activity);
    }

    private void set(String name, Object value) throws Exception {
        Field field = MainActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(activity, value);
    }

    private Object invoke(String name, Class<?>[] types, Object... values) throws Exception {
        Method method = MainActivity.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(activity, values);
    }

    private interface UiAction { void run() throws Exception; }
    private interface Condition { boolean reached() throws Exception; }

    private void ui(UiAction action) throws Exception {
        final Exception[] failure = {null};
        runOnMainSync(() -> {
            try { action.run(); }
            catch (Exception error) { failure[0] = error; }
        });
        if (failure[0] != null) throw failure[0];
    }

    private static void await(Condition condition, String message) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 35000L;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition.reached()) return;
            SystemClock.sleep(70L);
        }
        throw new AssertionError(message);
    }

    private byte[] read(String url) throws Exception {
        URLConnection connection = NetworkClient.open(new URL(url));
        connection.setConnectTimeout(7000);
        connection.setReadTimeout(10000);
        try (InputStream input = connection.getInputStream();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }

    private void selectProgram(long start) throws Exception {
        ui(() -> {
            ChannelCatalog.GROUPS = fixture;
            invoke("openChannelList", new Class<?>[0]);
            set("browsingGroupIndex", 0);
            set("epgExpanded", true);
            invoke("showEpgForBrowsingChannel", new Class<?>[] {int.class}, 0);
        });
        waitForIdleSync();
        ui(() -> {
            EpgListAdapter adapter = (EpgListAdapter) field("epgAdapter");
            EpgManager guide = (EpgManager) field("epgManager");
            // Bind after the list expansion. On legacy devices the opening
            // animation can defer the first adapter refresh.
            adapter.showPrograms(guide.programsFor(channel), channel);
            for (int i = 0; i < adapter.getCount(); i++) {
                EpgManager.Program program = adapter.getItem(i);
                if (program.startMillis == start) {
                    if (program.stopMillis > System.currentTimeMillis()) {
                        throw new IllegalStateException("The fixture programme has not ended");
                    }
                    if ((Integer) invoke("browsingChannelPosition", new Class<?>[0]) != 0) {
                        throw new IllegalStateException("The guide is not browsing the fixture channel");
                    }
                    invoke("playEpgProgram", new Class<?>[] {int.class}, i);
                    if (field("pendingCatchupScript") == null && field("catchupPreloader") == null) {
                        throw new IllegalStateException("The programme selection did not start a replay");
                    }
                    return;
                }
            }
            throw new IllegalStateException("Programme absent from guide: " + start
                    + ", loaded guide entries=" + guide.programsFor(channel).size()
                    + ", visible entries=" + adapter.getCount() + ", guide error=" + guide.getLastError());
        });
    }

    private boolean playing(boolean catchup) throws Exception {
        IMediaPlayer player = (IMediaPlayer) field("player");
        return player != null && player.isPlaying() && (Boolean) field("prepared")
                && (Boolean) field("videoRenderingStarted")
                && (field("catchupProgram") != null) == catchup;
    }

    private void failedArchiveKeepsLive(long start, String label) throws Exception {
        int request = (Integer) field("playRequestId");
        IMediaPlayer live = (IMediaPlayer) field("player");
        selectProgram(start);
        await(() -> field("pendingCatchupScript") == null && field("catchupPreloader") == null,
                label + ": catchup never settled");
        if ((Integer) field("playRequestId") != request || field("player") != live || !playing(false)) {
            throw new AssertionError(label + ": current live player changed");
        }
    }

    @Override public void onStart() {
        int status = Activity.RESULT_CANCELED;
        Bundle result = new Bundle();
        ChannelCatalog.Group[] original = ChannelCatalog.GROUPS;
        try {
            String base = args.getString("base");
            long denied = Long.parseLong(args.getString("denied"));
            long wrong = Long.parseLong(args.getString("wrong"));
            long valid = Long.parseLong(args.getString("valid"));
            Context context = getTargetContext();
            context.startActivity(new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            await(() -> activity != null, "Activity did not resume");
            SystemClock.sleep(600);

            Method parse = PlaylistManager.class.getDeclaredMethod("parse", byte[].class, String.class);
            parse.setAccessible(true);
            ChannelCatalog.Group[] groups = (ChannelCatalog.Group[]) parse.invoke(null,
                    read(base + "/playlist.m3u"), base + "/playlist.m3u");
            fixture = groups;
            channel = groups[0].channels[0];
            if (!Ku9ScriptResolver.isKu9Source(channel.sourceUrl(0)) || channel.catchupFor(0) == null) {
                throw new AssertionError("Missing script source or archive metadata");
            }
            String guide = base + "/guide.xml";
            ui(() -> {
                ChannelCatalog.GROUPS = groups;
                set("epgUrls", new String[] {guide});
                set("epgUrl", guide);
                set("epgEnabled", true);
                set("currentGroupIndex", 0);
                set("currentChannelIndex", 0);
                set("currentSourceIndex", 0);
                invoke("startChannel", new Class<?>[] {int.class}, 0);
                EpgManager manager = (EpgManager) field("epgManager");
                manager.setPriorityChannels(groups[0].channels);
                manager.rebuild(new String[] {guide}, true, null);
            });
            EpgManager manager = (EpgManager) field("epgManager");
            await(() -> manager.programsFor(channel).size() == 3, "Guide did not load all three programmes");
            await(() -> playing(false), "No live first frame");
            failedArchiveKeepsLive(denied, "HTTP 403");
            failedArchiveKeepsLive(wrong, "Wrong archive window");
            selectProgram(valid);
            await(() -> playing(true) && (Boolean) field("catchupTimeVerified"), "No verified archive first frame");

            IMediaPlayer archive = (IMediaPlayer) field("player");
            long duration = (Long) invoke("seekableDuration", new Class<?>[0]);
            if (duration < 30000L) throw new AssertionError("Archive has no seekable duration: " + duration);
            ui(() -> invoke("seekPlayback", new Class<?>[] {long.class}, 20000L));
            await(() -> archive.getCurrentPosition() > 20400L, "Archive seek did not resume video");
            long afterSeek = archive.getCurrentPosition();
            ui(() -> invoke("returnToLive", new Class<?>[0]));
            await(() -> playing(false) && field("player") != archive, "Return to live did not render");
            result.putString("stream", "PASS: HTTP 403 and wrong time left live playing, "
                    + "programme-list archive played and sought to " + afterSeek + " ms, returned to live\n");
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", android.util.Log.getStackTraceString(failure));
        } finally {
            ChannelCatalog.GROUPS = original;
            try {
                if (activity != null) ui(() -> activity.finish());
            } catch (Exception ignored) { }
        }
        finish(status, result);
    }
}
