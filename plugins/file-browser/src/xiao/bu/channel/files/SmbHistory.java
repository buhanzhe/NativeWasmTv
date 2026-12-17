package xiao.bu.channel.files;

import java.net.URI;
import java.util.*;

/** Separate successful connections from discovery hints. Never store userinfo or URL parameters. */
final class SmbHistory {
    static final int LIMIT = 8;
    static final String DISCOVERED = "smb-discovered-v1";
    private static final int DISCOVERED_LIMIT = 32;
    private SmbHistory() {}

    // Only probe results belong here. Never mix them into successful logins or saved paths.
    static String discovered(String endpoint, String previous) {
        if (!endpoint.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?::1445)?")) return previous;
        StringBuilder result = new StringBuilder(endpoint);
        int count = 1;
        for (String item : previous.split("\n")) {
            if (item.isEmpty() || item.equals(endpoint)) continue;
            result.append('\n').append(item);
            if (++count >= DISCOVERED_LIMIT) break;
        }
        return result.toString();
    }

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
