"""Check release transfer retries against deterministic HTTP response bodies."""
import os
from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
SDK = Path(os.environ.get("ANDROID_HOME", "D:/android/sdk")) / "platforms/android-34/android.jar"
JAVA = Path(os.environ["JAVA_HOME"]) / "bin" if "JAVA_HOME" in os.environ else None
CACHE = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"
OKIO = next(CACHE.glob("com.squareup.okio/okio/1.15.0/*/okio-1.15.0.jar"))

TRANSPORT = r"""
package xiao.bu.tv;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.*;
import okio.ByteString;

final class InstalledPlugins { static final int LIMIT = 32 * 1024 * 1024; }

final class GithubProxy {
    static final String SHORT = "https://short.test/plugin.jar";
    static final String WRONG = "https://wrong.test/plugin.jar";
    static final List<String> accepted = new ArrayList<>(), rejected = new ArrayList<>();
    static String[] candidates(String url) { return new String[]{SHORT, WRONG, SHORT, url}; }
    static void succeeded(String url) { accepted.add(url); }
    static void failed(String url) { rejected.add(url); }
}

final class AppLog {
    static void i(String tag, String message) { }
    static void w(String tag, String message) { }
    static void w(String tag, String message, Throwable error) { }
}

final class NetworkClient {
    static final Map<String, byte[]> responses = new HashMap<>();
    static final List<String> tried = new ArrayList<>();
    static final List<String> closed = new ArrayList<>();
    static final List<Integer> budgets = new ArrayList<>();
    static String contentsAccept;
    static String slowRoute;

    static HttpURLConnection openBounded(URL url, int timeout, boolean http1) {
        String address = url.toString();
        int limit = address.startsWith("https://raw.githubusercontent.com/") ? 32000 : 15000;
        if (!http1 || timeout <= 0 || timeout > limit) throw new AssertionError("Unbounded plugin transport");
        tried.add(address);
        budgets.add(timeout);
        byte[] data = responses.get(address);
        boolean slow = address.equals(slowRoute);
        return new HttpURLConnection(url) {
            public void connect() { }
            public boolean usingProxy() { return false; }
            public void disconnect() { closed.add(address); }
            public void setRequestProperty(String name, String value) {
                if (address.startsWith("https://api.github.com/") && "Accept".equals(name)) contentsAccept = value;
            }
            public int getResponseCode() { return data != null || slow ? 200 : 503; }
            public int getContentLength() { return -1; }
            public InputStream getInputStream() {
                if (!slow) return new ByteArrayInputStream(data);
                return new InputStream() {
                    public int read() throws IOException {
                        android.os.SystemClock.advance(timeout);
                        throw new SocketTimeoutException("Fixture mirror exhausted its request time");
                    }
                };
            }
        };
    }

    static void resetAttempts() {
        tried.clear();
        closed.clear();
        budgets.clear();
        contentsAccept = null;
        GithubProxy.accepted.clear();
        GithubProxy.rejected.clear();
    }
}

public final class ReleaseTransferCheck {
    public static void main(String[] args) throws Exception {
        File staging = new File(args[0]);
        String official = "https://github.com/buhanzhe/ntv-plugin/releases/download/v1.0.0/tvbox.jar";
        byte[] correct = {1, 2, 3, 4};
        String sha = ByteString.of(correct).sha256().hex();
        NetworkClient.responses.put(GithubProxy.SHORT, new byte[]{1, 2, 3});
        NetworkClient.responses.put(GithubProxy.WRONG, new byte[]{1, 2, 3, 5});
        NetworkClient.responses.put(official, correct);
        String[] routes = {GithubProxy.SHORT, GithubProxy.WRONG, official};
        RadioUiCatalog.downloadVerifiedRelease(routes, staging, correct.length, sha);
        List<String> expected = Arrays.asList(GithubProxy.SHORT, GithubProxy.WRONG, official);
        if (!NetworkClient.tried.equals(expected) || !NetworkClient.closed.equals(expected)
                || !GithubProxy.rejected.equals(expected.subList(0, 2))
                || !GithubProxy.accepted.equals(Collections.singletonList(official))
                || !Arrays.equals(correct, Files.readAllBytes(staging.toPath()))) {
            throw new AssertionError("Failed mirrors must leave the verified package and free their connections");
        }

        NetworkClient.resetAttempts();
        NetworkClient.responses.remove(official);
        try {
            RadioUiCatalog.downloadVerifiedRelease(routes, staging, correct.length, sha);
            throw new AssertionError("All invalid routes must fail the download");
        } catch (IOException expectedFailure) {
            if (!NetworkClient.tried.equals(expected) || !NetworkClient.closed.equals(expected)
                    || !GithubProxy.rejected.equals(expected) || !GithubProxy.accepted.isEmpty()) {
                throw new AssertionError("A rejected response must never mark its route as healthy");
            }
        }

        NetworkClient.resetAttempts();
        NetworkClient.slowRoute = GithubProxy.SHORT;
        byte[] large = new byte[1024 * 1024];
        Arrays.fill(large, (byte) 0xAB);
        NetworkClient.responses.put(GithubProxy.WRONG, large);
        RadioUiCatalog.downloadVerifiedRelease(routes, staging, large.length, ByteString.of(large).sha256().hex());
        List<String> failover = Arrays.asList(GithubProxy.SHORT, GithubProxy.WRONG);
        if (!NetworkClient.tried.equals(failover) || !NetworkClient.closed.equals(failover)
                || !NetworkClient.budgets.equals(Arrays.asList(15000, 15000))
                || !GithubProxy.rejected.equals(Collections.singletonList(GithubProxy.SHORT))
                || !GithubProxy.accepted.equals(Collections.singletonList(GithubProxy.WRONG))
                || !Arrays.equals(large, Files.readAllBytes(staging.toPath()))) {
            throw new AssertionError("A full timeout on the first mirror must leave a full attempt for the second");
        }
        System.out.println("PASS release transfers: short and corrupt responses, complete timeout failover, verified bytes and closed connections");

        String contents = "https://api.github.com/repos/buhanzhe/ntv-plugin/contents/plugins/tvbox/dist/tvbox.jar?ref=commit";
        String source = "https://raw.githubusercontent.com/buhanzhe/ntv-plugin/commit/plugins/tvbox/dist/tvbox.jar";
        NetworkClient.resetAttempts();
        NetworkClient.slowRoute = null;
        NetworkClient.responses.put(source, correct);
        RadioUiCatalog.downloadVerifiedRelease(new String[]{contents, source}, staging, correct.length, sha);
        if (!NetworkClient.tried.equals(Arrays.asList(contents, source))
                || !"application/vnd.github.raw+json".equals(NetworkClient.contentsAccept)
                || !Arrays.equals(correct, Files.readAllBytes(staging.toPath()))) {
            throw new AssertionError("Unaccelerated download must use both official repository routes when needed");
        }

        NetworkClient.resetAttempts();
        NetworkClient.responses.put(GithubProxy.SHORT, new byte[] {5, 4, 3, 2});
        NetworkClient.responses.put(GithubProxy.WRONG, correct);
        RadioUiCatalog.downloadVerifiedRelease(routes, staging, -1, sha);
        if (!NetworkClient.tried.equals(Arrays.asList(GithubProxy.SHORT, GithubProxy.WRONG))
                || !GithubProxy.rejected.equals(Collections.singletonList(GithubProxy.SHORT))
                || !GithubProxy.accepted.equals(Collections.singletonList(GithubProxy.WRONG))
                || !Arrays.equals(correct, Files.readAllBytes(staging.toPath()))) {
            throw new AssertionError("Pinned JARs must reject incorrect bytes even without a known size");
        }
        System.out.println("PASS exact repository backup and pinned JAR failover after a hash mismatch");
    }
}
"""


