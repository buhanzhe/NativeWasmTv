package xiao.bu.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import org.json.JSONArray;
import org.json.JSONObject;

/** Resolves the official Python runtime while keeping a loaded interpreter usable. */
final class PythonRuntimeRelease {
    private static final String REPOSITORY = "buhanzhe/ntv-plugin";
    private static final String RELEASES = "https://github.com/" + REPOSITORY + "/releases/download/";
    private static final String NEXT_DIGEST = "python-next";
    private static final long CHECK_INTERVAL_MS = TimeUnit.MINUTES.toMillis(10);
    private static final AtomicBoolean REFRESHING = new AtomicBoolean();
    private static volatile long lastCheck = -1L;

    private PythonRuntimeRelease() { }

    private static final Pattern CRYPTO_IMPORT = Pattern.compile(
            "(?m)^[ \\t]*(?:from|import)[ \\t]+Crypto(?:\\.|\\s|$)");

    static boolean requiresCrypto(String source) {
        return source != null && source.contains("Crypto") && CRYPTO_IMPORT.matcher(source).find();
    }

    static boolean hasCrypto(File file) throws IOException {
        try (ZipFile archive = new ZipFile(file)) {
            // ARM64 installs packages in the bridge root, ARM32 in the stdlib.
            return archive.getEntry("runtime/Crypto/__init__.py") != null
                    || archive.getEntry("runtime/lib/python3.11/Crypto/__init__.py") != null;
        }
    }

    static String upgradeNotice(Context context) {
        return preferences(context).getString(NEXT_DIGEST, "").isEmpty()
                ? "当前 Python 缺少加密组件，请联网更新运行时后重启应用"
                : "新版 Python 运行时已下载，请重启应用以启用加密组件";
    }

    static File prepare(Context context, boolean needsCrypto) throws Exception {
        SharedPreferences prefs = preferences(context);
        File pending = usableArchive(context, prefs.getString(NEXT_DIGEST, ""));
        if (pending != null && (!needsCrypto || hasCrypto(pending))) return pending;
        File installed = usableArchive(context, prefs.getString("python", ""));
        if (installed != null && (!needsCrypto || hasCrypto(installed))) return installed;
        // CPython cannot be replaced in this process once loaded. Resolve a
        // compatible archive before initializing an old interpreter, not after.
        File downloaded;
        try {
            downloaded = initialDownload(context).get();
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw cancelled;
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IOException("Python 运行时下载失败", failed);
        }
        if (needsCrypto && !hasCrypto(downloaded))
            throw new IOException("此站点需要带加密组件的 Python 运行时，请更新后重试");
        return downloaded;
    }

    // The TVBox page timeout is shorter than the bounded transfer on older TVs.
    // A cancelled page stops waiting, but the next page can reuse the same work.
    private static FutureTask<File> preparing;
    private static synchronized FutureTask<File> initialDownload(Context context) {
        if (preparing != null && !preparing.isDone()) return preparing;
        Context app = context.getApplicationContext();
        FutureTask<File> task = new FutureTask<>(() -> {
            Artifact release = resolve(app, true);
            File file = download(app, release);
            if (!preferences(app).edit().putString(NEXT_DIGEST, release.sha256).commit())
                throw new IOException("无法保存待启用的 Python 运行时");
            lastCheck = SystemClock.elapsedRealtime();
            return file;
        });
        Thread worker = new Thread(task, "python-runtime-install");
        worker.start();
        preparing = task;
        return task;
    }

    static void activate(Context context, String digest) {
        SharedPreferences prefs = preferences(context);
        boolean consumePending = digest.equals(prefs.getString(NEXT_DIGEST, ""));
        if (!consumePending && digest.equals(prefs.getString("python", ""))) return;
        SharedPreferences.Editor editor = prefs.edit().putString("python", digest);
        if (consumePending) editor.remove(NEXT_DIGEST);
        if (!editor.commit()) AppLog.w("PythonRuntime", "Unable to record the active runtime");
    }

    static void refresh(Context context, File active) {
        long checked = lastCheck;
        if (checked >= 0 && SystemClock.elapsedRealtime() - checked < CHECK_INTERVAL_MS) return;
        if (!REFRESHING.compareAndSet(false, true)) return;
        Context app = context.getApplicationContext();
        Thread worker = new Thread(() -> {
            try {
                Artifact artifact = resolve(app, false);
                SharedPreferences prefs = preferences(app);
                if (artifact.matches(active)) {
                    prefs.edit().remove(NEXT_DIGEST).commit();
                } else {
                    download(app, artifact);
                    // The native interpreter stays loaded until the next process starts.
                    if (!prefs.edit().putString(NEXT_DIGEST, artifact.sha256).commit())
                        throw new IOException("无法保存待启用的 Python 运行时");
                }
            } catch (Exception error) {
                AppLog.w("PythonRuntime", "Unable to refresh the Python runtime", error);
            } finally {
                lastCheck = SystemClock.elapsedRealtime();
                REFRESHING.set(false);
            }
        }, "python-runtime-refresh");
        worker.setPriority(Thread.MIN_PRIORITY);
        worker.start();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("installed-plugins", Context.MODE_PRIVATE);
    }

    private static File usableArchive(Context context, String digest) throws IOException {
        if (!digest.matches("[0-9a-f]{64}")) return null;
        File file = new File(InstalledPlugins.directory(context), digest + ".jar");
        if (!file.isFile() || file.length() > InstalledPlugins.LIMIT) return null;
        try {
            InstalledPlugins.metadata(file, "python");
            return file;
        } catch (Exception error) {
            AppLog.w("PythonRuntime", "Ignoring an unreadable Python archive", error);
            return null;
        }
    }

