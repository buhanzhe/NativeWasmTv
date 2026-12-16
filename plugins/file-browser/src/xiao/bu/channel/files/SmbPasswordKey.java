package xiao.bu.channel.files;

import android.content.Context;
import android.security.KeyPairGeneratorSpec;
import java.math.BigInteger;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.util.Calendar;
import javax.crypto.Cipher;
import javax.security.auth.x500.X500Principal;

/** Android 4.3+ key management, called only after checking the API level. */
final class SmbPasswordKey {
    private static final String STORE = "AndroidKeyStore";
    private static final String ALIAS = "ntv-file-browser-smb-v1";

    private SmbPasswordKey() {}

    static synchronized byte[] wrap(Context context, byte[] key) throws Exception {
        KeyStore store = open();
        if (!store.containsAlias(ALIAS)) {
            Calendar dates = Calendar.getInstance();
            KeyPairGeneratorSpec.Builder spec = new KeyPairGeneratorSpec.Builder(context)
                    .setAlias(ALIAS).setSubject(new X500Principal("CN=nTv File Browser"))
                    .setSerialNumber(BigInteger.ONE).setStartDate(dates.getTime());
            dates.add(Calendar.YEAR, 30);
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA", STORE);
            generator.initialize(spec.setEndDate(dates.getTime()).build());
            generator.generateKeyPair();
        }
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, store.getCertificate(ALIAS).getPublicKey());
        return cipher.doFinal(key);
    }

    static byte[] unwrap(byte[] wrapped) throws Exception {
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.DECRYPT_MODE, open().getKey(ALIAS, null));
        return cipher.doFinal(wrapped);
    }

    private static KeyStore open() throws Exception {
        KeyStore store = KeyStore.getInstance(STORE);
        store.load(null);
        return store;
    }
}
