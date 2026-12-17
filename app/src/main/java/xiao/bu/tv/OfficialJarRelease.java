package xiao.bu.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

import okhttp3.Headers;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONException;
import org.json.JSONObject;

/** Downloads official channel plugins with the HTTP validators used for channel sources. */
final class OfficialJarRelease {
    private static final String DOWNLOAD_PREFIX = "https://github.com/buhanzhe/ntv-plugin/releases/download/";
    private static final String SOURCE_PREFIX = "https://raw.githubusercontent.com/buhanzhe/ntv-plugin/";
    private static final String CONTENTS_PREFIX = "https://api.github.com/repos/buhanzhe/ntv-plugin/contents/";
    private static final String CATALOG_PATH = "/repos/buhanzhe/ntv-plugin/contents/plugins.json";
    private static final String TAG_PATH = "/repos/buhanzhe/ntv-plugin/releases/tags/";
    private static final String LATEST_PATH = "/repos/buhanzhe/ntv-plugin/releases/latest";
    private static final String PYTHON_ARCHIVE_PATH = "/plugins/python/dist/python-arm(32|64)\\.jar";
    private static final Pattern PYTHON_API = Pattern.compile("/repos/buhanzhe/ntv-plugin/contents" + PYTHON_ARCHIVE_PATH);
    private static final Pattern PYTHON_RAW = Pattern.compile("/buhanzhe/ntv-plugin/v[0-9]+\\.[0-9]+\\.[0-9]+" + PYTHON_ARCHIVE_PATH);
    private static final Pattern ASSET = Pattern.compile(Pattern.quote(DOWNLOAD_PREFIX)
            + "[A-Za-z0-9][A-Za-z0-9._-]{0,79}/(bl|tvbox|file-browser)\\.jar");
    private static final Pattern LATEST_RAW = Pattern.compile(Pattern.quote(SOURCE_PREFIX + "latest/plugins/")
            + "(bl|tvbox|file-browser)/dist/\\1\\.jar");
    private static final long REFRESH_MS = TimeUnit.MINUTES.toMillis(1);
    private static final String CACHE_PREFERENCES = "channel-jar-release-cache";
    // Never make a foreground download wait for another version's background network check.
    private static final Set<String> IN_FLIGHT = new HashSet<>();
    private static final Object CACHE_WRITE = new Object();
    private static final ThreadPoolExecutor REFRESHER = new ThreadPoolExecutor(0, 1,
            10, TimeUnit.SECONDS, new ArrayBlockingQueue<>(3), work -> {
                Thread thread = new Thread(work, "channel-jar-refresh");
                thread.setPriority(Thread.MIN_PRIORITY);
                return thread;
            });
    private static OkHttpClient client;

    private OfficialJarRelease() { }

    static boolean matches(String url) {
        return pluginId(url) != null;
    }

    private static String pluginId(String url) {
        Matcher asset = url.startsWith(SOURCE_PREFIX) ? LATEST_RAW.matcher(url) : ASSET.matcher(url);
        return asset.matches() ? asset.group(1) : null;
    }

    // Old TXT/M3U subscriptions pin the exact bytes, but the corresponding Release
    // may have been deleted. The same tag can still carry the JAR in the repository.
    static String[] pinnedRoutes(String url) {
        String[] releases = GithubProxy.jarRoutes(url);
        Matcher asset = ASSET.matcher(url);
        if (!asset.matches()) return releases;
        String id = asset.group(1);
        String tag = url.substring(DOWNLOAD_PREFIX.length(), url.lastIndexOf('/'));
        String path = "plugins/" + id + "/dist/" + id + ".jar";
        String[] snapshots = GithubProxy.jarRoutes(SOURCE_PREFIX + tag + "/" + path);
        Set<String> routes = new LinkedHashSet<>();
        for (int i = 0; i < Math.max(releases.length, snapshots.length); i++) {
            if (i < releases.length) routes.add(releases[i]);
            if (i < snapshots.length) routes.add(snapshots[i]);
        }
        routes.add(CONTENTS_PREFIX + path + "?ref=" + tag);
        return routes.toArray(new String[routes.size()]);
    }

