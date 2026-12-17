package xiao.bu.channel.files;

import android.net.*;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.Socket;

/** API 23+ only. Keep Network references out of Dalvik-verified classes. */
final class ModernWifiLan extends WifiLan {
    private final Network network;

    private ModernWifiLan(ConnectivityManager cm, Network network, LinkAddress link) {
        super(cm, (Inet4Address) link.getAddress(), link.getPrefixLength());
        this.network = network;
    }

    static WifiLan activeNetwork(ConnectivityManager cm) {
        Network network = cm.getActiveNetwork();
        if (network == null) return null;
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null;
        LinkProperties properties = cm.getLinkProperties(network);
        if (properties != null) {
            for (LinkAddress link : properties.getLinkAddresses()) {
                if (usable(link.getAddress(), link.getPrefixLength())) return new ModernWifiLan(cm, network, link);
            }
        }
        return null;
    }

    @Override boolean sameRoute(WifiLan other) {
        return other instanceof ModernWifiLan && network.equals(((ModernWifiLan) other).network)
                && super.sameRoute(other);
    }

    @Override public boolean current() {
        try { return network.equals(manager.getActiveNetwork()); }
        catch (RuntimeException ignored) { return false; }
    }

    @Override public void bind(Socket socket) throws IOException {
        network.bindSocket(socket);
    }
}
