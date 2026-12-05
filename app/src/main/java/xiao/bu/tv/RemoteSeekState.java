package xiao.bu.tv;

/** One tap seeks five seconds; a held key previews a target until release. */
final class RemoteSeekState {
    private static final long TAP_MS = 5000L;
    private final long holdDelay;
    private long duration, anchor, started;
    private int direction;

    RemoteSeekState(long holdDelay) { this.holdDelay = Math.max(1, holdDelay); }
    boolean active() { return direction != 0; }
    int direction() { return direction; }
    boolean matches(int direction, long downTime) {
        return this.direction == direction && started == downTime;
    }
    boolean heldAt(long now) { return active() && now >= started && now - started >= holdDelay; }
    void begin(int direction, long position, long duration, long now) {
        cancel();
        if (duration <= 0 || direction != -1 && direction != 1) return;
        this.direction = direction; this.duration = duration;
        anchor = clamp(position); started = now;
    }
    long preview(long now) {
        if (!heldAt(now)) return -1;
        long elapsed = Math.min(86400000L, now - started - holdDelay);
        long distance = TAP_MS
                + Math.min(elapsed, 1500L) * 15L
                + Math.min(Math.max(0L, elapsed - 1500L), 2500L) * 35L
                + Math.max(0L, elapsed - 4000L) * 60L;
        return offset(anchor, distance);
    }
    long finish(long now, long position, boolean cancelled) {
        if (!active()) return -1;
        long value = cancelled ? -1L : heldAt(now) ? preview(now) : offset(clamp(position), TAP_MS);
        cancel(); return value;
    }
    void cancel() { direction = 0; }
    private long offset(long position, long distance) {
        return direction < 0 ? Math.max(0, position - distance)
                : distance >= duration - 1 - position ? duration - 1 : position + distance;
    }
    private long clamp(long value) { return Math.max(0, Math.min(duration - 1, value)); }
}
