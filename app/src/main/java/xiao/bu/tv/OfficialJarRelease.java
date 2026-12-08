package xiao.bu.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.UnknownHostException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

import okhttp3.OkHttpClient;
import okhttp3.OkUrlFactory;

/** Downloads official channel plugins with the HTTP validators used for channel sources. */
final class OfficialJarRelease {
    private static final String DOWNLOAD_PREFIX = "https://github.com/buhanzhe/ntv-plugin/releases/download/";
    private static final Pattern ASSET = Pattern.compile(Pattern.quote(DOWNLOAD_PREFIX)
            + "[A-Za-z0-9][A-Za-z0-9._-]{0,79}/(bl|tvbox|file-browser)\\.jar");
    private static final long REFRESH_MS = TimeUnit.MINUTES.toMillis(1);
    private static final String CACHE_PREFERENCES = "channel-jar-release-cache";
    private static OkHttpClient client;

    private OfficialJarRelease() { }

    static boolean matches(String url) {
        return ASSET.matcher(url).matches();
    }

    static synchronized File download(Context context, String url, File directory) throws Exception {
        Matcher asset = ASSET.matcher(url);
        if (!asset.matches()) throw new IOException("官方插件地址无效");
        String id = asset.group(1);
        SharedPreferences prefs = context.getSharedPreferences(CACHE_PREFERENCES, Context.MODE_PRIVATE);
        String checkedKey = url + ":checked";
        RemoteFileMetadata previous = RemoteFileMetadata.fromJson(prefs.getString(url, ""));
        File cached = null;
        if (previous != null && previous.appliesTo(url) && !previous.localMd5.isEmpty()) {
            File jar = cachedJar(directory, id, previous);
            RemoteFileMetadata.recover(jar);
            if (previous.matchesLocal(jar)) cached = jar;
        }
        long now = System.currentTimeMillis();
        long checked = prefs.getLong(checkedKey, 0);
        if (cached != null && checked <= now && now - checked < REFRESH_MS) return cached;

        try {
            return refresh(context, url, directory, id, prefs, cached, previous, checkedKey);
        } catch (Exception error) {
            if (cached != null) {
                AppLog.w("JarChannel", "Unable to refresh release plugin " + id, error);
                prefs.edit().putLong(checkedKey, System.currentTimeMillis()).apply();
                return cached;
            }
            String expected = mirrorPin(url);
            if (expected == null || !GithubProxy.isEnabled() || Thread.currentThread().isInterrupted()
                    || !(error instanceof InterruptedIOException || error instanceof SSLException
                         || error instanceof ConnectException || error instanceof UnknownHostException)) throw error;
            AppLog.i("JarChannel", "Direct release download unavailable, trying verified mirror for " + id);
            try {
                byte[] bytes = RadioUiCatalog.download(url, InstalledPlugins.LIMIT, 15000);
                if (!expected.equals(TvbusBundle.sha(bytes))) throw new IOException("加速下载的插件校验失败");
                RemoteFileMetadata remote = new RemoteFileMetadata(url, bytes.length, "", "", "", 0L);
                return saveJar(new ByteArrayInputStream(bytes), remote, directory, id, prefs, checkedKey);
            } catch (Exception backupError) {
                throw new IOException("官方插件下载失败，请检查电视网络后重试", backupError);
            }
        }
    }

    private static String mirrorPin(String url) {
        // The v1.0.7 release catalog provides an independent pin for these fallback downloads.
        String base = DOWNLOAD_PREFIX + "v1.0.7/";
        if (url.equals(base + "tvbox.jar")) return "f3d366ea6cacc74656d31101639a06fc47c63fa54e110adf4aa0fde3b9a068f6";
        if (url.equals(base + "bl.jar")) return "44508531a0ccaa078a1d6d3a4d0ef4351e61c6e8f34bf01954b5dcaebf04a661";
        if (url.equals(base + "file-browser.jar")) return "3efda8982647415f8a67e3adfa95139e9d2634bf4383f318972d28c0e021b14d";
        return null;
    }

    private static File cachedJar(File directory, String id, RemoteFileMetadata metadata) {
        return new File(directory, id + "-" + metadata.localMd5 + ".jar");
    }

    private static File refresh(Context context, String url, File directory, String id, SharedPreferences prefs,
            File cached, RemoteFileMetadata previous, String checkedKey) throws Exception {
        int timeout = cached == null ? 25000 : 8000;
        HttpURLConnection connection = new OkUrlFactory(client(context).newBuilder()
                .callTimeout(timeout, TimeUnit.MILLISECONDS).build()).open(new URL(url));
        connection.setRequestProperty("Accept-Encoding", "identity");
        if (cached != null) previous.applyConditionalHeaders(connection, url);
        try {
            int status = connection.getResponseCode();
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED && cached != null) {
                prefs.edit().putLong(checkedKey, System.currentTimeMillis()).apply();
                return cached;
            }
            if (status != HttpURLConnection.HTTP_OK) throw new IOException("官方插件下载失败，HTTP " + status);
            RemoteFileMetadata remote = RemoteFileMetadata.fromResponse(connection, url);
            if (remote.contentLength > InstalledPlugins.LIMIT) throw new IOException("插件文件过大");
            if (cached != null && previous.matchesRemote(remote, cached)) {
                prefs.edit().putLong(checkedKey, System.currentTimeMillis()).apply();
                return cached;
            }
            try (InputStream in = connection.getInputStream()) {
                return saveJar(in, remote, directory, id, prefs, checkedKey);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static File saveJar(InputStream in, RemoteFileMetadata remote, File directory, String id,
            SharedPreferences prefs, String checkedKey) throws Exception {
        File temporary = File.createTempFile("release-", ".tmp", directory);
        try {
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
            RemoteFileMetadata verified = remote.verify(temporary, "插件");
            InstalledPlugins.metadata(temporary, id);
            File jar = cachedJar(directory, id, verified);
            if (!verified.matchesLocal(jar)) {
                if (!temporary.setReadOnly()) throw new IOException("插件必须只读");
                RemoteFileMetadata.replaceAtomically(jar, temporary, "插件");
            }
            prefs.edit().putString(remote.requestUrl, verified.toJson()).putLong(checkedKey, System.currentTimeMillis()).apply();
            return jar;
        } finally {
            temporary.delete();
        }
    }

    private static synchronized OkHttpClient client(Context context) throws GeneralSecurityException, IOException {
        if (client != null) return client;
        // MD5 checks transport and cached bytes. The official HTTPS download authenticates the publisher.
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .dns(host -> NetworkClient.sharedClient().dns().lookup(host))
                .followSslRedirects(false)
                .connectTimeout(4000, TimeUnit.MILLISECONDS)
                .readTimeout(5000, TimeUnit.MILLISECONDS)
                .addNetworkInterceptor(chain -> {
                    okhttp3.HttpUrl url = chain.request().url();
                    String host = url.host();
                    if (!url.isHttps() || url.port() != 443 || !("github.com".equals(host)
                            || "release-assets.githubusercontent.com".equals(host)
                            || "objects.githubusercontent.com".equals(host))) {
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
