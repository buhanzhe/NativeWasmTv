package xiao.bu.tv;

/** One live TS buffering event. A running HTTP socket can be feeding only audio. */
final class LiveTsRefill {
    private final long initialBytes;
    private long bestVideoMs = -1L;
    private long lastGrowthMs;
    private boolean warned;

    LiveTsRefill(long initialBytes) {
        this.initialBytes = initialBytes;
    }

    // Called by the existing 10 s watchdog, then every 5 s while bytes arrive.
    boolean stalled(long elapsedMs, long videoMs, long audioMs) {
        if (videoMs < 0L) return false;
        if (bestVideoMs < 0L || videoMs >= bestVideoMs + 200L) {
            bestVideoMs = videoMs;
            lastGrowthMs = elapsedMs;
        }
        // Allow normal A/V interleaving and a slow but growing video queue.
        // A few stray frames between corrupt PES packets are not a refill.
        return elapsedMs >= 10000L && ((videoMs <= 250L && audioMs >= 3000L)
                || elapsedMs - lastGrowthMs >= 10000L);
    }

    String rateWarning(long elapsedMs, long totalBytes, long videoBitrate) {
        if (warned || initialBytes < 0L || totalBytes <= initialBytes || videoBitrate <= 0L)
            return null;
        long bitrate = MediaBitrateEstimator.fromPayload(totalBytes - initialBytes,
                elapsedMs, 10000L, 1L, 1000000000L);
        if (bitrate <= 0L || bitrate >= videoBitrate * 0.7) return null;
        warned = true;
        return "4K 接收约 " + Math.round(bitrate / 1000000.0) + " Mbps，视频约 "
                + Math.round(videoBitrate / 1000000.0) + " Mbps，请检查网络或切换线路";
    }
}
