package xiao.bu.channel.files;

import java.io.Closeable;
import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Bounded IPv4 discovery on directly connected LANs. API-14 Java APIs only. */
public final class LanScanner implements Closeable {
    public interface Listener {
        void found(String address);
        default void skipped(String address) {}
        default void unavailable(String address) {}
        void progress(int completed, int total);
        void finished(boolean limited);
    }
    private final Set<Socket> sockets = Collections.synchronizedSet(new HashSet<Socket>());
    private final ExecutorService workers;
    private volatile boolean cancelled;
    public LanScanner(){this(16);}
    public LanScanner(int parallelism){workers=Executors.newFixedThreadPool(Math.max(1,Math.min(24,parallelism)));}

    public void start(final Listener listener) {
        start(Collections.<String>emptyList(), false, listener);
    }
    public void start(final List<String> recent, final boolean recentOnly, final Listener listener) {
        Thread coordinator = new Thread(() -> {
            LinkedHashSet<String> hosts = new LinkedHashSet<>(); boolean limited = false;
            try {
                Enumeration<NetworkInterface> networks = NetworkInterface.getNetworkInterfaces();
                while (networks != null && networks.hasMoreElements()) {
                    NetworkInterface network = networks.nextElement();
                    if (!network.isUp() || network.isLoopback()) continue;
                    for (InterfaceAddress iface : network.getInterfaceAddresses()) {
                        InetAddress address = iface.getAddress();
                        if (!(address instanceof Inet4Address) || address.isLoopbackAddress() || address.isLinkLocalAddress()) continue;
                        int prefix = iface.getNetworkPrefixLength();
                        if (prefix < 0 || prefix > 30) continue;
                        if (prefix < 24) limited = true;
                        for (String host : subnet(address.getAddress(), Math.max(24, prefix))) {
                            if (!host.equals(address.getHostAddress()) && hosts.size() < 1024) hosts.add(host);
                        }
                    }
                }
            } catch (SocketException ignored) {}
            List<String> targets = prioritize(hosts, recent, recentOnly);
            for (String saved : recent) {
                String endpoint = SmbHistory.endpoint(saved);
                if (!cancelled && !targets.contains(endpoint)) {
                    if (hosts.isEmpty()) listener.unavailable(endpoint);
                    else listener.skipped(endpoint);
                }
            }
            if (!cancelled) probe(targets, 445, 650, listener, limited,
                    prioritize(hosts, recent, true).size());
            else workers.shutdownNow();
        }, "files-lan-scan");
        coordinator.setDaemon(true); coordinator.start();
    }
    static List<String> subnet(byte[] address, int prefix) {
        if (address.length != 4 || prefix < 24 || prefix > 30) return Collections.emptyList();
        long ip = 0; for (byte value : address) ip = (ip << 8) | (value & 255);
        long mask = (0xffffffffL << (32 - prefix)) & 0xffffffffL, start = ip & mask, end = start | (~mask & 0xffffffffL);
        List<String> hosts = new ArrayList<>();
        for (long value = start + 1; value < end; value++) hosts.add(((value >> 24) & 255) + "." + ((value >> 16) & 255) + "." + ((value >> 8) & 255) + "." + (value & 255));
        return hosts;
    }
    // Only recheck literal IPs on a directly connected subnet. Don't resolve saved names
    // or contact an off-network server until the user explicitly selects it.
    static List<String> prioritize(Set<String> hosts, List<String> recent, boolean recentOnly) {
        Set<String> ordered = new LinkedHashSet<>();
        for (String address : recent) {
            try {
                java.net.URI uri = SmbAddress.parse(address);
                if (hosts.contains(uri.getHost()) || "127.0.0.1".equals(uri.getHost())) ordered.add(SmbHistory.endpoint(address));
            } catch (Exception ignored) {}
        }
        if (!recentOnly) {
            ordered.addAll(hosts);
            // Guest services can be forwarded while Windows blocks inbound 445.
            for (String host : hosts) ordered.add(host + ":1445");
        }
        return new ArrayList<>(ordered);
    }
    void probe(List<String> hosts, int port, int timeout, Listener listener, boolean limited) {
        probe(hosts, port, timeout, listener, limited, 0);
    }
    private void probe(List<String> hosts, int port, int timeout, Listener listener, boolean limited, int priorityCount) {
        AtomicInteger completed = new AtomicInteger(); CountDownLatch done = new CountDownLatch(hosts.size());
        try {
            int index = 0;
            for (String host : hosts) {
                if (cancelled) break;
                // Allow a TCP retransmission for known addresses on sleeping Wi-Fi chips.
                final int waitMs = index++ < priorityCount ? 1800 : timeout;
                workers.execute(() -> {
                    try (Socket socket = new Socket()) {
                        synchronized (sockets) { if (cancelled) return; sockets.add(socket); }
                        try {
                            int colon = host.indexOf(':');
                            String address = colon < 0 ? host : host.substring(0, colon);
                            int servicePort = colon < 0 ? port : Integer.parseInt(host.substring(colon + 1));
                            socket.connect(new InetSocketAddress(address, servicePort), waitMs);
                            if (!cancelled) listener.found(host);
                        } finally { sockets.remove(socket); }
                    } catch (IOException ignored) { if (!cancelled) listener.unavailable(host);
                    } finally { int count = completed.incrementAndGet(); if (!cancelled) listener.progress(count, hosts.size()); done.countDown(); }
                });
            }
            while (!cancelled && !done.await(200, TimeUnit.MILLISECONDS)) {}
            if (!cancelled) listener.finished(limited);
        } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        catch (RejectedExecutionException ignored) {}
        finally { workers.shutdownNow(); }
    }
    public void close() {
        cancelled = true;
        synchronized (sockets) { for (Socket socket : sockets) try { socket.close(); } catch (IOException ignored) {} }
        workers.shutdownNow();
    }
}
