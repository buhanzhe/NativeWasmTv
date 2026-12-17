package xiao.bu.channel.files;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Exercises real HTTP sockets, byte ranges and (optionally) an authenticated SMB2 server. */
public final class TransportTest {
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static void checkProbe(int port, boolean online) {
        String endpoint = "127.0.0.1:" + port;
        List<String> results = new ArrayList<>();
        try (LanScanner scan = new LanScanner()) {
            scan.probe(Collections.singletonList(endpoint),445,500,new LanScanner.Listener(){
                public void found(String address){results.add("online " + address);}
                public void unavailable(String address){results.add("offline " + address);}
                public void progress(int a,int b){} public void finished(boolean limited){}
            }, false, 0, new LanScanner.Route() {
                public boolean current() { return true; }
                public void bind(Socket socket) throws IOException {
                    socket.bind(new InetSocketAddress("127.0.0.1", 0));
                }
            });
        }
        check(results.equals(Collections.singletonList((online ? "online " : "offline ") + endpoint)), "recent status " + results);
    }
    static byte[] request(String url, String method, String range) throws Exception {
        URL u = new URL(url);
        try (Socket socket = new Socket(u.getHost(), u.getPort())) {
            socket.setSoTimeout(15000);
            socket.getOutputStream().write((method + " " + u.getPath() + " HTTP/1.1\r\nHost: localhost\r\n" +
                    (range == null ? "" : "Range: " + range + "\r\n") + "\r\n").getBytes("US-ASCII"));
            ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] b = new byte[4096]; int n;
            while ((n = socket.getInputStream().read(b)) != -1) out.write(b, 0, n);
            return out.toByteArray();
        }
    }
    static byte[] body(byte[] response) throws Exception {
        String s = new String(response, "ISO-8859-1"); return Arrays.copyOfRange(response, s.indexOf("\r\n\r\n") + 4, response.length);
    }
    static void status(byte[] response, int code) throws Exception {
        check(new String(response, "ISO-8859-1").startsWith("HTTP/1.1 " + code), "HTTP " + code);
    }
    public static void main(String[] args) throws Exception {
        byte[] data = new byte[256 * 1024]; for (int i = 0; i < data.length; i++) data[i] = (byte)i;
        AtomicInteger reads = new AtomicInteger(), closed = new AtomicInteger();
        MediaProxy.Source source = () -> new MediaProxy.Reader() {
            int offset;
            public long length() { return data.length; }
            public void seek(long value) { offset = (int)value; }
            public int read(byte[] b, int count) { int n = Math.min(count, data.length - offset); System.arraycopy(data, offset, b, 0, n); offset += n; reads.addAndGet(n); return n; }
            public void close() { closed.incrementAndGet(); }
        };
        String url;
        try (MediaProxy proxy = new MediaProxy(source)) {
            url = proxy.url();
            byte[] response = request(url, "GET", "bytes=1024-2047"); status(response, 206);
            check(Arrays.equals(body(response), Arrays.copyOfRange(data, 1024, 2048)), "seek range payload");
            check(reads.get() == 1024, "stream reads requested bytes only, no full download");
            response = request(url, "HEAD", null); status(response, 200); check(body(response).length == 0, "HEAD empty");
            check(reads.get() == 1024, "HEAD never reads payload");
            response = request(url, "GET", "bytes=-128"); status(response, 206); check(body(response).length == 128, "suffix range");
            response = request(url, "GET", "bytes=262140-"); status(response, 206); check(body(response).length == 4, "open range");
            for (String invalid : new String[]{"bytes=999999-", "bytes=-0", "bytes=8-3", "bytes=0-1,3-4", "bytes=-", "bytes=99999999999999999999999-"}) status(request(url, "GET", invalid), 416);
            status(request(url + "wrong", "GET", null), 404);
            status(request(url, "POST", null), 405);
            response = request(url, "GET", null); status(response, 200); check(Arrays.equals(body(response), data), "full stream");
        }
        try { request(url, "GET", null); throw new AssertionError("port still open"); } catch (ConnectException expected) {}
        check(closed.get() == 11, "all source handles closed: " + closed.get());
        check(BrowserEntry.video("电影.MKV") && !BrowserEntry.video("movie.mp4.txt"), "video filter");
        String first = "smb://192.168.1.9/old/", custom = "smb://192.168.1.9:1445/Downloads/";
        String changed = "smb://192.168.1.9:445/new/";
        String history = SmbHistory.encode(custom, SmbHistory.encode(first, ""));
        List<String> recent = SmbHistory.recent(changed, history + "\n" + "smb://user:secret@host/");
        check(recent.equals(Arrays.asList(changed, custom)), "history deduplicates host/port and drops userinfo");
        Set<String> hosts = new LinkedHashSet<>(Arrays.asList("192.168.1.2", "192.168.1.9"));
        recent.add("smb://192.168.2.1/");
        check(LanScanner.prioritize(hosts, recent, "", false).equals(Arrays.asList("192.168.1.9", "192.168.1.9:1445", "192.168.1.2", "192.168.1.2:1445")),
                "recheck recent LAN endpoints first without probing remote networks");
        check(LanScanner.prioritize(hosts, recent, "", true).equals(Arrays.asList("192.168.1.9", "192.168.1.9:1445")),
                "periodic checks only touch recent local endpoints");
        String seen = SmbHistory.discovered("192.168.1.2:1445", "");
        seen = SmbHistory.discovered("192.168.1.2:1445", seen);
        check(seen.equals("192.168.1.2:1445"), "deduplicate unconnected services");
        check(SmbHistory.discovered("user:pass@host", seen).equals(seen), "no credentials in discovery history");
        seen += "\n192.168.2.1\n192.168.1.2:8888\nlocalhost\n127.0.0.1";
        recent.add("smb://127.0.0.1:1445/");
        check(LanScanner.prioritize(hosts, recent, seen, false).equals(Arrays.asList(
                "192.168.1.9", "192.168.1.9:1445", "192.168.1.2:1445", "192.168.1.2")),
                "recent, then discovered, then the remaining Wi-Fi subnet");
        check(LanScanner.prioritize(hosts, recent, seen, true).equals(Arrays.asList("192.168.1.9", "192.168.1.9:1445")),
                "no timer probes for merely discovered services");
        check(LanScanner.prioritize(Collections.<String>emptySet(), recent, seen, false).isEmpty(),
                "no local targets without Wi-Fi, even for saved loopback endpoints");
        seen = "";
        for (int i = 1; i <= 50; i++) seen = SmbHistory.discovered("192.168.1." + i, seen);
        check(seen.split("\n").length == 32 && seen.startsWith("192.168.1.50\n"), "bounded discovery history");
        AtomicInteger binds = new AtomicInteger(), changes = new AtomicInteger();
        try (LanScanner scan = new LanScanner(1)) {
            scan.probe(Arrays.asList("127.0.0.1", "127.0.0.1"), 445, 100, new LanScanner.Listener() {
                public void networkChanged() { changes.incrementAndGet(); }
                public void found(String s) { throw new AssertionError("non-Wi-Fi probe"); }
                public void progress(int a, int b) {}
                public void finished(boolean limited) { throw new AssertionError("reported success after network loss"); }
            }, false, 0, new LanScanner.Route() {
                public boolean current() { return false; }
                public void bind(Socket socket) { binds.incrementAndGet(); }
            });
        }
        check(changes.get() == 1 && binds.get() == 0, "cancel before socket bind when Wi-Fi is lost");
        System.out.println("PASS Wi-Fi scope / discovery priority / disconnected route cancellation");
        check(SmbConnection.offline(new IOException(new java.net.ConnectException()))
                && !SmbConnection.offline(new IllegalArgumentException()), "distinguish unreachable and invalid address");
        for (int i = 1; i < 20; i++) history = SmbHistory.encode("smb://10.0.0." + i + "/", history);
        check(SmbHistory.recent("", history).size() == 8 && history.startsWith("smb://10.0.0.19/"), "bounded MRU");
        check(custom.equals(SmbConnection.guestAlternate(SmbAddress.parse("smb://192.168.1.9/Downloads/")))
                && SmbConnection.guestAlternate(SmbAddress.parse(changed)) == null
                && SmbConnection.guestAlternate(SmbAddress.parse("smb://example.org/")) == null,
                "forwarded guest service is LAN-only and never overrides explicit ports");
        List<String> subnet = LanScanner.subnet(new byte[]{(byte)192,(byte)168,2,12},24);
        check(subnet.size()==254 && subnet.get(0).equals("192.168.2.1") && subnet.get(253).equals("192.168.2.254"),"LAN subnet bounds");
        InetAddress local = InetAddress.getByName("127.0.0.1");
        int port;
        try (ServerSocket service = new ServerSocket(0,1,local)) {
            port = service.getLocalPort();
            checkProbe(port, true);
        }
        checkProbe(port, false);
        try (ServerSocket service = new ServerSocket(port,1,local)) { checkProbe(port, true); }
        System.out.println("PASS recent endpoint online / offline / recovery");
        for (String bad : new String[]{"http://server/share/", "smb://user:secret@server/share/", "smb://server/share/?password=x"}) {
            try { new SmbSession(bad, "", "", ""); throw new AssertionError("bad SMB URL accepted"); } catch (IllegalArgumentException expected) {}
        }
        if (args.length > 0) {
            boolean guest = args.length > 1;
            if (!guest) {
                try (SmbConnection ignored = SmbConnection.open(args[0], "", "", "")) {
                    throw new AssertionError("protected service accepted guest");
                } catch (IOException denied) { /* Some SMB servers close guest negotiation without a status. */ }
            }
            try (SmbConnection connection = SmbConnection.open(args[0], "", guest ? "" : "viewer", guest ? "" : "test-password")) {
                SmbSession session = connection.session;
                List<BrowserEntry> files = connection.entries;
                BrowserEntry movie = null;
                for (BrowserEntry file : files) if (file.name.equals("电影 sample.mp4")) movie = file;
                check(movie != null, "SMB Unicode and space file listing");
                try (MediaProxy proxy = new MediaProxy(session.source(movie.location))) {
                    byte[] response = request(proxy.url(), "GET", "bytes=4096-8191"); status(response, 206);
                    check(Arrays.equals(body(response), Arrays.copyOfRange(data, 4096, 8192)), "authenticated SMB2 seek payload");
                }
            }
            System.out.println("PASS " + (guest ? "password-free" : "authenticated") + " SMB2 list / Unicode / seek / stream / close");
        }
        System.out.println("PASS HTTP range / HEAD / invalid ranges / token / method / bounded reads / cleanup");
    }
}