ROUTES = r"""
package xiao.bu.tv;

import java.util.Arrays;
import java.util.List;

public final class ReleaseRouteCheck {
    public static void main(String[] args) {
        String mirror = "https://mirror.test/";
        String asset = "https://github.com/buhanzhe/ntv-plugin/releases/download/v1.0.8/tvbox.jar";
        String missing = "https://github.com/buhanzhe/ntv-plugin/releases/latest/download/missing.json";
        GithubProxy.setBaseUrl(mirror);
        GithubProxy.failed(mirror + missing);
        List<String> ordinary = Arrays.asList(GithubProxy.candidates(asset));
        List<String> release = Arrays.asList(GithubProxy.candidates(asset, true));
        if (ordinary.contains(mirror + asset) || !release.get(0).equals(mirror + asset)
                || !release.containsAll(ordinary) || release.size() != ordinary.size() + 1) {
            throw new AssertionError("A failure on another resource must not exclude a release route");
        }
        GithubProxy.succeeded(GithubProxy.BACKUP_BASE_URL + missing);
        List<String> jars = Arrays.asList(GithubProxy.jarRoutes(asset));
        if (!jars.get(0).equals(mirror + asset) || !jars.get(jars.size() - 1).equals(asset)
                || new java.util.HashSet<>(jars).size() != jars.size()
                || !jars.equals(Arrays.asList(GithubProxy.jarRoutes(mirror + asset)))) {
            throw new AssertionError("JAR routes must use the selected mirror first and the original last, once each");
        }
        String other = "https://example.test/file-browser.jar";
        if (!Arrays.equals(GithubProxy.jarRoutes(other), new String[]{other}))
            throw new AssertionError("Non-GitHub URLs must not be sent to a mirror");
        GithubProxy.setEnabled(false);
        if (!Arrays.equals(GithubProxy.jarRoutes(mirror + asset), new String[]{asset}))
            throw new AssertionError("Disabling acceleration must bypass mirrors");
        System.out.println("PASS configured JAR mirror first, canonical URL last, disabled and non-GitHub bypass");
    }
}
"""


