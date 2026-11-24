package xiao.bu.tv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Read the local log attachment before touching the user-selected destination. */
final class ManagementLogDownload {
    static byte[] read(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);
        connection.setInstanceFollowRedirects(false);
        try {
            if (connection.getResponseCode() != 200) throw new IOException("Log download failed");
            try (InputStream input = connection.getInputStream();
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (bytes.size() + count > 4 * 1024 * 1024) throw new IOException("Log attachment too large");
                    bytes.write(buffer, 0, count);
                }
                int expected = connection.getContentLength();
                if (expected >= 0 && bytes.size() != expected) throw new IOException("Incomplete log attachment");
                return bytes.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }
}
