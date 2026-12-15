package xiao.bu.tv;

import android.os.SystemClock;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.ByteString;

/** Continues a large runtime transfer across official and configured download routes. */
final class PythonArchiveTransfer {
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");
    private static final int TOTAL_MS = 75000;
    private static final int CHECK_PROGRESS_MS = 35000;
    private static final int ATTEMPT_MS = 55000;

    static final class Route {
        final OkHttpClient client;
        final String url;

        Route(OkHttpClient client, String url) {
            this.client = client;
            this.url = url;
        }
    }

    private PythonArchiveTransfer() { }

    static void download(List<Route> routes, File target, int bytes, String sha) throws IOException {
        long deadline = SystemClock.elapsedRealtime() + TOTAL_MS;
        IOException failure = null;
        try (RandomAccessFile output = new RandomAccessFile(target, "rw")) {
            output.setLength(0);
            for (Route route : routes) {
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0) break;
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Python 运行时下载已取消");
                long before = output.length();
                long started = SystemClock.elapsedRealtime();
                Request request = new Request.Builder().url(route.url)
                        .header("Accept", "application/vnd.github.raw+json")
                        .header("Accept-Encoding", "identity")
                        .header("Range", "bytes=" + before + "-").build();
                try {
                    transfer(route.client, request, output, bytes, Math.min(remaining, ATTEMPT_MS));
                    if (output.length() != bytes) throw new IOException("Python 运行时尚未传输完整");
                    if (!sha.equals(sha256(target))) {
                        output.setLength(0);
                        throw new IOException("Python 运行时 SHA-256 校验失败");
                    }
                    output.getFD().sync();
                    GithubProxy.succeeded(route.url);
                    AppLog.i("PythonTransfer", "Verified " + request.url().host() + " offset=" + before
                            + " elapsedMs=" + (SystemClock.elapsedRealtime() - started));
                    return;
                } catch (IOException error) {
                    if (output.length() >= bytes) output.setLength(0);
                    failure = error;
                    GithubProxy.failed(route.url);
                    AppLog.w("PythonTransfer", "Route " + request.url().host() + " offset=" + before
                            + " saved=" + output.length() + " elapsedMs=" + (SystemClock.elapsedRealtime() - started)
                            + " " + error.getClass().getSimpleName());
                }
            }
        }
        throw new IOException("Python 运行时下载失败，请检查设备网络后重试", failure);
    }

    private static void transfer(OkHttpClient client, Request request, RandomAccessFile output,
            int bytes, long timeoutMs) throws IOException {
        long started = SystemClock.elapsedRealtime();
        OkHttpClient transfer = client.newBuilder().connectTimeout(4000, TimeUnit.MILLISECONDS)
                .readTimeout(7000, TimeUnit.MILLISECONDS).retryOnConnectionFailure(false)
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build();
        try (Response response = transfer.newCall(request).execute()) {
            ResponseBody body = response.body();
            if (body == null) throw new IOException("Python 运行时下载响应为空");
            long offset = 0;
            long length = bytes;
            if (response.code() == 206) {
                Matcher range = CONTENT_RANGE.matcher(response.header("Content-Range", ""));
                if (!range.matches()) throw new IOException("Python 分片范围无效");
                try {
                    offset = Long.parseLong(range.group(1));
                    long end = Long.parseLong(range.group(2));
                    long total = Long.parseLong(range.group(3));
                    if (offset != output.length() || end < offset || end >= bytes || total != bytes)
                        throw new IOException("Python 分片范围和清单不一致");
                    length = end - offset + 1;
                } catch (NumberFormatException error) {
                    throw new IOException("Python 分片范围无效", error);
                }
            } else if (response.code() != 200) {
                throw new IOException("Python 运行时下载 HTTP " + response.code());
            }
            if (body.contentLength() >= 0 && body.contentLength() != length)
                throw new IOException("Python 运行时响应大小和清单不一致");
            InputStream stream = body.byteStream();
            if (offset == 0) {
                if (length < 4 || stream.read() != 'P' || stream.read() != 'K' || stream.read() != 3 || stream.read() != 4)
                    throw new IOException("Python 运行时响应不是 JAR");
                output.setLength(0);
                output.seek(0);
                output.writeInt(0x504b0304);
                length -= 4;
            } else {
                output.seek(offset);
            }
            byte[] buffer = new byte[16384];
            while (length > 0) {
                int count = stream.read(buffer, 0, (int) Math.min(buffer.length, length));
                if (count < 0) throw new IOException("Python 运行时传输提前结束");
                output.write(buffer, 0, count);
                length -= count;
                long elapsed = SystemClock.elapsedRealtime() - started;
                if (elapsed >= CHECK_PROGRESS_MS) {
                    long saved = output.getFilePointer();
                    if ((bytes - saved) * elapsed > (saved - offset) * Math.max(0L, timeoutMs - elapsed))
                        throw new InterruptedIOException("Python 运行时传输速度较低，切换下载线路");
                }
            }
        }
    }

    private static String sha256(File file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new FileInputStream(file)) {
                byte[] buffer = new byte[16384];
                for (int count; (count = in.read(buffer)) != -1;) digest.update(buffer, 0, count);
            }
            return ByteString.of(digest.digest()).hex();
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("无法校验插件 SHA-256", error);
        }
    }
}
