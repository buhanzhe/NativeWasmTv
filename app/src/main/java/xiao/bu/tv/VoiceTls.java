package xiao.bu.tv;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.security.auth.x500.X500Principal;

/** On-demand local HTTPS identity. The private key never leaves app-private storage. */
final class VoiceTls {
    static final class UnsupportedTls extends IOException {}
    private static final long DAY = 86400000L;
    final SSLServerSocket socket;
    final String fingerprint;
    final InetAddress address;

    VoiceTls(File file, InetAddress local, int port) throws Exception {
        address = local;
        String alias = "ntv-" + local.getHostAddress();
        char[] password = new char[0];
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        X509Certificate cert = null;
        if (file.isFile()) {
            try (FileInputStream input = new FileInputStream(file)) {
                store.load(input, password);
                X509Certificate saved = (X509Certificate) store.getCertificate(alias);
                if (saved != null && store.isKeyEntry(alias)) {
                    saved.checkValidity(new Date(System.currentTimeMillis() + DAY));
                    saved.checkValidity();
                    cert = saved;
                }
            } catch (Exception invalid) { /* Replace a stale or incomplete local identity. */ }
        }
        if (cert == null) {
            KeyPairGenerator keys = KeyPairGenerator.getInstance("RSA");
            keys.initialize(2048);
            KeyPair pair = keys.generateKeyPair();
            cert = certificate(pair, local);
            store.load(null, password);
            store.setKeyEntry(alias, pair.getPrivate(), password, new Certificate[]{cert});
            try (FileOutputStream output = new FileOutputStream(file)) { store.store(output, password); }
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()))
            hex.append(String.format(Locale.US, "%02X", b & 255));
        fingerprint = hex.toString();
        KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(store, password);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(factory.getKeyManagers(), null, null);
        socket = (SSLServerSocket) tls.getServerSocketFactory().createServerSocket(port, 8, local);
        if (Arrays.asList(socket.getSupportedProtocols()).contains("TLSv1.2")) {
            socket.setEnabledProtocols(Arrays.asList(socket.getSupportedProtocols()).contains("TLSv1.3")
                    ? new String[]{"TLSv1.3", "TLSv1.2"} : new String[]{"TLSv1.2"});
        } else {
            socket.close();
            throw new UnsupportedTls();
        }
    }

    // Minimal X.509 v3 leaf, SHA256withRSA and iPAddress SAN. No CA or shared APK key.
    private static X509Certificate certificate(KeyPair pair, InetAddress address) throws Exception {
        byte[] algorithm = der(48, new byte[]{6,9,42,(byte)134,72,(byte)134,(byte)247,13,1,1,11,5,0});
        byte[] name = new X500Principal("CN=nTv Voice").getEncoded();
        long now = System.currentTimeMillis();
        byte[] san = der(48, new byte[]{6,3,85,29,17}, der(4, der(48, der(135, address.getAddress()))));
        byte[] basic = der(48, new byte[]{6,3,85,29,19,1,1,(byte)255}, der(4, der(48)));
        byte[] tbs = der(48, der(160, new byte[]{2,1,2}),
                der(2, new BigInteger(128, new SecureRandom()).setBit(0).toByteArray()),
                algorithm, name, der(48, time(now - DAY), time(now + 364 * DAY)), name,
                pair.getPublic().getEncoded(), der(163, der(48, basic, san)));
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(tbs);
        byte[] encoded = der(48, tbs, algorithm, der(3, new byte[]{0}, signer.sign()));
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(encoded));
    }

    private static byte[] time(long value) throws IOException {
        SimpleDateFormat format = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return der(23, format.format(new Date(value)).getBytes("US-ASCII"));
    }

    private static byte[] der(int tag, byte[]... values) throws IOException {
        int size = 0;
        for (byte[] v : values) size += v.length;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(tag);
        if (size >= 256) { bytes.write(130); bytes.write(size >> 8); }
        else if (size >= 128) bytes.write(129);
        bytes.write(size);
        for (byte[] v : values) bytes.write(v);
        return bytes.toByteArray();
    }
}