def tool(name):
    return str(JAVA / (name + (".exe" if os.name == "nt" else ""))) if JAVA else name


def main():
    with tempfile.TemporaryDirectory() as directory:
        workspace = Path(directory)
        java = workspace / "ReleaseTransferCheck.java"
        java.write_text(TRANSPORT, encoding="utf-8")
        clock = workspace / "SystemClock.java"
        clock.write_text("package android.os; public final class SystemClock {"
                         "private static long now;"
                         "public static long elapsedRealtime() { return now; }"
                         "public static void advance(long millis) { now += millis; }}",
                         encoding="utf-8")
        classpath = os.pathsep.join(map(str, (workspace, SDK, OKIO)))
        catalog = ROOT / "app/src/main/java/xiao/bu/tv/RadioUiCatalog.java"
        subprocess.run([tool("javac"), "-encoding", "UTF-8", "-cp", classpath, "-d", str(workspace),
                        str(clock), str(java), str(catalog)], check=True)
        subprocess.run([tool("java"), "-cp", classpath, "xiao.bu.tv.ReleaseTransferCheck",
                        str(workspace / "staging.jar")], check=True)
        routes = workspace / "ReleaseRouteCheck.java"
        routes.write_text(ROUTES, encoding="utf-8")
        route_classes = workspace / "routes"
        route_classes.mkdir()
        proxy = ROOT / "app/src/main/java/xiao/bu/tv/GithubProxy.java"
        subprocess.run([tool("javac"), "-encoding", "UTF-8", "-cp", str(SDK), "-d", str(route_classes),
                        str(proxy), str(routes)], check=True)
        subprocess.run([tool("java"), "-cp", os.pathsep.join(map(str, (route_classes, SDK))),
                        "xiao.bu.tv.ReleaseRouteCheck"], check=True)


if __name__ == "__main__":
    main()
