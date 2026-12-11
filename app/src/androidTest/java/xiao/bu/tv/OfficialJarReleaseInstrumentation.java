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
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.concurrent.atomic.AtomicInteger;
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
    private boolean testV110Fallback;
    private int fallbackProxyPort;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        importFile = arguments.getString("txtBase64");
        testV110Fallback = Boolean.parseBoolean(arguments.getString("v110Fallback"));
        fallbackProxyPort = Integer.parseInt(arguments.getString("fallbackProxyPort", "0"));
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            if (testV110Fallback) {
                checkV110Fallback(getTargetContext());
                result.putString("stream", "PASS verified v1.1.0 download fallback and cache reuse");
                finish(Activity.RESULT_OK, result);
                return;
            }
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

    private void checkV110Fallback(Context context) throws Exception {
        final String prefix = "https://github.com/buhanzhe/ntv-plugin/releases/download/v1.1.0/";
        final String[] names = {"bl.jar", "tvbox.jar", "file-browser.jar"};
        final String[] hashes = {
                "e442444512c1dfd8a3ffe82cd597f4879dbc2f2474ecf3c6e7e570202c00024e",
                "751d7355f9f9afae3e221db981fc561b520535c086251ddd7a3aef08d1fc62a6",
                "6127800ee9abdcf5321a9638234f205802dbf6a903a2853814ad014a55682c14"
        };
        File directory = File.createTempFile("official-v110-", ".test", context.getCacheDir());
        check(directory.delete() && directory.mkdir(), "Create a cold cache for the fallback test");
        Field client = OfficialJarRelease.class.getDeclaredField("client");
        client.setAccessible(true);
        Object original = client.get(null);
        Field shared = NetworkClient.class.getDeclaredField("client");
        shared.setAccessible(true);
        OkHttpClient fallback = NetworkClient.sharedClient();
        AtomicInteger directAttempts = new AtomicInteger();
        try {
            if (fallbackProxyPort > 0) {
                Proxy proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", fallbackProxyPort));
                shared.set(null, fallback.newBuilder().proxy(proxy).build());
            }
            client.set(null, new OkHttpClient.Builder().addInterceptor(chain -> {
                check(chain.request().url().toString().startsWith(prefix), "Expected an official release request");
                directAttempts.incrementAndGet();
                throw new java.net.SocketTimeoutException("Injected release CDN timeout");
            }).build());
            SharedPreferences prefs = context.getSharedPreferences("channel-jar-release-cache", Context.MODE_PRIVATE);
            for (int i = 0; i < names.length; i++) {
                String url = prefix + names[i], key = url + ":checked";
                String originalMetadata = prefs.getString(url, null);
                long originalChecked = prefs.getLong(key, 0);
                try {
                    File downloaded = OfficialJarRelease.download(context, url, directory);
                    java.security.MessageDigest sha256 = java.security.MessageDigest.getInstance("SHA-256");
                    try (InputStream input = new FileInputStream(downloaded)) {
                        byte[] buffer = new byte[16384];
                        for (int read; (read = input.read(buffer)) != -1;) sha256.update(buffer, 0, read);
                    }
                    check(hashes[i].equals(okio.ByteString.of(sha256.digest()).hex()), "Verified release bytes for " + names[i]);
                    check(downloaded.equals(OfficialJarRelease.download(context, url, directory))
                            && directAttempts.get() == i + 1, "Re-entry uses the verified cached " + names[i]);
                    Bundle step = new Bundle();
                    step.putString("stream", "PASS forced timeout then verified download: " + names[i] + "\n");
                    sendStatus(0, step);
                } finally {
                    SharedPreferences.Editor restore = prefs.edit().putString(url, originalMetadata);
                    if (originalChecked == 0) restore.remove(key); else restore.putLong(key, originalChecked);
                    restore.apply();
                }
            }
        } finally {
            client.set(null, original);
            shared.set(null, fallback);
            File[] files = directory.listFiles();
            if (files != null) for (File file : files) file.delete();
            directory.delete();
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
