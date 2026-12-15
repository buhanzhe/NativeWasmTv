"""Keep playback and the other sampler responsive when an Android service blocks."""
from pathlib import Path
import subprocess
import tempfile

module = Path(__file__).resolve().parents[1] / 'app/src/main/java/xiao/bu/tv/PlaybackDeviceStatus.java'
fixtures = {
    'android/annotation/TargetApi.java': 'package android.annotation; public @interface TargetApi {int value();}',
    'android/os/Build.java': '''package android.os; public class Build {
        public static class VERSION {public static int SDK_INT=19;}
        public static class VERSION_CODES {public static final int JELLY_BEAN=16;}
    }''',
    'android/os/SystemClock.java': '''package android.os; public class SystemClock {
        public static volatile long now; public static long elapsedRealtime(){return now;}
    }''',
    'android/content/Context.java': '''package android.content;
        import android.app.ActivityManager; import android.net.ConnectivityManager;
        public class Context {
            public static final String ACTIVITY_SERVICE="memory",CONNECTIVITY_SERVICE="network";
            private final ActivityManager memory=new ActivityManager();
            public final ConnectivityManager network=new ConnectivityManager();
            public Context getApplicationContext(){return this;}
            public Object getSystemService(String service){return ACTIVITY_SERVICE.equals(service)?memory:network;}
        }''',
    'android/app/ActivityManager.java': '''package android.app; public class ActivityManager {
        public static class MemoryInfo {public long availMem,totalMem; public boolean lowMemory;}
        public void getMemoryInfo(MemoryInfo info){info.availMem=200L<<20;info.totalMem=512L<<20;}
    }''',
    'android/net/NetworkInfo.java': '''package android.net; public class NetworkInfo {
        public boolean isConnected(){return true;}
    }''',
    'android/net/ConnectivityManager.java': '''package android.net;
        import java.util.concurrent.Semaphore; import java.util.concurrent.atomic.AtomicInteger;
        public class ConnectivityManager {
            public final AtomicInteger calls=new AtomicInteger();
            public final Semaphore release=new Semaphore(0);
            public volatile NetworkInfo network;
            public NetworkInfo getActiveNetworkInfo(){
                calls.incrementAndGet();release.acquireUninterruptibly();return network;
            }
        }''',
    'xiao/bu/tv/Check.java': '''package xiao.bu.tv;
        import android.content.Context; import android.net.NetworkInfo; import android.os.SystemClock;
        public class Check {
            interface Condition {boolean met();}
            static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
            static void await(Condition condition,String reason)throws Exception{
                long end=System.nanoTime()+2_000_000_000L;
                while(!condition.met()&&System.nanoTime()<end)Thread.sleep(5);
                check(condition.met(),reason);
            }
            public static void main(String[] args)throws Exception{
                Context app=new Context();
                check(!PlaybackDeviceStatus.isNetworkDisconnected(app),"unknown network called offline");
                await(()->app.network.calls.get()==1,"no network query started");
                for(int i=0;i<200;i++)PlaybackDeviceStatus.isNetworkDisconnected(app);
                await(()->PlaybackDeviceStatus.memory(app)!=null,"network query blocked the memory sampler");
                check(PlaybackDeviceStatus.totalMemoryBytes()==(512L<<20),"missing software-decoder limit input");
                check(app.network.calls.get()==1,"queued duplicate queries during a Binder stall");
                app.network.release.release();
                await(()->PlaybackDeviceStatus.isNetworkDisconnected(app),"lost a confirmed offline state");
                SystemClock.now=2000L;
                check(PlaybackDeviceStatus.isNetworkDisconnected(app),"discarded a recent offline sample during refresh");
                await(()->app.network.calls.get()==2,"no refresh started");
                SystemClock.now=4000L;
                check(!PlaybackDeviceStatus.isNetworkDisconnected(app),"used an expired offline sample");
                app.network.network=new NetworkInfo();app.network.release.release();
                System.out.println("PASS blocked Binder isolation, network cache, stale sample and memory limit input");
            }
        }''',
}

with tempfile.TemporaryDirectory(prefix='ntv-playback-device-') as folder:
    work = Path(folder)
    for name, source in fixtures.items():
        target = work / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(source, encoding='utf-8')
    subprocess.run(['javac', '--release', '8', '-d', folder, str(module), *map(str, work.rglob('*.java'))], check=True)
    subprocess.run(['java', '-cp', folder, 'xiao.bu.tv.Check'], check=True, timeout=10)
