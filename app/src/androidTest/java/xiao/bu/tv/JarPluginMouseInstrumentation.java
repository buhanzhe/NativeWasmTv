package xiao.bu.tv;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.GridView;

import java.io.File;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;
import org.json.JSONObject;

/** Opens release JARs through MainActivity and exercises the same input as the management page. */
public final class JarPluginMouseInstrumentation extends Instrumentation {
    private static final String RELEASE = "https://github.com/buhanzhe/ntv-plugin/releases/download/v1.0.7/";
    private MainActivity activity;
    private JarChannelRuntime runtime;
    private String fixture;
    private boolean forceMirror;
    private final StringBuilder report = new StringBuilder();

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        fixture = args.getString("fixture", "");
        forceMirror = "true".equals(args.getString("mirror"));
        start();
    }

    @Override public void onStart() {
        int result = Activity.RESULT_CANCELED;
        try {
            activity = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            onMain(() -> activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON));
            runtime = (JarChannelRuntime) get(activity, "jarChannelRuntime");
            await("activity window", () -> activity.hasWindowFocus(), 12000);
            SystemClock.sleep(1500);
            if (forceMirror) {
                Field client = OfficialJarRelease.class.getDeclaredField("client");
                client.setAccessible(true);
                client.set(null, new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
                    throw new java.net.SocketTimeoutException("test direct release timeout");
                }).build());
                GithubProxy.setEnabled(true);
            }
            String station = fixture.isEmpty() ? "http://www.饭太硬.cc/tv" : fixture + "/tvbox";
            String blConfig = fixture.isEmpty() ? "" : "?testPreferences=true&apiOrigin=" + fixture
                    + "&passportOrigin=" + fixture + "&liveOrigin=" + fixture;
            String playlist = "视频,#genre#\nTVBox," + RELEASE + "tvbox.jar?url=" + station + "\n"
                    + "BL," + RELEASE + "bl.jar" + blConfig + "\n文件浏览," + RELEASE + "file-browser.jar\n";
            ChannelCatalog.Group[] groups = (ChannelCatalog.Group[]) invoke(null, PlaylistManager.class,
                    "parse", new Class<?>[]{byte[].class}, playlist.getBytes("UTF-8"));
            check(groups.length == 1 && groups[0].channels.length == 3, "Three channels imported from TXT");
            onMain(() -> {
                ChannelCatalog.GROUPS = groups;
                field(activity, "currentGroupIndex").setInt(activity, 0);
                field(activity, "flyMouseEnabled").setBoolean(activity, true);
                invoke(activity, MainActivity.class, "applyFlyMouseVisibility", new Class<?>[0]);
            });
            Object tvbox = openChannel(0, "TvBoxPlugin");
            await("TVBox automatically starts a station", () -> get(tvbox, "currentSite") != null, 28000);
            note("PASS TVBox main page and station loaded on Android " + Build.VERSION.RELEASE);
            if (forceMirror) {
                check(AppLog.snapshot().contains("trying verified mirror for tvbox"), "TVBox uses the verified download mirror");
                note("PASS TVBox loads from the verified mirror when direct download times out");
            }
            if (!fixture.isEmpty()) {
                checkTvBoxInput(tvbox);
                checkBlInput(openChannel(1, "BlPlugin"));
                checkFileInput(openChannel(2, "FileBrowserPlugin"));
            }
            result = Activity.RESULT_OK;
        } catch (Throwable error) {
            note("FAIL " + Log.getStackTraceString(error));
        } finally {
            if (activity != null) runOnMainSync(() -> activity.finish());
        }
        Bundle status = new Bundle();
        status.putString("stream", report.toString());
        finish(result, status);
    }

    private Object openChannel(int index, String expected) throws Exception {
        onMain(() -> invoke(activity, MainActivity.class, "startChannel", new Class<?>[]{int.class}, index));
        await(expected + " rendered", () -> {
            Object plugin = get(runtime, "plugin");
            View view = (View) get(runtime, "view");
            return plugin != null && expected.equals(plugin.getClass().getSimpleName())
                    && view != null && view.isShown() && view.getWidth() > 0 && view.getHeight() > 0;
        }, 32000);
        return get(runtime, "plugin");
    }

    private void checkTvBoxInput(Object plugin) throws Exception {
        await("TVBox home ready", () -> get(plugin, "pending") == null && get(plugin, "homePage") != null, 25000);
        physicalClick((View) get(plugin, "homeSite"), MotionEvent.BUTTON_PRIMARY);
        await("mouse opens TVBox station picker", () -> get(plugin, "stationPicker") != null, 6000);
        View picker = (View) get(plugin, "stationPicker");
        checkBothWheels(find(picker, GridView.class), "TVBox station picker");
        send("rightclick");
        await("fly mouse Back closes station picker", () -> get(plugin, "stationPicker") == null, 6000);
        flyClick((View) get(plugin, "homeSite"));
        await("fly mouse opens TVBox station picker", () -> get(plugin, "stationPicker") != null, 6000);
        physicalClick(find((View) get(plugin, "stationPicker"), GridView.class), MotionEvent.BUTTON_SECONDARY);
        await("mouse Back closes station picker", () -> get(plugin, "stationPicker") == null, 6000);
        note("PASS TVBox mouse and HTTP fly mouse click, scroll, Back");
    }

    private void checkBlInput(Object plugin) throws Exception {
        await("BL renders cards", () -> {
            GridView grid = (GridView) get(plugin, "grid");
            return grid != null && grid.getCount() >= 20 && grid.getChildCount() > 0;
        }, 20000);
        checkBothWheels((GridView) get(plugin, "grid"), "BL recommendations");
        Map<?, ?> tabs = (Map<?, ?>) get(plugin, "tabs");
        physicalClick((View) tabs.get("search"), MotionEvent.BUTTON_PRIMARY);
        await("mouse opens BL search", () -> get(plugin, "searchView") != null, 6000);
        EditText editor = find((View) get(plugin, "searchView"), EditText.class);
        flyClick(editor);
        await("fly mouse focuses BL search", editor::isFocused, 6000);
        send(new JSONObject().put("action", "text").put("text", "测试搜索"));
        await("fly mouse enters BL search text", () -> "测试搜索".contentEquals(editor.getText()), 6000);
        onMain(() -> ((android.view.inputmethod.InputMethodManager) activity.getSystemService(Activity.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(editor.getWindowToken(), 0));
        await("BL window after editing", activity::hasWindowFocus, 6000);
        flyClick((View) tabs.get("settings"));
        await("fly mouse opens BL settings", () -> "settings".equals(get(get(plugin, "route"), "kind")), 6000);
        physicalClick((View) get(runtime, "view"), MotionEvent.BUTTON_SECONDARY);
        await("mouse Back restores BL search", () -> "search".equals(get(get(plugin, "route"), "kind")), 6000);
        note("PASS BL mouse and HTTP fly mouse scroll, search click, text, Back");
    }

    private void checkFileInput(Object plugin) throws Exception {
        File folder = new File(activity.getExternalFilesDir(null), "mouse-folders");
        check(folder.isDirectory() || folder.mkdirs(), "Create isolated file browser directory");
        for (int i = 0; i < 48; i++) {
            File child = new File(folder, String.format(java.util.Locale.US, "folder-%02d", i));
            check(child.isDirectory() || child.mkdir(), "Create an isolated folder card");
        }
        Class<?> entry = plugin.getClass().getClassLoader().loadClass("xiao.bu.channel.files.BrowserEntry");
        java.lang.reflect.Constructor<?> constructor = entry.getDeclaredConstructor(String.class, String.class, boolean.class, int.class);
        constructor.setAccessible(true);
        Object start = constructor.newInstance(folder.getName(), folder.getAbsolutePath(), true, 0);
        onMain(() -> invoke(plugin, plugin.getClass(), "navigate", new Class<?>[]{entry, boolean.class}, start, true));
        GridView list = (GridView) get(plugin, "list");
        await("file browser renders folder cards", () -> list.getCount() == 48 && list.getChildCount() > 0, 12000);
        checkBothWheels(list, "file browser grid");
        flyClick(list.getChildAt(1));
        await("fly mouse enters a folder", () -> get(get(plugin, "current"), "location").toString()
                .startsWith(folder.getAbsolutePath() + File.separator + "folder-"), 6000);
        physicalClick((View) get(runtime, "view"), MotionEvent.BUTTON_SECONDARY);
        await("mouse Back returns to parent folder", () -> folder.getAbsolutePath().equals(get(get(plugin, "current"), "location")), 6000);
        note("PASS file browser mouse and HTTP fly mouse scroll, folder click, Back");
    }

    private void checkBothWheels(GridView grid, String label) throws Exception {
        check(grid != null, "Find " + label);
        await(label + " can scroll", () -> grid.isShown() && grid.canScrollVertically(1), 6000);
        int first = grid.getFirstVisiblePosition();
        moveFlyMouse(grid);
        send(new JSONObject().put("action", "scroll").put("scrollY", 600));
        await("fly mouse scrolls " + label, () -> grid.getFirstVisiblePosition() > first, 5000);
        int after = grid.getFirstVisiblePosition();
        onMain(() -> {
            long now = SystemClock.uptimeMillis();
            MotionEvent wheel = mouseEvent(grid, MotionEvent.ACTION_SCROLL, now, 0, 12f);
            try { activity.dispatchGenericMotionEvent(wheel); } finally { wheel.recycle(); }
        });
        await("mouse wheel scrolls " + label, () -> grid.getFirstVisiblePosition() < after, 5000);
    }

    private void flyClick(View view) throws Exception {
        moveFlyMouse(view);
        send("click");
    }

    private void moveFlyMouse(View view) throws Exception {
        await("visible fly mouse target", () -> view != null && view.isShown() && view.getWidth() > 0, 4000);
        float[] delta = new float[2];
        onMain(() -> {
            int[] target = new int[2], origin = new int[2];
            view.getLocationOnScreen(target);
            ((View) get(activity, "root")).getLocationOnScreen(origin);
            FlyMouseCursorView cursor = (FlyMouseCursorView) get(activity, "flyMouseCursor");
            delta[0] = target[0] - origin[0] + view.getWidth() / 2f - cursor.cursorX();
            delta[1] = target[1] - origin[1] + view.getHeight() / 2f - cursor.cursorY();
        });
        int steps = Math.max(1, (int) Math.ceil(Math.max(Math.abs(delta[0]), Math.abs(delta[1])) / 180f));
        for (int i = 0; i < steps; i++) {
            send(new JSONObject().put("action", "move").put("dx", delta[0] / steps).put("dy", delta[1] / steps));
        }
    }

    private void physicalClick(View view, int button) throws Exception {
        await("visible mouse target", () -> view != null && view.isShown() && view.getWidth() > 0, 4000);
        long time = SystemClock.uptimeMillis();
        mouseButton(view, MotionEvent.ACTION_DOWN, time, button);
        SystemClock.sleep(70);
        mouseButton(view, MotionEvent.ACTION_UP, time, 0);
    }

    private void mouseButton(View view, int action, long time, int buttons) throws Exception {
        onMain(() -> {
            MotionEvent event = mouseEvent(view, action, time, buttons, 0f);
            try { activity.dispatchTouchEvent(event); } finally { event.recycle(); }
        });
    }

    private static MotionEvent mouseEvent(View view, int action, long time, int buttons, float scroll) {
        int[] point = new int[2]; view.getLocationOnScreen(point);
        MotionEvent.PointerProperties mouse = new MotionEvent.PointerProperties();
        mouse.id = 0;
        mouse.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        coords.x = point[0] + view.getWidth() / 2f;
        coords.y = point[1] + view.getHeight() / 2f;
        coords.pressure = buttons == 0 ? 0f : 1f;
        coords.setAxisValue(MotionEvent.AXIS_VSCROLL, scroll);
        return MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, 1,
                new MotionEvent.PointerProperties[]{mouse}, new MotionEvent.PointerCoords[]{coords},
                0, buttons, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
    }

    private void send(String action) throws Exception {
        send(new JSONObject().put("action", action));
    }

    private void send(JSONObject body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL("http://127.0.0.1:9966/api/pointer").openConnection();
        byte[] data = body.toString().getBytes("UTF-8");
        connection.setConnectTimeout(3000);
        connection.setReadTimeout(3000);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(data.length);
        try {
            try (OutputStream out = connection.getOutputStream()) { out.write(data); }
            check(connection.getResponseCode() == 200, "Fly mouse endpoint accepts " + body.optString("action"));
            try (java.io.InputStream in = connection.getInputStream()) {
                JSONObject result = new JSONObject(new String(RadioUiCatalog.read(in, 4096), "UTF-8"));
                check(result.optBoolean("ok"), "Fly mouse endpoint handled " + body.optString("action"));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static <T extends View> T find(View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup) {
            ViewGroup children = (ViewGroup) view;
            for (int i = 0; i < children.getChildCount(); i++) {
                T match = find(children.getChildAt(i), type);
                if (match != null) return match;
            }
        }
        return null;
    }

    private void await(String label, Check condition, long timeout) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        boolean[] ready = {false};
        while (SystemClock.elapsedRealtime() < deadline) {
            onMain(() -> ready[0] = condition.ready());
            if (ready[0]) return;
            SystemClock.sleep(120);
        }
        String log = AppLog.snapshot();
        StringBuilder lines = new StringBuilder();
        String[] history = log.split("\n");
        for (int i = Math.max(0, history.length - 160); i < history.length; i++) {
            String line = history[i];
            if (line.contains("JarChannel") || line.contains("tvbox.jar") || line.contains("Plugin")
                    || line.contains("LegacyTls") || line.contains("channel=")) lines.append(line).append('\n');
        }
        throw new AssertionError("Timeout: " + label + "\n" + lines);
    }

    private void onMain(Work work) throws Exception {
        Throwable[] failure = {null};
        runOnMainSync(() -> { try { work.run(); } catch (Throwable error) { failure[0] = error; } });
        if (failure[0] != null) throw new AssertionError("Main thread check failed", failure[0]);
    }

    private void note(String line) {
        report.append(line).append('\n');
        Bundle update = new Bundle();
        update.putString("stream", line + "\n");
        sendStatus(0, update);
    }

    private static Field field(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Object get(Object object, String name) throws Exception {
        return field(object, name).get(object);
    }

    private static Object invoke(Object object, Class<?> type, String name, Class<?>[] signature, Object... args) throws Exception {
        Method method = type.getDeclaredMethod(name, signature);
        method.setAccessible(true);
        return method.invoke(object, args);
    }

    private static void check(boolean valid, String text) {
        if (!valid) throw new AssertionError(text);
    }

    private interface Work { void run() throws Exception; }
    private interface Check { boolean ready() throws Exception; }
}
