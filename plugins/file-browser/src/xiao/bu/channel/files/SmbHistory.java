package xiao.bu.channel.files;

import java.net.URI;
import java.util.*;

/** Most recent successful location per server and port. Never store userinfo or URL parameters. */
final class SmbHistory {
    static final int LIMIT = 8;
    private SmbHistory() {}

    static List<String> recent(String latest, String history) {
        Map<String, String> recent = new LinkedHashMap<>();
        add(recent, latest);
        for (String address : history.split("\n")) {
            if (recent.size() == LIMIT) break;
            add(recent, address);
        }
        return new ArrayList<>(recent.values());
    }

    private static void add(Map<String, String> recent, String address) {
        if (address == null || address.isEmpty()) return;
        try {
            String server = SmbAddress.server(address);
            if (!recent.containsKey(server)) recent.put(server, address);
        } catch (Exception invalid) { /* Ignore obsolete or malformed preferences. */ }
    }

    static String encode(String address, String history) {
        StringBuilder result = new StringBuilder();
        for (String item : recent(address, history)) {
            if (result.length() > 0) result.append('\n');
            result.append(item);
        }
        return result.toString();
    }

    static String endpoint(String address) {
        try {
            URI uri = SmbAddress.parse(address);
            return uri.getPort() == 445 ? uri.getHost() : uri.getRawAuthority();
        } catch (Exception invalid) { return ""; }
    }
}
