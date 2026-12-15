package xiao.bu.channel.bl;

import android.os.Build;
import com.google.android.exoplayer2.mediacodec.MediaCodecUtil;
import com.google.android.exoplayer2.util.MimeTypes;
import java.util.concurrent.atomic.AtomicBoolean;

/** Prime ExoPlayer's decoder capability cache while the KitKat plugin page is opening. */
public final class DashCodecWarmup {
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private DashCodecWarmup() { }

    public static void start() {
        if (Build.VERSION.SDK_INT != 19 || !STARTED.compareAndSet(false, true)) return;
        Thread worker = new Thread(() -> {
            try {
                MediaCodecUtil.warmDecoderInfoCache(MimeTypes.VIDEO_H264, false, false);
                MediaCodecUtil.warmDecoderInfoCache(MimeTypes.AUDIO_AAC, false, false);
                MediaCodecUtil.warmDecoderInfoCache(MimeTypes.AUDIO_RAW, false, false);
            } catch (RuntimeException | LinkageError error) {
                android.util.Log.w("DashCodecWarmup", "Unable to query the codec cache", error);
            }
        }, "dash-codec-warmup");
        worker.setPriority(Thread.NORM_PRIORITY - 1);
        worker.start();
    }
}
