package xiao.bu.channel.bl;

import com.google.android.exoplayer2.decoder.DecoderCounters;

/** Samples decoder counters on the player's existing UI tick. */
public final class BlFrameStats {
    private DecoderCounters decoder;
    private long sampledAt;
    private int renderedAtSample, droppedAtSample;
    private int rendered, dropped;
    private float fps;

    public boolean sample(DecoderCounters current, long now) {
        if (current == null) {
            reset();
            return false;
        }
        boolean sameDecoder = current == decoder;
        long interval = now - sampledAt;
        if (sameDecoder && interval < 1000L) return false;
        current.ensureUpdated();
        rendered = sameDecoder ? Math.max(0, current.renderedOutputBufferCount - renderedAtSample) : 0;
        dropped = sameDecoder ? Math.max(0, current.droppedBufferCount - droppedAtSample) : 0;
        fps = sameDecoder ? rendered * 1000f / interval : 0f;
        decoder = current;
        sampledAt = now;
        renderedAtSample = current.renderedOutputBufferCount;
        droppedAtSample = current.droppedBufferCount;
        return sameDecoder;
    }

    public float outputFps() { return fps; }
    public int droppedFrames() { return droppedAtSample; }

    boolean droppingFrames() {
        return dropped >= 4 && dropped * 4 >= rendered;
    }

    public void reset() {
        decoder = null;
        fps = 0;
        rendered = dropped = 0;
    }
}
