package xiao.bu.channel.files;

import java.io.Closeable;
import java.io.InterruptedIOException;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import jcifs.smb.SmbAuthException;

/** A session is usable only after it has listed the requested directory. */
final class SmbConnection implements Closeable {
    final SmbSession session;
    final List<BrowserEntry> entries;
    final String address;

    private SmbConnection(String url, String domain, String user, String password) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        address = url;
        session = new SmbSession(url, domain, user, password);
        boolean ready = false;
        try {
            entries = session.list(session.root);
            Collections.sort(entries);
            ready = true;
        } finally {
            if (!ready) session.close();
        }
    }

    static SmbConnection open(String url, String domain, String user, String password) throws Exception {
        URI uri = SmbAddress.parse(url);
        if (!user.isEmpty()) return new SmbConnection(url, domain, user, password);
        String alternate = guestAlternate(uri);
        SmbConnection first;
        try {
            first = new SmbConnection(url, "", "", "");
        } catch (java.io.IOException failure) {
            if (alternate == null || Thread.currentThread().isInterrupted()) throw failure;
            try { return new SmbConnection(alternate, "", "", ""); }
            catch (java.io.IOException unavailable) {
                if (authDenied(unavailable)) throw unavailable;
                throw failure;
            }
        }
        if (alternate != null && "/".equals(uri.getPath()) && first.entries.isEmpty()) {
            try {
                SmbConnection fallback = new SmbConnection(alternate, "", "", "");
                first.close();
                return fallback;
            } catch (java.io.IOException ignored) { /* Keep the reachable, empty server. */ }
        }
        return first;
    }

    // Some LAN machines expose a guest share via port forwarding next to Windows SMB.
    // Only a selected LAN IP without a port may try it. Never forward account credentials.
    static String guestAlternate(URI uri) {
        String host = uri.getHost();
        if (uri.getPort() != -1 || !host.matches("(?:10\\.|192\\.168\\.|172\\.(?:1[6-9]|2[0-9]|3[01])\\.)[0-9.]+"))
            return null;
        return "smb://" + host + ":1445" + uri.getRawPath();
    }

    static boolean authDenied(Throwable failure) {
        for (Throwable e = failure; e != null; e = e.getCause()) {
            if (e instanceof SmbAuthException) return true;
        }
        return false;
    }

    static boolean offline(Throwable failure) {
        for (Throwable e = failure; e != null; e = e.getCause()) {
            if (e instanceof SmbAuthException) return false;
            if (e instanceof java.net.SocketException || e instanceof java.net.SocketTimeoutException
                    || e instanceof java.net.UnknownHostException) return true;
        }
        return false;
    }

    public void close() { session.close(); }
}
