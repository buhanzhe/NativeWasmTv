package xiao.bu.tv;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Build;
import android.widget.FrameLayout;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import okhttp3.OkHttpClient;
import xiao.bu.tv.jar.ChannelPlugin;

/** Imports the release TXT and checks the real plugin downloader and DEX metadata. */
public final class OfficialJarReleaseInstrumentation extends Instrumentation {
    private static final String TAG = "v1.0.7";
    private static final String PREFIX = "https://github.com/buhanzhe/ntv-plugin/releases/download/" + TAG + "/";
    private static final String PIN = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String TVBOX_URL = "http://www.饭太硬.cc/tv";
    private String importFile;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        importFile = arguments.getString("txtBase64");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            String txt = "视频,#genre#\r\nBL 哔哩哔哩," + PREFIX + "bl.jar\r\nTVBox,"
                    + PREFIX + "tvbox.jar?url=" + TVBOX_URL + "\r\n文件浏览," + PREFIX + "file-browser.jar\r\n";
            byte[] playlist = importFile == null ? txt.getBytes("UTF-8")
                    : android.util.Base64.decode(importFile, android.util.Base64.DEFAULT);
            Method parse = PlaylistManager.class.getDeclaredMethod("parse", byte[].class);
            parse.setAccessible(true);
            ChannelCatalog.Group[] groups = (ChannelCatalog.Group[]) parse.invoke(null, (Object) playlist);
            check(groups.length == 1 && groups[0].channels.length == 3, "TXT imported all three channels");

            JarChannelSource pinned = new JarChannelSource("https://example.test/plugin.jar?sha256=" + PIN);
            check(PIN.equals(pinned.sha) && !pinned.officialRelease, "Explicit SHA-256 is still accepted");
            rejects("https://example.test/plugin.jar");
            rejects(PREFIX + "bl.jar?sha256=bad");
            rejects(PREFIX + "bl.jar?sha256=" + PIN + "&sha256=" + PIN);
            rejects(PREFIX + "python-arm32.jar");

            Context context = getTargetContext();
            SharedPreferences cache = context.getSharedPreferences("channel-jar-release-cache", Context.MODE_PRIVATE);
            JarChannelRuntime[] runtime = new JarChannelRuntime[1];
            runOnMainSync(() -> runtime[0] = new JarChannelRuntime(context, new FrameLayout(context)));
            Method download = JarChannelRuntime.class.getDeclaredMethod("download", JarChannelSource.class);
            download.setAccessible(true);
            String[] ids = {"bl", "tvbox", "file-browser"};
            for (int i = 0; i < ids.length; i++) {
                JarChannelSource source = new JarChannelSource(groups[0].channels[i].urls[0]);
                check(source.officialRelease && source.sha == null, "Official release accepted for " + ids[i]);
                File jar = (File) download.invoke(runtime[0], source);
                InstalledPlugins.metadata(jar, ids[i]);
                RemoteFileMetadata verified = RemoteFileMetadata.fromJson(cache.getString(source.url, ""));
                check(verified != null && !verified.serverMd5.isEmpty() && verified.serverMd5.equals(verified.localMd5)
                        && verified.matchesLocal(jar), "Server MD5 matches cached JAR for " + ids[i]);
                check(jar.equals(download.invoke(runtime[0], source)), "Verified JAR is reused for " + ids[i]);
                if (i == 1) {
                    String url = source.config.getString("url");
                    check(TVBOX_URL.equals(url), "TVBox URL kept its raw Chinese domain");
                    checkTvBoxConfig(context, jar, url);
                }
                if (i == 2) {
                    cache.edit().remove(source.url + ":checked").apply();
                    check(jar.equals(download.invoke(runtime[0], source)) && verified.matchesLocal(jar),
                            "HTTP validators reuse the verified file after refresh");
                }
                Bundle check = new Bundle();
                check.putString("stream", "PASS " + ids[i] + " " + jar.getName() + "\n");
                sendStatus(0, check);
            }
            result.putString("stream", "PASS three release plugins from TXT on Android " + Build.VERSION.RELEASE);
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("stream", android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static void checkTvBoxConfig(Context context, File jar, String url) throws Exception {
        ClassLoader loader = InstalledPlugins.loader(context, jar);
        Class<?> httpType = loader.loadClass("xiao.bu.channel.tvbox.BoxHttp");
        Constructor<?> httpConstructor = httpType.getDeclaredConstructor(OkHttpClient.class);
        httpConstructor.setAccessible(true);
        Object http = httpConstructor.newInstance(NetworkClient.sharedClient());
        Class<?> sourceType = loader.loadClass("xiao.bu.channel.tvbox.BoxSource");
        Constructor<?> sourceConstructor = sourceType.getDeclaredConstructor(
                Context.class, ChannelPlugin.VodHost.class, ClassLoader.class, httpType);
        sourceConstructor.setAccessible(true);
        Object source = sourceConstructor.newInstance(context, null, loader, http);
        try {
            call(source, "load", new Class<?>[]{String.class}, url);
            List<?> sites = (List<?>) call(source, "sites", new Class<?>[0]);
            List<?> repositories = (List<?>) call(source, "repositories", new Class<?>[0]);
            check(!sites.isEmpty() || !repositories.isEmpty(), "TVBox read stations from the raw Chinese domain");
        } finally {
            call(source, "close", new Class<?>[0]);
        }
    }

    private static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
    }

    private static void rejects(String url) throws Exception {
        try {
            new JarChannelSource(url);
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("An invalid plugin URL was accepted: " + url);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
