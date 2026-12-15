package xiao.bu.tv;

import android.content.SharedPreferences;
import android.os.Build;

import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import okhttp3.internal.tls.OkHostnameVerifier;

/** HTTPS transport for playback and the browser. */
final class TlsCompat {
    static final String PREFERENCE = "ignore_certificate_errors";
    private static final String TAG = "TlsCompat";
    private static volatile boolean ignoreCertificateErrors = true;
    private static Transport installed;

    static final class Transport {
        final boolean ignoresCertificateErrors;
        final SSLSocketFactory sockets;
        final X509TrustManager trust;
        final HostnameVerifier hostname;

        Transport(boolean ignore, SSLSocketFactory sockets, X509TrustManager trust,
                HostnameVerifier hostname) {
            this.ignoresCertificateErrors = ignore;
            this.sockets = sockets;
            this.trust = trust;
            this.hostname = hostname;
        }
    }

    private TlsCompat() {
    }

    static boolean ignoresCertificateErrors() {
        return ignoreCertificateErrors;
    }

    static synchronized void setIgnoreCertificateErrors(boolean ignore) {
        if (ignore == ignoreCertificateErrors) return;
        ignoreCertificateErrors = ignore;
        if (installed != null) install();
    }

    static synchronized boolean saveIgnoreCertificateErrors(SharedPreferences preferences, boolean ignore) {
        if (ignore == ignoreCertificateErrors) return false;
        setIgnoreCertificateErrors(ignore);
        preferences.edit().putBoolean(PREFERENCE, ignore).apply();
        return true;
    }

    static synchronized Transport install() {
        boolean ignore = ignoreCertificateErrors;
        if (installed != null && installed.ignoresCertificateErrors == ignore) return installed;

        // HttpURLConnection pools HTTPS connections by default. A slightly larger pool keeps
        // playlist and segment handshakes from repeatedly competing on Android 4.x.
        System.setProperty("http.keepAlive", "true");
        System.setProperty("http.maxConnections", "8");

        try {
            X509TrustManager trust = ignore ? new TrustAllManager() : platformTrust();
            HostnameVerifier hostname = ignore ? (name, session) -> true : OkHostnameVerifier.INSTANCE;
            SSLSocketFactory sockets;
            // Android 5/6 Conscrypt still waits with select()/FD_SET. A socket or
            // its handshake wakeup pipe above FD_SETSIZE aborts the whole process
            // (__FD_SET_chk), rather than throwing an IOException. Our transport
            // uses Java socket I/O and never passes descriptors to that TLS path.
            // Android 4.x also needs its missing modern cipher suites.
            if (usesLegacyTransport(Build.VERSION.SDK_INT)) {
                sockets = new LegacyTlsSocket.Factory(trust);
            } else {
                SSLContext context = SSLContext.getInstance("TLS");
                context.init(null, new TrustManager[] {trust}, new SecureRandom());
                sockets = context.getSocketFactory();
            }
            HttpsURLConnection.setDefaultSSLSocketFactory(sockets);
            HttpsURLConnection.setDefaultHostnameVerifier(hostname);
            installed = new Transport(ignore, sockets, trust, hostname);
        } catch (GeneralSecurityException error) {
            AppLog.e(TAG, "Unable to configure the HTTPS transport", error);
            HttpsURLConnection.setDefaultSSLSocketFactory((SSLSocketFactory) SSLSocketFactory.getDefault());
            HttpsURLConnection.setDefaultHostnameVerifier(OkHostnameVerifier.INSTANCE);
            installed = new Transport(ignore, null, null, OkHostnameVerifier.INSTANCE);
        }
        return installed;
    }

    static boolean usesLegacyTransport(int sdk) {
        return sdk < 24;
    }

    static synchronized X509TrustManager trustManager() {
        return install().trust;
    }

    private static X509TrustManager platformTrust() throws GeneralSecurityException {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null);
        for (TrustManager manager : factory.getTrustManagers()) {
            if (manager instanceof X509TrustManager) return (X509TrustManager) manager;
        }
        throw new GeneralSecurityException("No platform X509 trust manager");
    }

    private static final class TrustAllManager implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

}
