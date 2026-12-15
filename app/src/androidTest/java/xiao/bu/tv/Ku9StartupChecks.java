package xiao.bu.tv;

import android.app.Activity;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Network-count assertions: caching code must never mean caching signed playback URLs. */
final class Ku9StartupChecks {
    static String run(Activity activity) throws Exception {
        final AtomicInteger requests=new AtomicInteger();
        final ServerSocket server=new ServerSocket(0,8,InetAddress.getByName("127.0.0.1"));
        final java.util.concurrent.atomic.AtomicBoolean unavailable=new java.util.concurrent.atomic.AtomicBoolean();
        final CountDownLatch releaseStall = new CountDownLatch(1);
        final String script="function main(){return 'https://test/"+UUID.randomUUID()+"';}";
        Thread responder=new Thread(()->{
            while(!server.isClosed())try(Socket socket=server.accept()) {
                BufferedReader reader=new BufferedReader(new InputStreamReader(socket.getInputStream(),"UTF-8"));
                String request = reader.readLine();
                if (request == null) continue;
                String line;while((line=reader.readLine())!=null&&line.length()>0){}
                int count = requests.incrementAndGet();
                if (request.contains("-stall.js")) {
                    releaseStall.await(12, TimeUnit.SECONDS);
                    continue;
                }
                if (count == 1) SystemClock.sleep(300);
                byte[] body=script.getBytes("UTF-8");
                socket.getOutputStream().write(((unavailable.get()?"HTTP/1.1 503 Unavailable":"HTTP/1.1 200 OK")
                        +"\r\nContent-Type: text/plain\r\nContent-Length: "+body.length+"\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                socket.getOutputStream().write(body);
            }catch(IOException error){if(!server.isClosed())throw new RuntimeException(error);}
            catch(InterruptedException stop){Thread.currentThread().interrupt();return;}
        },"ku9-cache-fixture");responder.start();
        String url="http://127.0.0.1:"+server.getLocalPort()+"/k-web/ku9/js/"+UUID.randomUUID()+".js";
        StringBuilder key=new StringBuilder();for(byte b:MessageDigest.getInstance("MD5").digest(url.getBytes("UTF-8")))key.append(String.format(Locale.US,"%02x",b&255));
        File cached=new File(new File(activity.getCacheDir(),"ku9-scripts"),key+".js");
        try {
            Ku9ScriptLoader loader=new Ku9ScriptLoader(activity);
            Ku9ScriptLoader warmLoader = new Ku9ScriptLoader(activity);
            FutureTask<String> first = new FutureTask<>(() -> loader.load(url + "?id=first"));
            FutureTask<String> second = new FutureTask<>(() -> warmLoader.load(url + "?id=second"));
            new Thread(first, "ku9-first-channel").start();
            new Thread(second, "ku9-second-channel").start();
            check(script.equals(first.get(9, TimeUnit.SECONDS))
                    && script.equals(second.get(9, TimeUnit.SECONDS)) && requests.get() == 1,
                    "concurrent channels must share one code download");
            check(script.equals(loader.load(url + "?id=third")) && requests.get() == 1, "cached code");
            check(cached.setLastModified(System.currentTimeMillis()-31*60*1000L),"expire code cache");
            check(script.equals(loader.load(url))&&requests.get()==2,"expired code must refresh");
            unavailable.set(true);
            check(cached.setLastModified(System.currentTimeMillis()-31*60*1000L),"expire again");
            check(script.equals(loader.load(url))&&requests.get()==3,"offline fallback must retain code");
            check(script.equals(loader.load(url + "?id=offline")) && requests.get() == 3,
                    "failed refresh must not delay the next channel");

            String stalled = url.substring(0, url.length() - 3) + "-stall.js";
            long start = SystemClock.elapsedRealtime();
            check(loadFailure(loader, stalled).contains("超时"), "stalled download must report timeout");
            long elapsed = SystemClock.elapsedRealtime() - start;
            check(elapsed < 8500 && requests.get() == 4, "stalled download needs a bounded wait: " + elapsed);
            start = SystemClock.elapsedRealtime();
            check(loadFailure(loader, stalled + "?id=next").contains("超时"), "stalled source failure retained");
            check(SystemClock.elapsedRealtime() - start < 1000 && requests.get() == 4,
                    "switching channels after a download timeout must return promptly");
            return "PASS script cache: shared requests, expiry, stale fallback, timeout in " + elapsed + " ms\n";
        }finally{releaseStall.countDown();server.close();responder.join(2000);cached.delete();}
    }

    private static String loadFailure(Ku9ScriptLoader loader, String url) throws IOException {
        try {
            loader.load(url);
        } catch (IOException error) {
            return error.getMessage();
        }
        throw new AssertionError("Stalled script unexpectedly loaded");
    }

    private static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
}
