package xiao.bu.tv;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import java.io.Closeable;
import java.io.IOException;

/** Short bounded jitter queue. A slow device must not turn live singing into replay. */
final class VoiceOutput implements Closeable {
    static final int RATE = 48000, BYTES = RATE / 100 * 2;
    private static final int CAPACITY = 3;
    private final byte[][] frames = new byte[CAPACITY][BYTES];
    private final AudioTrack track;
    private int head, count;
    private boolean closed;
    private volatile boolean failed;
    private int bestOffset;
    private boolean calibrated;
    private int dropped;

    VoiceOutput() throws IOException {
        int minimum = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new IOException("设备不支持 48 kHz 话筒输出");
        int size = Math.max(minimum, BYTES * 2);
        track = Build.VERSION.SDK_INT >= 26 ? Modern.open(size)
                : new AudioTrack(AudioManager.STREAM_MUSIC, RATE, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, size, AudioTrack.MODE_STREAM);
        try {
            if (track.getState() != AudioTrack.STATE_INITIALIZED) throw new IllegalStateException();
            track.play();
            new Thread(this::render, "voice-pcm").start();
        } catch (RuntimeException e) {
            track.release();
            throw new IOException("无法打开电视音频输出", e);
        }
    }

    private static class Modern {
        static AudioTrack open(int size) {
            return new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(size).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
        }
    }

    synchronized void offer(byte[] packet) throws IOException {
        if (failed || closed) throw new IOException("电视音频输出已停止");
        int sent = (packet[0] & 255) | ((packet[1] & 255) << 8)
                | ((packet[2] & 255) << 16) | (packet[3] << 24);
        int offset = (int)SystemClock.elapsedRealtime() - sent;
        if (!calibrated || offset - bestOffset < 0) { bestOffset = offset; calibrated = true; }
        if (offset - bestOffset > 70) { dropped++; return; }
        if (count == CAPACITY) { head = (head + 1) % CAPACITY; count--; dropped++; }
        System.arraycopy(packet, 4, frames[(head + count) % CAPACITY], 0, BYTES);
        count++;
        notifyAll();
    }

    synchronized int dropped() { return dropped; }

    private void render() {
        byte[] block = new byte[BYTES];
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            while (true) {
                synchronized (this) {
                    while (!closed && count == 0) wait();
                    if (closed) return;
                    byte[] old = block;
                    block = frames[head];
                    frames[head] = old;
                    head = (head + 1) % CAPACITY;
                    count--;
                }
                for (int written = 0; written < BYTES;) {
                    int n = track.write(block, written, BYTES - written);
                    if (n <= 0) { failed = true; return; }
                    written += n;
                }
            }
        } catch (InterruptedException | RuntimeException error) {
            failed = true;
        } finally {
            try { track.pause(); track.flush(); } catch (RuntimeException ignored) { }
            track.release();
        }
    }

    @Override public synchronized void close() {
        closed = true;
        count = 0;
        notifyAll();
    }
}
