package xiao.bu.channel.files;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import java.io.IOException;
import java.net.*;

/** Only the active Wi-Fi IPv4 route may be used for automatic discovery. */
class WifiLan implements LanScanner.Route {
    final ConnectivityManager manager;
    final Inet4Address address;
    final int prefix;

    WifiLan(ConnectivityManager manager, Inet4Address address, int prefix) {
        this.manager = manager;
        this.address = address;
        this.prefix = prefix;
    }

    static WifiLan active(Context context) {
        try {
            Context app = context.getApplicationContext();
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return null;
            if (Build.VERSION.SDK_INT >= 23) return ModernWifiLan.activeNetwork(cm);
            if (!connected(cm)) return null;
            WifiManager wifi = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            WifiInfo info = wifi == null ? null : wifi.getConnectionInfo();
            int ip = info == null ? 0 : info.getIpAddress();
            if (ip == 0) return null;
            InetAddress local = InetAddress.getByAddress(new byte[]{
                    (byte) ip, (byte) (ip >> 8), (byte) (ip >> 16), (byte) (ip >> 24)});
            NetworkInterface iface = NetworkInterface.getByInetAddress(local);
            if (iface == null || !iface.isUp() || iface.isLoopback()) return null;
            for (InterfaceAddress link : iface.getInterfaceAddresses()) {
                if (local.equals(link.getAddress()) && usable(local, link.getNetworkPrefixLength()))
                    return new WifiLan(cm, (Inet4Address) local, link.getNetworkPrefixLength());
            }
        } catch (IOException | RuntimeException ignored) {
            // Missing permission or a network transition must never enable a fallback scan.
        }
        return null;
    }

    static boolean usable(InetAddress ip, int prefix) {
        return ip instanceof Inet4Address && !ip.isAnyLocalAddress() && !ip.isLoopbackAddress()
                && !ip.isLinkLocalAddress() && !ip.isMulticastAddress() && prefix > 0 && prefix <= 30;
    }

    private static boolean connected(ConnectivityManager cm) {
        NetworkInfo info = cm.getActiveNetworkInfo();
        return info != null && info.isConnected() && info.getType() == ConnectivityManager.TYPE_WIFI;
    }

    boolean sameRoute(WifiLan other) {
        return other != null && address.equals(other.address) && prefix == other.prefix;
    }

    public boolean current() {
        try { return connected(manager); } catch (RuntimeException ignored) { return false; }
    }

    public void bind(Socket socket) throws IOException {
        // Pre-Marshmallow devices have no active Network handle. Pin the source address.
        socket.bind(new InetSocketAddress(address, 0));
    }
}