    static Artifact resolve(Context context, boolean allowCachedCatalog) throws Exception {
        String abi = InstalledPlugins.pythonAbi();
        fileName(abi);
        SharedPreferences catalog = context.getSharedPreferences("python-runtime-release", Context.MODE_PRIVATE);
        try {
            JSONObject fresh = OfficialJarRelease.readCatalog(context);
            Artifact catalogEntry = select(fresh, abi, Build.VERSION.SDK_INT);
            catalog.edit().putString("official-catalog", fresh.toString()).apply();
            return catalogEntry;
        } catch (Exception unavailable) {
            if (!allowCachedCatalog || Thread.currentThread().isInterrupted()) throw unavailable;
            String saved = catalog.getString("official-catalog", "");
            if (!saved.isEmpty()) {
                try {
                    Artifact known = select(new JSONObject(saved), abi, Build.VERSION.SDK_INT);
                    AppLog.i("PythonTransfer", "Using the last official catalog " + known.release);
                    return known;
                } catch (Exception invalidCatalog) {
                    AppLog.w("PythonTransfer", "The saved runtime catalog is no longer usable", invalidCatalog);
                }
            }
            try (InputStream in = context.getAssets().open("python-runtime-catalog.json")) {
                JSONObject published = new JSONObject(new String(RadioUiCatalog.read(in, 65536), "UTF-8"));
                Artifact known = select(published, abi, Build.VERSION.SDK_INT);
                AppLog.i("PythonTransfer", "Using the packaged official catalog " + known.release);
                return known;
            } catch (Exception packagedUnavailable) {
                throw unavailable;
            }
        }
    }

    static Artifact select(JSONObject catalog, String abi, int sdk) throws Exception {
        String file = fileName(abi);
        String release = catalog.getString("release");
        if (catalog.getInt("schema") != 1 || !release.matches("v[0-9]+\\.[0-9]+\\.[0-9]+"))
            throw new IOException("Python 运行时清单格式无效");
        JSONArray plugins = catalog.getJSONArray("plugins");
        for (int i = 0; i < plugins.length(); i++) {
            JSONObject plugin = plugins.getJSONObject(i);
            if (!"python".equals(plugin.optString("id")) || !"python".equals(plugin.optString("kind"))) continue;
            JSONArray artifacts = plugin.getJSONArray("artifacts");
            for (int j = 0; j < artifacts.length(); j++) {
                JSONObject item = artifacts.getJSONObject(j);
                if (!file.equals(item.optString("file"))) continue;
                int minSdk = item.getInt("minSdk");
                JSONArray abis = item.getJSONArray("abis");
                if (minSdk >= 14 && minSdk <= sdk && abis.length() == 1 && abi.equals(abis.optString(0)))
                    return new Artifact(release, file, item);
            }
        }
        throw new IOException("暂无适用于当前 Android 版本和 " + abi + " 架构的 Python 运行时");
    }

    private static String fileName(String abi) throws IOException {
        if ("armeabi-v7a".equals(abi)) return "python-arm32.jar";
        if ("arm64-v8a".equals(abi)) return "python-arm64.jar";
        throw new IOException("暂无 " + abi + " 架构的 Python 运行时");
    }

    private static File download(Context context, Artifact artifact) throws Exception {
        File cached = usableArchive(context, artifact.sha256);
        if (cached != null && artifact.matches(cached)) return cached;
        File directory = InstalledPlugins.directory(context);
        File staging = File.createTempFile("python-", ".tmp", directory);
        try {
            String path = "plugins/python/dist/" + artifact.file;
            String contents = "https://api.github.com/repos/" + REPOSITORY + "/contents/" + path + "?ref=" + artifact.release;
            String source = "https://raw.githubusercontent.com/" + REPOSITORY + "/" + artifact.release + "/" + path;
            OfficialJarRelease.downloadPython(context, artifact.url, contents, source, staging, artifact.bytes, artifact.sha256);
            if (!artifact.md5.isEmpty() && !artifact.md5.equals(RemoteFileMetadata.md5(staging)))
                throw new IOException("Python 运行时 MD5 校验失败");
            InstalledPlugins.metadata(staging, "python");
            if (!staging.setReadOnly()) throw new IOException("无法设置 Python 运行时为只读");
            File target = new File(directory, artifact.sha256 + ".jar");
            RemoteFileMetadata.replaceAtomically(target, staging, "Python 运行时");
            return target;
        } finally {
            staging.delete();
        }
    }

    static final class Artifact {
        final String release, file, url, sha256, md5;
        final int bytes;

        Artifact(String release, String file, JSONObject item) throws Exception {
            this.release = release;
            this.file = file;
            url = RELEASES + release + "/" + file;
            sha256 = item.getString("sha256");
            md5 = item.optString("md5", "");
            bytes = item.getInt("bytes");
            if (!url.equals(item.getString("url")) || !sha256.matches("[0-9a-f]{64}")
                    || (!md5.isEmpty() && !md5.matches("[0-9a-f]{32}"))
                    || bytes < 1 || bytes > InstalledPlugins.LIMIT)
                throw new IOException("Python 运行时下载信息无效");
        }

        boolean matches(File archive) throws IOException {
            return archive.isFile() && archive.length() == bytes && (md5.isEmpty()
                    ? archive.getName().equals(sha256 + ".jar") : md5.equals(RemoteFileMetadata.md5(archive)));
        }
    }
}