    static JSONObject readCatalog(Context context) throws GeneralSecurityException, IOException {
        String latest = "https://github.com/buhanzhe/ntv-plugin/releases/latest/download/plugins.json";
        String repository = CONTENTS_PREFIX + "plugins.json?ref=main";
        return readOfficial(context, new String[]{latest, repository}, 6000, 12000, input -> {
            try {
                return new JSONObject(new String(RadioUiCatalog.read(input, 65536), "UTF-8"));
            } catch (JSONException error) {
                throw new IOException("官方插件清单格式无效", error);
            }
        });
    }

    static void downloadPython(Context context, String url, String contents, String source,
            File target, int bytes, String sha) throws GeneralSecurityException, IOException {
        OkHttpClient official = client(context);
        List<PythonArchiveTransfer.Route> routes = new ArrayList<>();
        routes.add(new PythonArchiveTransfer.Route(official, contents));
        if (GithubProxy.isEnabled()) {
            OkHttpClient mirror = NetworkClient.sharedClient().newBuilder()
                    .protocols(Collections.singletonList(Protocol.HTTP_1_1)).build();
            for (String candidate : GithubProxy.candidates(url, true)) {
                if (!url.equals(candidate)) routes.add(new PythonArchiveTransfer.Route(mirror, candidate));
            }
        }
        routes.add(new PythonArchiveTransfer.Route(official, source));
        routes.add(new PythonArchiveTransfer.Route(official, url));
        PythonArchiveTransfer.download(routes, target, bytes, sha);
    }

    private interface ReleaseReader<T> { T read(InputStream input) throws IOException; }

