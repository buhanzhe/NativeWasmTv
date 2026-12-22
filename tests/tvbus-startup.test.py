"""Exercise the production channel worker and callbacks with a delayed JNI bridge."""
from pathlib import Path
import os
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
src = root / 'app/src/main/java'
plugin = (src / 'xiao/bu/tv/TvbusPlugin.java').read_text(encoding='utf-8')
cache = Path.home() / '.gradle/caches/modules-2/files-2.1/org.json/json'
jar = next(p for p in cache.rglob('json-*.jar') if not p.name.endswith(('-sources.jar', '-javadoc.jar')))


def section(start, end):
    left = plugin.index(start)
    return plugin[left:plugin.index(end, left)]


code = r'''
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.JSONObject;
import com.tvbus.engine.*;
public class StartupCheck {
    static class Context {}
    static class AppLog {
        static void i(String t,String m){}
        static void e(String t,String m,Throwable e){}
        static void w(String t,String m,Throwable e){}
    }
    static class Handler {
        void post(Runnable r){r.run();}
        void postDelayed(Runnable r,int ms){}
        void removeCallbacksAndMessages(Object token){}
    }
    static class TvbusBundle {
        static class Installed {JSONObject defaults;String digest,origin;}
        static Installed installed(Context context){return null;}
    }
    static class TvbusAddress {
        static class Route {}
        static Route route(String url,String b){return new Route();}
        static boolean matches(String url){return true;}
    }
    static class TvbusLiveConfig {
        static JSONObject runtimeCore(JSONObject o){return new JSONObject(o.toString());}
        static String online(String s){return s;}
        static String hash(String s){return "1234567890123456";}
        static String canonical(JSONObject o){return o.toString();}
    }
    static class TvbusAuthReply {
        TvbusAuthReply(String s){}
        String url(){return "";}
        void close(){}
    }
    static class TvbusBroker {
        TvbusBroker(TvbusAddress.Route r){}
        String address(){return "sop://127.0.0.1:1234/42";}
        String failureDetail(){return "HTTP 403";}
        void close(){}
    }
    static class android {static class os {static class SystemClock {
        static long elapsedRealtime(){return System.nanoTime()/1000000;}
    }}}
    final Context context=new Context();
    final String TAG="Test";
    final Handler main=new Handler();
    final ExecutorService worker=Executors.newSingleThreadExecutor(),updater=Executors.newSingleThreadExecutor();
    final AtomicInteger generation=new AtomicInteger();
    volatile boolean closed;
    volatile Engine engine;
    static String upstreamUrl(){return "sdk";}
    File cached(Profile p){return new File("engine");}
    File downloadWithRetry(Profile p){throw new AssertionError("unexpected download");}
    void checkInBackground(Profile p){}
    Class<?> bridge(File f,Profile p){return FakeCore.class;}
    PROFILE
    WORKER
    PREPARED

    public static class FakeCore {
        static volatile FakeCore current;
        static final CountDownLatch waiting=new CountDownLatch(1);
        final CountDownLatch quit=new CountDownLatch(1);
        volatile Listener listener;
        int calls,halts,port;
        public FakeCore(String file){current=this;}
        public void listen(Listener event){listener=event;}
        public void configure(){}
        public void settings(JSONObject s){port=s.optInt("playPort",-1);}
        public int initialize(Context ignored){waiting.countDown();return 0;}
        public int loop()throws Exception{quit.await();return 0;}
        public void play(String url){calls++;}
        public void halt(){halts++;}
        public void close(){quit.countDown();}
    }
    static class Result implements Callback {
        int ready,failed;
        String message="",status="";
        public void status(String s){status=s;}
        public void ready(String s){ready++;}
        public void failed(String s){failed++;message=s;}
    }
    static void check(boolean b){if(!b)throw new AssertionError();}
    void drain()throws Exception{worker.submit(()->{}).get(3,TimeUnit.SECONDS);}
    void run()throws Exception{
        Profile p=new Profile(new JSONObject(),context);
        check(p.key.isEmpty()&&p.core.getBoolean("waitForInit")&&p.core.getBoolean("dynamicPort"));
        JSONObject options=new JSONObject().put("waitForInit",false).put("playPort",8902);
        Profile explicit=new Profile(options,context);
        check(!explicit.core.getBoolean("waitForInit")&&!explicit.core.has("dynamicPort"));
        Profile provider=new Profile(new JSONObject().put("so","custom"),context);
        check(!provider.core.has("waitForInit")&&!provider.core.has("dynamicPort"));
        Result old=new Result(),sop=new Result(),tvbus=new Result();
        play("SOP://host/1",JSONObject::new,old);
        check(FakeCore.waiting.await(2,TimeUnit.SECONDS));
        FakeCore c=FakeCore.current;
        check(c.port>=1024&&c.calls==0&&old.status.contains("启动 SOP"));
        stop(); drain();
        check(c.halts==0&&old.failed==0);
        play("sop://host/2",JSONObject::new,sop);
        c.listener.onInited("{\"tvcore\":\"0\"}");
        drain();
        check(c.calls==1&&sop.status.contains("连接 SOP"));
        c.listener.onStop("{\"errno\":-113}");
        c.listener.onPrepared("{\"http\":\"http://127.0.0.1/live\"}");
        check(sop.failed==1&&sop.message.equals("SOP HTTP 403")&&sop.ready==0);
        play("tvbus://sample",JSONObject::new,tvbus);drain();
        check(c.calls==2&&c.halts==1&&tvbus.status.contains("连接 TVBus"));
        c.listener.onPrepared("{\"hls\":\"http://127.0.0.1/live.m3u8\"}");
        check(tvbus.ready==1&&tvbus.failed==0);
        stop();drain();check(c.halts==2);
        Result error=new Result();
        play("sop://host/3",()->new JSONObject().put("playPort",8989),error);
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
        while((FakeCore.current==c||FakeCore.current.listener==null)&&System.nanoTime()<end)Thread.sleep(2);
        check(FakeCore.current!=c);
        FakeCore.current.listener.onInited("{\"tvcore\":-7}");
        drain();check(error.failed==1&&error.message.contains("SOP 引擎初始化失败（-7）")&&FakeCore.current.calls==0);
    }
    public static void main(String[] args)throws Exception{
        StartupCheck check=new StartupCheck();
        try{check.run();}finally{
            check.closed=true;check.worker.shutdownNow();check.updater.shutdownNow();
            if(FakeCore.current!=null)FakeCore.current.close();
        }
        System.out.println("PASS SOP startup, cancellation, reuse, provider defaults and terminal errors");
    }
}
'''
code = code.replace('    PROFILE', section('    interface Callback', '    private SharedPreferences prefs')
                    .replace('    TvbusPlugin(Context context) { this.context = context.getApplicationContext(); }', ''))
code = code.replace('    WORKER', section('    private void post(', '    private Class<?> bridge('))
code = code.replace('    PREPARED', section('    static String preparedUrl(', '    static boolean metadataChanged('))
with tempfile.TemporaryDirectory() as tmp:
    path = Path(tmp) / 'StartupCheck.java'
    path.write_text(code, encoding='utf-8')
    listeners = [src / 'com/tvbus/engine' / name for name in ('Listener.java', 'TVListener.java')]
    subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', str(jar), '-d', tmp, *listeners, path], check=True)
    subprocess.run(['java', '-cp', tmp + os.pathsep + str(jar), 'StartupCheck'], timeout=10, check=True)
