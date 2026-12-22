package xiao.bu.tv;

import android.util.Base64;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLSocket;

/** A single same-origin LAN microphone. Only small, masked, complete frames are accepted. */
final class VoiceSocket implements Closeable {
    private final AtomicReference<Socket> active = new AtomicReference<>();
    private volatile boolean stopped;

    static boolean sameOrigin(Socket socket, String host, String origin) {
        if (host == null || origin == null) return false;
        String scheme = socket instanceof SSLSocket ? "https://" : "http://";
        if (!origin.equalsIgnoreCase(scheme + host)) return false;
        try {
            URI uri = URI.create(origin);
            String name = uri.getHost();
            if (name == null || uri.getUserInfo() != null || !uri.getRawPath().isEmpty()
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) return false;
            if (socket.getLocalAddress().isLoopbackAddress())
                return "localhost".equalsIgnoreCase(name) || "127.0.0.1".equals(name) || "[::1]".equals(name);
            return uri.getPort() == socket.getLocalPort()
                    && (name.matches("[0-9.]+") || name.matches("\\[[0-9a-fA-F.:]+\\]"))
                    && java.net.InetAddress.getByName(name).equals(socket.getLocalAddress());
        } catch (Exception invalid) { return false; }
    }

    void serve(Socket socket, InputStream raw, String key, LocalControlServer.Listener listener)
            throws Exception {
        if (key == null || !key.matches("[a-zA-Z0-9+/]{22}=="))
            throw new ControlRequestException(400, "无效的话筒连接");
        if (!active.compareAndSet(null, socket))
            throw new ControlRequestException(409, "已有话筒正在使用");
        try {
            if (stopped) return;
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(4000);
            String accept = Base64.encodeToString(MessageDigest.getInstance("SHA-1").digest(
                    (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes("US-ASCII")), Base64.NO_WRAP);
            OutputStream out = socket.getOutputStream();
            out.write(("HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n"
                    + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes("US-ASCII"));
            out.flush();
            try (Closeable lease = listener.holdVoiceNetwork(); VoiceOutput audio = new VoiceOutput()) {
                text(out, "ready");
                DataInputStream in = new DataInputStream(raw);
                byte[] mask = new byte[4], data = new byte[VoiceOutput.BYTES + 4];
                while (!stopped) {
                    int opcode = in.readUnsignedByte(), size = in.readUnsignedByte();
                    if ((opcode & 240) != 128 || (size & 128) == 0) break;
                    opcode &= 15;
                    size &= 127;
                    if (size == 127 || (opcode != 2 && size > 125)) break;
                    if (size == 126) size = in.readUnsignedShort();
                    if (opcode == 2 && size != data.length) break;
                    in.readFully(mask);
                    in.readFully(data, 0, size);
                    for (int i = 0; i < size; i++) data[i] ^= mask[i & 3];
                    if (opcode == 2) {
                        audio.offer(data);
                    } else if (opcode == 1) {
                        String message = new String(data, 0, size, "US-ASCII");
                        if ("ping".equals(message)) {
                            text(out, "pong " + audio.dropped() + " " + listener.karaoke(-1));
                        } else if ("vocal:1".equals(message) || "vocal:0".equals(message)) {
                            text(out, "vocal " + listener.karaoke(message.endsWith("1") ? 1 : 0));
                        } else break;
                    } else if (opcode == 9) {
                        frame(out, 10, data, size);
                    } else if (opcode == 8) {
                        frame(out, 8, data, 0);
                        return;
                    } else if (opcode != 10) break;
                }
                frame(out, 8, new byte[]{3, (byte)234}, 2);
            } catch (Exception error) {
                if (!(error instanceof java.io.EOFException) && !stopped) {
                    AppLog.w("Voice", "Microphone stopped", error);
                    try { text(out, "error"); } catch (IOException ignored) { }
                }
            }
        } finally {
            try { listener.karaoke(0); }
            finally { active.compareAndSet(socket, null); }
        }
    }

    private static void text(OutputStream out, String message) throws IOException {
        byte[] data = message.getBytes("US-ASCII");
        frame(out, 1, data, data.length);
    }

    private static void frame(OutputStream out, int opcode, byte[] data, int size) throws IOException {
        byte[] packet = new byte[size + 2];
        packet[0] = (byte)(128 | opcode);
        packet[1] = (byte)size;
        System.arraycopy(data, 0, packet, 2, size);
        out.write(packet);
        out.flush();
    }

    @Override public void close() {
        stopped = true;
        Socket socket = active.get();
        if (socket != null) try { socket.close(); } catch (IOException ignored) { }
    }
}