    private static <T> T readOfficial(Context context, String[] urls, int attemptMs, int totalMs,
            ReleaseReader<T> reader) throws GeneralSecurityException, IOException {
        OkHttpClient transport = client(context);
        long deadline = SystemClock.elapsedRealtime() + totalMs;
        IOException failure = null;
        for (String url : urls) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0 || Thread.currentThread().isInterrupted()) break;
            Request request = new Request.Builder().url(url)
                    .header("Accept", "application/vnd.github.raw+json").build();
            OkHttpClient bounded = transport.newBuilder().callTimeout(Math.min(attemptMs, remaining), TimeUnit.MILLISECONDS).build();
            try (Response response = bounded.newCall(request).execute()) {
                ResponseBody body = response.body();
                if (!response.isSuccessful() || body == null)
                    throw new IOException("插件资源下载失败，HTTP " + response.code());
                return reader.read(body.byteStream());
            } catch (IOException error) {
                failure = error;
            }
        }
        throw new IOException("无法读取官方插件资源，请检查设备网络后重试", failure);
    }

    static File download(Context context, String url, File directory) throws Exception {
        return download(context, url, directory, true);
    }

    // Native pages register their own refresh after attaching, so even a fast update
    // can notify the correct page without interrupting playback or resetting navigation.
    static File download(Context context, String url, File directory, boolean refreshOnHit) throws Exception {
        String id = pluginId(url);
        if (id == null) throw new IOException("官方插件地址无效");
        SharedPreferences prefs = context.getSharedPreferences(CACHE_PREFERENCES, Context.MODE_PRIVATE);
        String checkedKey = url + ":checked";
        RemoteFileMetadata previous = RemoteFileMetadata.fromJson(prefs.getString(url, ""));
        File cached = verifiedCacheFile(directory, id, url, previous, false);
        if (cached != null) {
            if (refreshOnHit) checkForUpdate(context, url, cached, null);
            return cached;
        }

        synchronized (IN_FLIGHT) {
            while (!IN_FLIGHT.add(url)) IN_FLIGHT.wait();
        }
        try {
            previous = RemoteFileMetadata.fromJson(prefs.getString(url, ""));
            cached = verifiedCacheFile(directory, id, url, previous, true);
            if (cached != null) return cached;
            return downloadUncached(context, url, directory, id, prefs, checkedKey);
        } finally {
            finishTransfer(url);
        }
    }

    // A cached plugin that cannot enter its page never reaches checkForUpdate().
    // Revalidate that exact artifact once, without deleting the installed copy.
    static File recoverLoadFailure(Context context, String url, File failed) throws Exception {
        String id = pluginId(url);
        if (id == null) return failed;
        SharedPreferences prefs = context.getSharedPreferences(CACHE_PREFERENCES, Context.MODE_PRIVATE);
        File directory = failed.getParentFile();
        synchronized (IN_FLIGHT) {
            while (!IN_FLIGHT.add(url)) IN_FLIGHT.wait();
        }
        try {
            RemoteFileMetadata previous = RemoteFileMetadata.fromJson(prefs.getString(url, ""));
            File cached = verifiedCacheFile(directory, id, url, previous, true);
            if (cached == null) return failed;
            if (!cached.equals(failed)) return cached;
            String repairKey = url + ":failed-load";
            if (checkedRecently(prefs, repairKey)) return failed;
            prefs.edit().putLong(repairKey, System.currentTimeMillis()).apply();
            return refresh(context, url, directory, id, prefs, cached, previous, url + ":checked");
        } finally {
            finishTransfer(url);
        }
    }

    private static void finishTransfer(String url) {
        synchronized (IN_FLIGHT) {
            IN_FLIGHT.remove(url);
            IN_FLIGHT.notifyAll();
        }
    }

    private static File verifiedCacheFile(File directory, String id, String url,
            RemoteFileMetadata metadata, boolean recover) {
        if (metadata == null || !metadata.appliesTo(url) || metadata.localMd5.isEmpty()) return null;
        File jar = cachedJar(directory, id, metadata);
        if (recover) {
            synchronized (CACHE_WRITE) { RemoteFileMetadata.recover(jar); }
        }
        return metadata.matchesLocal(jar) ? jar : null;
    }

    private static boolean checkedRecently(SharedPreferences prefs, String checkedKey) {
        long now = System.currentTimeMillis();
        long checked = prefs.getLong(checkedKey, 0);
        return checked <= now && now - checked < REFRESH_MS;
    }

    static void checkForUpdate(Context owner, String url, File running, Runnable updated) {
        String id = pluginId(url);
        if (id == null) return;
        File directory = running.getParentFile();
        Context context = owner.getApplicationContext();
        SharedPreferences prefs = context.getSharedPreferences(CACHE_PREFERENCES, Context.MODE_PRIVATE);
        String checkedKey = url + ":checked";
        RemoteFileMetadata current = RemoteFileMetadata.fromJson(prefs.getString(url, ""));
        if (current == null || !current.appliesTo(url)) return;
        if (!running.equals(cachedJar(directory, id, current))) {
            if (updated != null) updated.run();
            return;
        }
        // A new APK may already know that this exact local build was replaced.
        // Do not let the previous APK's recent check delay the first repair.
        boolean repair = isSupersededRelease(url, current.localMd5);
        String repairKey = checkedKey + ":repair:" + current.localMd5;
        if (checkedRecently(prefs, repair ? repairKey : checkedKey)) return;
        synchronized (IN_FLIGHT) {
            if (!IN_FLIGHT.add(url)) return;
        }
        try {
            REFRESHER.execute(() -> {
                try {
                    if (checkedRecently(prefs, repair ? repairKey : checkedKey)) return;
                    RemoteFileMetadata previous = RemoteFileMetadata.fromJson(prefs.getString(url, ""));
                    File cached = verifiedCacheFile(directory, id, url, previous, false);
                    if (cached == null) return;
                    if (!cached.equals(running)) {
                        if (updated != null) updated.run();
                        return;
                    }
                    File next = refresh(context, url, directory, id, prefs, cached, previous, checkedKey);
                    if (!next.equals(cached)) {
                        AppLog.i("JarChannel", "Release update ready plugin=" + id + " " + next.getName());
                        if (updated != null) updated.run();
                    }
                } catch (Exception | LinkageError error) {
                    AppLog.w("JarChannel", "Unable to refresh release plugin " + id, error);
                    prefs.edit().putLong(checkedKey, System.currentTimeMillis()).apply();
                } finally {
                    if (repair) prefs.edit().putLong(repairKey, System.currentTimeMillis()).apply();
                    finishTransfer(url);
                }
            });
        } catch (RejectedExecutionException busy) {
            finishTransfer(url);
        }
    }

    // Both assets were replaced under the same tag. Bypass stale HTTP validators only
    // for these old local copies. The new mirror bytes must still match the bundled SHA-256.
    private static boolean isSupersededRelease(String url, String md5) {
        String prefix = DOWNLOAD_PREFIX + "v1.1.0/";
        return (url.equals(prefix + "file-browser.jar")
                    && ("9bca173f5a45ee60ca3df367514568a8".equals(md5)
                        || "61136807d3475c498dcf490beb339d33".equals(md5)))
                || (url.equals(prefix + "bl.jar") && "135a81e7cba0aff82a3540c7d14f06f9".equals(md5));
    }

    private static File downloadUncached(Context context, String url, File directory, String id,
            SharedPreferences prefs, String checkedKey) throws Exception {
        try {
            return refresh(context, url, directory, id, prefs, null, null, checkedKey);
        } catch (Exception error) {
            if (Thread.currentThread().isInterrupted()) throw error;
            ReleaseArtifact expected = releaseArtifact(url);
            if (expected == null) {
                if (error instanceof InterruptedIOException || error instanceof SSLException
                        || error instanceof SocketException || error instanceof UnknownHostException)
                    throw new IOException("官方插件下载失败，请检查电视网络后重试", error);
                throw error;
            }
            AppLog.w("JarChannel", "Direct release download unavailable, trying verified fallback for " + id, error);
            File temporary = File.createTempFile("release-", ".tmp", directory);
            try {
                String path = "plugins/" + id + "/dist/" + id + ".jar";
                String contents = CONTENTS_PREFIX + path + "?ref=" + expected.sourceRef;
                String source = SOURCE_PREFIX + expected.sourceRef + "/" + path;
                RadioUiCatalog.downloadVerifiedRelease(new String[]{contents, source}, temporary,
                        expected.bytes, expected.sha256);
                RemoteFileMetadata remote = new RemoteFileMetadata(url, expected.bytes, "", "", "", 0L);
                return cacheJar(temporary, remote, directory, id, prefs, checkedKey);
            } catch (Exception backupError) {
                throw new IOException("官方插件下载失败，请检查电视网络后重试", backupError);
            } finally {
                temporary.delete();
            }
        }
    }

    private static final class ReleaseArtifact {
        final int bytes;
        final String sha256;
        final String sourceRef;

        ReleaseArtifact(int bytes, String sha256, String sourceRef) {
            this.bytes = bytes;
            this.sha256 = sha256;
            this.sourceRef = sourceRef;
        }
    }

    private static ReleaseArtifact releaseArtifact(String url) {
        // Published channel artifacts and the repository commits containing the same bytes.
        String v110 = DOWNLOAD_PREFIX + "v1.1.0/";
        String v110Ref = "e542c7ed787fa31212adcba9593e99bfd3f8ea87";
        if (url.equals(v110 + "tvbox.jar"))
            return new ReleaseArtifact(3786444, "751d7355f9f9afae3e221db981fc561b520535c086251ddd7a3aef08d1fc62a6", v110Ref);
        if (url.equals(v110 + "bl.jar"))
            return new ReleaseArtifact(733329, "dd3453b5a80aa7545cf8a99815e5d371c7b621036eaa738cd1d4cdfb5b603485",
                    "022602e77a6d3750ea6e12b53e3eeef9a174c4c2");
        if (url.equals(v110 + "file-browser.jar"))
            return new ReleaseArtifact(411168, "a36db9e02eea52ab86d1e9d8e860862a39bffc78e06c178cd19e89590b2207ea",
                    "02da30cd1e8c28b3b038d2aeb7665ff26b482ad9");
        String newest = DOWNLOAD_PREFIX + "v1.0.9/";
        String newestRef = "5ca8c027498c528ec544bc3b106980d11098e3fd";
        if (url.equals(newest + "tvbox.jar"))
            return new ReleaseArtifact(3785134, "cfc9e8b6f55714f6d45bd5a9ecc309c15f412f20b452fa7f75460c1dee7ebb70", newestRef);
        if (url.equals(newest + "bl.jar"))
            return new ReleaseArtifact(724099, "e442444512c1dfd8a3ffe82cd597f4879dbc2f2474ecf3c6e7e570202c00024e", newestRef);
        if (url.equals(newest + "file-browser.jar"))
            return new ReleaseArtifact(402340, "6127800ee9abdcf5321a9638234f205802dbf6a903a2853814ad014a55682c14", newestRef);
        String current = DOWNLOAD_PREFIX + "v1.0.8/";
        String currentRef = "95a8a14328adc10a0f62a95b887a001ca1e1b672";
        if (url.equals(current + "tvbox.jar"))
            return new ReleaseArtifact(3784997, "554f820f80ddc568c2b07231ad93b008074e9d800b930c570f365c3f6047bc49", currentRef);
        if (url.equals(current + "bl.jar"))
            return new ReleaseArtifact(723644, "73b71add12e4ec2fea5aafe68e39f031fd8d71b9d4e6fcb03ef5bc71fe5be223", currentRef);
        if (url.equals(current + "file-browser.jar"))
            return new ReleaseArtifact(402340, "6127800ee9abdcf5321a9638234f205802dbf6a903a2853814ad014a55682c14", currentRef);
        String base = DOWNLOAD_PREFIX + "v1.0.7/";
        String baseRef = "2e934d980273729117d85de0aa3aa7af364ce747";
        if (url.equals(base + "tvbox.jar"))
            return new ReleaseArtifact(3784728, "f3d366ea6cacc74656d31101639a06fc47c63fa54e110adf4aa0fde3b9a068f6", baseRef);
        if (url.equals(base + "bl.jar"))
            return new ReleaseArtifact(723546, "44508531a0ccaa078a1d6d3a4d0ef4351e61c6e8f34bf01954b5dcaebf04a661", baseRef);
        if (url.equals(base + "file-browser.jar"))
            return new ReleaseArtifact(393740, "3efda8982647415f8a67e3adfa95139e9d2634bf4383f318972d28c0e021b14d", baseRef);
        return null;
    }

    private static File cachedJar(File directory, String id, RemoteFileMetadata metadata) {
        return new File(directory, id + "-" + metadata.localMd5 + ".jar");
    }

    // GitHub can replace an asset without changing the tag or its download URL.
    // A checksum returned by the same mirror as executable code cannot authenticate it.
    private static ReleaseArtifact lookupArtifact(Context context, String url) throws GeneralSecurityException, IOException {
        boolean latest = LATEST_RAW.matcher(url).matches();
        String endpoint = "https://api.github.com" + (latest ? LATEST_PATH
                : TAG_PATH + url.substring(DOWNLOAD_PREFIX.length(), url.lastIndexOf('/')));
        return readOfficial(context, new String[]{endpoint}, 3500, 3500, input -> {
            try {
                JSONObject release = new JSONObject(new String(RadioUiCatalog.read(input, 524288), "UTF-8"));
                String download = latest ? DOWNLOAD_PREFIX + release.optString("tag_name")
                        + "/" + pluginId(url) + ".jar" : url;
                org.json.JSONArray assets = release.getJSONArray("assets");
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.getJSONObject(i);
                    if (!download.equals(asset.optString("browser_download_url"))) continue;
                    String digest = asset.optString("digest");
                    long size = asset.optLong("size");
                    if (size > 0 && size <= InstalledPlugins.LIMIT && digest.matches("sha256:[0-9a-f]{64}"))
                        return new ReleaseArtifact((int) size, digest.substring(7), null);
                }
                return null;
            } catch (JSONException error) {
                throw new IOException("官方插件版本信息无效", error);
            }
        });
    }

    private static File refresh(Context context, String url, File directory, String id, SharedPreferences prefs,
            File cached, RemoteFileMetadata previous, String checkedKey) throws Exception {
        boolean warm = cached != null;
        boolean repair = warm && isSupersededRelease(url, previous.localMd5);
        ReleaseArtifact bundled = releaseArtifact(url);
        ReleaseArtifact live = null;
        // A mirror may return the same stale ETag or 304 forever. Ask the publisher
        // for the current asset digest before trusting a mirror on a warm cache.
        if (GithubProxy.isEnabled() && (warm || bundled == null)) {
            live = currentArtifact(context, url, id);
            if (live != null && cached != null && live.bytes == cached.length()
                    && live.sha256.equals(RemoteFileMetadata.sha256(cached))) {
                prefs.edit().putLong(checkedKey, System.currentTimeMillis()).apply();
                AppLog.i("JarChannel", "Release digest unchanged plugin=" + id);
                return cached;
            }
        }
        // Offline metadata is never authority to downgrade an unknown working cache.
        ReleaseArtifact expected = live != null ? live : (!warm || repair ? bundled : null);
        if (GithubProxy.isEnabled() && expected != null) {
            long deadline = SystemClock.elapsedRealtime() + (warm && !repair ? 10000 : 18000);
            File jar = fromMirrors(url, directory, id, prefs, checkedKey, expected, deadline);
            if (jar != null) return jar;
            // A cold install may have tried a digest bundled before the replacement.
            if (!warm && expected == bundled) {
                live = currentArtifact(context, url, id);
                if (live != null && !live.sha256.equals(bundled.sha256)) {
                    jar = fromMirrors(url, directory, id, prefs, checkedKey, live, deadline);
                    if (jar != null) return jar;
                }
            }
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("下载已取消");
        AppLog.i("JarChannel", "Official HTTPS release plugin=" + id);
        // Only the origin may answer a conditional request when live metadata is unavailable.
        boolean conditional = warm && live == null && !repair;
        try {
            return requestJar(client(context), url, warm ? 8000 : 25000, live, url, directory,
                    id, prefs, conditional ? cached : null, conditional ? previous : null, checkedKey);
        } catch (IOException error) {
            // Raw's CDN may briefly lag behind a release. Never forward its validators
            // to a different origin, and keep one cache key across both routes.
            if (!LATEST_RAW.matcher(url).matches() || Thread.currentThread().isInterrupted()) throw error;
            String fallback = "https://github.com/buhanzhe/ntv-plugin/releases/latest/download/" + id + ".jar";
            return requestJar(client(context), fallback, warm ? 8000 : 15000, live, url,
                    directory, id, prefs, null, null, checkedKey);
        }
    }

    private static ReleaseArtifact currentArtifact(Context context, String url, String id) {
        try {
            return lookupArtifact(context, url);
        } catch (IOException | GeneralSecurityException unavailable) {
            AppLog.w("JarChannel", "Release metadata unavailable plugin=" + id + " error="
                    + unavailable.getClass().getSimpleName());
            return null;
        }
    }

    private static File fromMirrors(String url, File directory, String id, SharedPreferences prefs,
            String checkedKey, ReleaseArtifact expected, long deadline) throws Exception {
        OkHttpClient mirror = NetworkClient.releaseTransport().connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS).build();
        for (String route : GithubProxy.jarRoutes(url)) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (url.equals(route) || remaining <= 0 || !GithubProxy.isEnabled()) break;
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("下载已取消");
            String host = new java.net.URL(route).getHost();
            try {
                File jar = requestJar(mirror, route, (int) Math.min(remaining, 12000), expected,
                        url, directory, id, prefs, null, null, checkedKey);
                GithubProxy.succeeded(route);
                AppLog.i("JarChannel", "Release mirror accepted " + host + " plugin=" + id);
                return jar;
            } catch (IOException error) {
                if (Thread.currentThread().isInterrupted()) throw error;
                GithubProxy.failed(route);
                AppLog.w("JarChannel", "Release mirror failed " + host + " plugin=" + id
                        + " error=" + error.getClass().getSimpleName());
            }
        }
        return null;
    }

    private static File requestJar(OkHttpClient client, String route, int timeout, ReleaseArtifact expected,
            String url, File directory, String id, SharedPreferences prefs, File cached,
            RemoteFileMetadata previous, String checkedKey) throws Exception {
        Headers.Builder headers = new Headers.Builder().set("Accept-Encoding", "identity");
        if (cached != null) previous.applyConditionalHeaders(headers, url);
        Request request = new Request.Builder().url(route).headers(headers.build()).build();
        OkHttpClient transport = client.newBuilder().callTimeout(timeout, TimeUnit.MILLISECONDS).build();
        // OkUrlFactory installs its own interceptors. Keep this client's redirect checks active.
        try (Response response = transport.newCall(request).execute()) {
            int status = response.code();
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED && cached != null) {
                prefs.edit().putLong(checkedKey, System.currentTimeMillis()).apply();
                return cached;
            }
            if (status != HttpURLConnection.HTTP_OK) throw new IOException("官方插件下载失败，HTTP " + status);
            RemoteFileMetadata remote = RemoteFileMetadata.fromResponse(response, url);
            if (remote.contentLength > InstalledPlugins.LIMIT) throw new IOException("插件文件过大");
            if (cached != null && previous.matchesRemote(remote, cached)) {
                prefs.edit().putLong(checkedKey, System.currentTimeMillis()).apply();
                return cached;
            }
            ResponseBody body = response.body();
            if (body == null) throw new IOException("官方插件响应没有文件内容");
            if (expected != null && remote.contentLength >= 0 && remote.contentLength != expected.bytes)
                throw new IOException("插件文件大小与发布清单不一致");
            return saveJar(body.byteStream(), remote, directory, id, prefs, checkedKey, expected);
        }
    }

    private static File saveJar(InputStream in, RemoteFileMetadata remote, File directory, String id,
            SharedPreferences prefs, String checkedKey, ReleaseArtifact expected) throws Exception {
        File temporary = File.createTempFile("release-", ".tmp", directory);
        try {
            if (expected != null) {
                RadioUiCatalog.saveVerified(in, temporary, expected.bytes, expected.sha256);
            } else {
                try (FileOutputStream out = new FileOutputStream(temporary)) {
                    byte[] buffer = new byte[16384];
                    int count, size = 0;
                    while ((count = in.read(buffer)) != -1) {
                        size += count;
                        if (size > InstalledPlugins.LIMIT) throw new IOException("插件文件过大");
                        out.write(buffer, 0, count);
                    }
                    out.getFD().sync();
                }
            }
            return cacheJar(temporary, remote, directory, id, prefs, checkedKey);
        } finally {
            temporary.delete();
        }
    }

    private static File cacheJar(File temporary, RemoteFileMetadata remote, File directory, String id,
            SharedPreferences prefs, String checkedKey) throws Exception {
        RemoteFileMetadata verified = remote.verify(temporary, "插件");
        InstalledPlugins.metadata(temporary, id);
        File jar = cachedJar(directory, id, verified);
        // Different release tags can refer to the same content-addressed file.
        synchronized (CACHE_WRITE) {
            if (!verified.matchesLocal(jar)) {
                if (!temporary.setReadOnly()) throw new IOException("无法将插件文件设为只读，请检查文件权限");
                RemoteFileMetadata.replaceAtomically(jar, temporary, "插件");
            }
        }
        prefs.edit().putString(remote.requestUrl, verified.toJson()).putLong(checkedKey, System.currentTimeMillis()).apply();
        return jar;
    }

    private static synchronized OkHttpClient client(Context context) throws GeneralSecurityException, IOException {
        if (client != null) return client;
        // MD5 checks transport and cached bytes. The official HTTPS download authenticates the publisher.
        // Use the same transport as mirror downloads. Some TVs reset GitHub
        // HTTP/2 streams mid-body, after the normal retry budget has elapsed.
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .protocols(Collections.singletonList(okhttp3.Protocol.HTTP_1_1))
                .dns(host -> NetworkClient.sharedClient().dns().lookup(host))
                .followSslRedirects(false)
                .connectTimeout(4000, TimeUnit.MILLISECONDS)
                .readTimeout(5000, TimeUnit.MILLISECONDS)
                .addNetworkInterceptor(chain -> {
                    okhttp3.HttpUrl url = chain.request().url();
                    String host = url.host();
                    String path = url.encodedPath();
                    if (!url.isHttps() || url.port() != 443 || !("github.com".equals(host)
                            || "release-assets.githubusercontent.com".equals(host)
                            || "objects.githubusercontent.com".equals(host)
                            || ("api.github.com".equals(host) && (CATALOG_PATH.equals(path) || LATEST_PATH.equals(path) || PYTHON_API.matcher(path).matches()
                            || path.startsWith(TAG_PATH) && path.substring(TAG_PATH.length()).matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}")))
                            || ("raw.githubusercontent.com".equals(host) && (PYTHON_RAW.matcher(path).matches()
                            || LATEST_RAW.matcher("https://" + host + path).matches())))) {
                        throw new IOException("官方插件下载跳转地址无效");
                    }
                    return chain.proceed(chain.request());
                });
        X509TrustManager trust = releaseTrust(context);
        if (TlsCompat.usesLegacyTransport(Build.VERSION.SDK_INT)) {
            builder.sslSocketFactory(new LegacyTlsSocket.Factory(trust), trust);
        } else {
            SSLContext tls = SSLContext.getInstance("TLS");
            tls.init(null, new TrustManager[]{trust}, null);
            builder.sslSocketFactory(tls.getSocketFactory(), trust);
        }
        client = builder.build();
        return client;
    }

    private static X509TrustManager releaseTrust(Context context) throws GeneralSecurityException, IOException {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null);
        X509TrustManager system = (X509TrustManager) factory.getTrustManagers()[0];
        KeyStore roots = KeyStore.getInstance(KeyStore.getDefaultType());
        roots.load(null);
        int index = 0;
        for (X509Certificate root : system.getAcceptedIssuers()) roots.setCertificateEntry("system-" + index++, root);
        // GitHub and its release asset CDN use roots that older Android builds lack.
        // https://www.sectigo.com/sectigo-public-root-cas-migration and https://letsencrypt.org/certificates/
        CertificateFactory certificates = CertificateFactory.getInstance("X.509");
        for (int resource : new int[]{R.raw.ntv_release_sectigo_e46, R.raw.ntv_release_isrg_x1}) {
            try (InputStream input = context.getResources().openRawResource(resource)) {
                roots.setCertificateEntry("release-" + resource, certificates.generateCertificate(input));
            }
        }
        factory.init(roots);
        return (X509TrustManager) factory.getTrustManagers()[0];
    }
}
