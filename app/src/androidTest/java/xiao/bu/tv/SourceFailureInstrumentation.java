package xiao.bu.tv;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

/** Deterministic failure callbacks; does not depend on a live provider failing. */
public final class SourceFailureInstrumentation extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    private static Field field(String name) throws Exception {
        Field f = MainActivity.class.getDeclaredField(name); f.setAccessible(true); return f;
    }
    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            final MainActivity activity = (MainActivity) startActivitySync(new Intent(
                    getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            runOnMainSync(() -> {
                ChannelCatalog.Group[] saved = ChannelCatalog.GROUPS;
                try {
                    Method fail = MainActivity.class.getDeclaredMethod("handleUnavailableSource", String.class, String.class);
                    fail.setAccessible(true);
                    String primary = "http://127.0.0.1:9/primary.m3u8";
                    Channel single = new Channel("1", "Single source", "single", primary, null, null);
                    Channel multi = single.withAdditionalUrl("http://127.0.0.1:9/backup.m3u8");
                    ChannelCatalog.GROUPS = new ChannelCatalog.Group[]{new ChannelCatalog.Group(
                            "Source failure test", ChannelCatalog.SOURCE_CUSTOM, new Channel[]{single, multi})};
                    ((AtomicInteger) field("catalogLoadGeneration").get(activity)).incrementAndGet();
                    field("quickChannel").set(activity, null);
                    field("currentGroupIndex").setInt(activity, 0);
                    field("currentChannelIndex").setInt(activity, 0);
                    field("currentSourceIndex").setInt(activity, 0);
                    field("triedCustomSources").setInt(activity, 1);
                    field("autoSwitchSource").setBoolean(activity, false);
                    fail.invoke(activity, "解析失败", "java.net.SocketTimeoutException: timeout");
                    if (field("currentSourceIndex").getInt(activity) != 0)
                        throw new AssertionError("Single-source network failure changed the selection");
                    field("currentChannelIndex").setInt(activity, 1);
                    fail.invoke(activity, "解析失败", "java.net.SocketTimeoutException: timeout");
                    if (field("currentSourceIndex").getInt(activity) != 1)
                        throw new AssertionError("Network failure did not try the configured backup");
                    fail.invoke(activity, "解析失败", "频道资源不可用");
                    if (field("currentSourceIndex").getInt(activity) != 1) throw new AssertionError("Exhausted sources looped");
                } catch (Exception e) { throw new RuntimeException(e); }
                finally {
                    ChannelCatalog.GROUPS = saved;
                    activity.finish();
                }
            });
            result.putString("stream", "PASS single-line network notice, one backup attempt with automatic timeout disabled, and no loop\n");
            finish(-1, result);
        } catch (Throwable e) { result.putString("stream", "FAIL " + e); finish(0, result); }
    }
}
