package xiao.bu.channel.files;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Base64;
import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.security.SecureRandom;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;
import xiao.bu.channel.files.crypto.bc.crypto.engines.AESEngine;
import xiao.bu.channel.files.crypto.bc.crypto.modes.GCMBlockCipher;
import xiao.bu.channel.files.crypto.bc.crypto.params.AEADParameters;
import xiao.bu.channel.files.crypto.bc.crypto.params.KeyParameter;

/** Keeps a remembered account for each SMB server and port. */
final class SmbLogins {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String PREFIX = "smb-login-v1:";
    private static final String HISTORY = "smb-recent-v1";
    private static final String PRIVATE_KEY = "key-v1";
    private final Context context;
    private final SharedPreferences prefs;

    SmbLogins(Context context, SharedPreferences prefs) {
        this.context = context.getApplicationContext();
        this.prefs = prefs;
    }

    java.util.List<String> recent() {
        String history = prefs.getString(HISTORY, null);
        if (history == null) {
            // Older versions stored guest access only in "address" and one login per server.
            history = "";
            for (String key : prefs.getAll().keySet()) {
                if (!key.startsWith(PREFIX)) continue;
                try {
                    Login login = new Login(key, prefs.getString(key, ""));
                    if (key.equals(PREFIX + SmbAddress.server(login.address)))
                        history = SmbHistory.encode(login.address, history);
                } catch (Exception ignored) {}
            }
            history = SmbHistory.encode(prefs.getString("address", ""), history);
            prefs.edit().putString(HISTORY, history).apply();
        }
        return SmbHistory.recent("", history);
    }

    void rememberLocation(SharedPreferences.Editor edit, String address) {
        edit.putString(HISTORY, SmbHistory.encode(address, prefs.getString(HISTORY, "")));
        edit.putString("address", address);
    }

    void forgetLocation(String address) {
        java.util.List<String> items = recent();
        if (!items.remove(address)) return;
        SharedPreferences.Editor edit = prefs.edit();
        edit.putString(HISTORY, android.text.TextUtils.join("\n", items));
        if (address.equals(prefs.getString("address", ""))) {
            if (items.isEmpty()) edit.remove("address");
            else edit.putString("address", items.get(0));
        }
        Login login = find(address);
        if (login != null) edit.remove(login.key);
        edit.apply();
    }

    static final class Login {
        final String key, address, user, domain, encoded;
        final JSONObject record;

        Login(String key, String encoded) throws Exception {
            this.key = key;
            this.encoded = encoded;
            record = new JSONObject(encoded);
            address = record.getString("address");
            user = record.getString("user");
            domain = record.getString("domain");
        }

        boolean matches(String user, String domain) {
            return this.user.equals(user) && this.domain.equals(domain);
        }
    }

    Login find(String address) {
        try {
            String server = SmbAddress.server(address);
            String key = PREFIX + server;
            String encoded = prefs.getString(key, null);
            if (encoded == null) return null;
            Login login = new Login(key, encoded);
            return !login.user.isEmpty() && server.equals(SmbAddress.server(login.address)) ? login : null;
        } catch (Exception invalid) {
            return null;
        }
    }

    Login prepare(String address, String user, String domain, String password) throws Exception {
        String key = PREFIX + SmbAddress.server(address);
        boolean useKeystore = Build.VERSION.SDK_INT >= 18;
        byte[] secret = useKeystore ? randomBytes(16) : privateKey(true);
        byte[] clear = password.getBytes(UTF8);
        try {
            byte[] nonce = randomBytes(12);
            byte[] encrypted = crypt(true, secret, nonce, account(key, user, domain), clear);
            JSONObject record = new JSONObject().put("address", address).put("user", user).put("domain", domain)
                    .put("nonce", encode(nonce)).put("password", encode(encrypted));
            if (useKeystore) record.put("wrapped", encode(SmbPasswordKey.wrap(context, secret)));
            return new Login(key, record.toString());
        } finally {
            Arrays.fill(clear, (byte) 0);
            Arrays.fill(secret, (byte) 0);
        }
    }

    String password(Login login) throws Exception {
        JSONObject record = login.record;
        boolean wrapped = record.has("wrapped");
        if (wrapped && Build.VERSION.SDK_INT < 18) throw new IOException("系统密钥不可用");
        byte[] secret = wrapped ? SmbPasswordKey.unwrap(decode(record, "wrapped")) : privateKey(false);
        try {
            byte[] clear = crypt(false, secret, decode(record, "nonce"),
                    account(login.key, login.user, login.domain), decode(record, "password"));
            try { return new String(clear, UTF8); }
            finally { Arrays.fill(clear, (byte) 0); }
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    void save(SharedPreferences.Editor edit, Login login) {
        edit.putString(login.key, login.encoded);
    }

    void forget(Login login) {
        if (login.encoded.equals(prefs.getString(login.key, null))) prefs.edit().remove(login.key).apply();
    }

    private byte[] privateKey(boolean create) throws IOException {
        // Android 4.0–4.2 keeps the key inside the host app's private data.
        synchronized (SmbLogins.class) {
            SharedPreferences keys = context.getSharedPreferences("file-browser-smb-key", Context.MODE_PRIVATE);
            String encoded = keys.getString(PRIVATE_KEY, null);
            if (encoded != null) return Base64.decode(encoded, Base64.NO_WRAP);
            if (!create) throw new IOException("本机密码密钥不可用");
            byte[] key = randomBytes(16);
            if (!keys.edit().putString(PRIVATE_KEY, encode(key)).commit()) throw new IOException("无法保存本机密码密钥");
            return key;
        }
    }

    private static byte[] account(String key, String user, String domain) {
        return new JSONArray().put(key).put(user).put(domain).toString().getBytes(UTF8);
    }

    private static byte[] crypt(boolean encrypt, byte[] key, byte[] nonce, byte[] account, byte[] input) throws Exception {
        GCMBlockCipher cipher = new GCMBlockCipher(new AESEngine());
        cipher.init(encrypt, new AEADParameters(new KeyParameter(key), 128, nonce, account));
        byte[] result = new byte[cipher.getOutputSize(input.length)];
        int length = cipher.processBytes(input, 0, input.length, result, 0);
        cipher.doFinal(result, length);
        return result;
    }

    private static byte[] randomBytes(int count) throws IOException {
        byte[] result = new byte[count];
        if (Build.VERSION.SDK_INT >= 19) {
            new SecureRandom().nextBytes(result);
        } else {
            // Use the kernel's random stream on Android versions before the SecureRandom fix.
            try (DataInputStream random = new DataInputStream(new FileInputStream("/dev/urandom"))) {
                random.readFully(result);
            }
        }
        return result;
    }

    private static String encode(byte[] value) { return Base64.encodeToString(value, Base64.NO_WRAP); }

    private static byte[] decode(JSONObject object, String name) throws Exception {
        return Base64.decode(object.getString(name), Base64.NO_WRAP);
    }
}
