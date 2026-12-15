"""Keep a blocked native decoder lookup away from the playback UI."""
import os
import subprocess
import tempfile
from pathlib import Path

root = Path(__file__).resolve().parents[1]
production = root / 'app/src/main/java/xiao/bu/tv/IjkStreamMetrics.java'
files = {
    'android/os/Build.java': '''package android.os;
public class Build { public static class VERSION { public static int SDK_INT = 19; } }''',
    'android/os/SystemClock.java': '''package android.os;
public class SystemClock { public static long elapsedRealtime() { return System.nanoTime() / 1000000L; } }''',
    'tv/danmaku/ijk/media/player/IMediaPlayer.java': '''package tv.danmaku.ijk.media.player;
public interface IMediaPlayer { }''',
    'tv/danmaku/ijk/media/player/IjkMediaPlayer.java': '''package tv.danmaku.ijk.media.player;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
public class IjkMediaPlayer implements IMediaPlayer {
    public static final int FFP_PROPV_DECODER_MEDIACODEC = 2;
    public static Thread ui;
    public final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    public final AtomicInteger queries = new AtomicInteger();
    private final String name;
    public IjkMediaPlayer(String name) { this.name = name; }
    private String _getVideoCodecInfo() throws InterruptedException {
        if (Thread.currentThread() == ui) throw new AssertionError("JNI getter on UI");
        queries.incrementAndGet();
        entered.countDown();
        if (!release.await(3, TimeUnit.SECONDS)) throw new AssertionError("unreleased JNI getter");
        return "mediacodec, " + name;
    }
    public int getVideoDecoder() { return 2; }
    public boolean isPlaying() { return true; }
    public float getVideoOutputFramesPerSecond() { return 30f; }
    public float getVideoDecodeFramesPerSecond() { return 30f; }
}''',
    'xiao/bu/tv/VideoStreamDescription.java': '''package xiao.bu.tv;
class VideoStreamDescription {
    static final VideoStreamDescription UNKNOWN = new VideoStreamDescription(0L);
    final String scanType = "unknown";
    VideoStreamDescription(long value) { }
}''',
    'xiao/bu/tv/NativeHdrOutput.java': '''package xiao.bu.tv;
class NativeHdrOutput { static float renderedFrameRate() { return Float.NaN; } }''',
    'xiao/bu/tv/Check.java': '''package xiao.bu.tv;
import java.util.concurrent.TimeUnit;
import tv.danmaku.ijk.media.player.IjkMediaPlayer;
public class Check {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        IjkMediaPlayer.ui = Thread.currentThread();
        IjkMediaPlayer old = new IjkMediaPlayer("OMX.old");
        IjkMediaPlayer active = new IjkMediaPlayer("OMX.active");
        check("未知".equals(IjkStreamMetrics.videoDecoderName(old)), "initial sample did not return immediately");
        check(old.entered.await(2, TimeUnit.SECONDS), "worker did not enter first lookup");
        for (int n = 0; n < 100; n++)
            check("未知".equals(IjkStreamMetrics.videoDecoderName(active)), "lookup leaked another player's name");
        check(old.queries.get() == 1 && active.queries.get() == 0, "lookups queued while JNI was blocked");
        old.release.countDown();
        active.release.countDown();
        String name;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        do {
            name = IjkStreamMetrics.videoDecoderName(active);
            check(!"OMX.old".equals(name), "late result from replaced player");
            if ("OMX.active".equals(name)) break;
            Thread.sleep(5L);
        } while (System.nanoTime() < deadline);
        check("OMX.active".equals(name), "active decoder name not published");
        for (int n = 0; n < 100; n++)
            check("OMX.active".equals(IjkStreamMetrics.videoDecoderName(active)), "decoder name not cached");
        check(active.queries.get() == 1, "cached name did not bound native polling");
    }
}''',
}

with tempfile.TemporaryDirectory() as directory:
    output = Path(directory)
    for name, source in files.items():
        target = output / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(source, encoding='utf-8')
    jdk = Path(os.environ.get('JAVA_HOME', r'C:/Users/Administrator/.jdks/jbr-17.0.14')) / 'bin'
    subprocess.run([str(jdk / 'javac'), '-encoding', 'UTF-8', '-d', directory, str(production),
                    *(str(output / name) for name in files)], check=True)
    subprocess.run([str(jdk / 'java'), '-cp', directory, 'xiao.bu.tv.Check'], check=True, timeout=8)
print('PASS blocked native lookup, one lookup in flight, replaced-player isolation, and cached decoder name')
