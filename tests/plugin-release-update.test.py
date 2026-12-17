"""Exercise a same-tag replacement in the actual release downloader without a network."""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java/xiao/bu/tv"
CACHE = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"
SDK = Path(os.environ.get("ANDROID_HOME", "D:/android/sdk")) / "platforms/android-34/android.jar"

CONTEXT = """package android.content;
public class Context {
 public static final int MODE_PRIVATE=0;
 public final SharedPreferences prefs=new SharedPreferences();
 public Context getApplicationContext(){return this;}
 public SharedPreferences getSharedPreferences(String name,int mode){return prefs;}
 public android.content.res.AssetManager getAssets(){throw new AssertionError();}
}"""
PREFS = """package android.content;
public class SharedPreferences {
 final java.util.Map<String,Object> data=new java.util.concurrent.ConcurrentHashMap<>();
 public boolean getBoolean(String k,boolean v){return v;}
 public long getLong(String k,long v){return (long)data.getOrDefault(k,v);}
 public String getString(String k,String v){return (String)data.getOrDefault(k,v);}
 public SharedPreferences edit(){return this;}
 public SharedPreferences putLong(String k,long v){data.put(k,v);return this;}
 public SharedPreferences putString(String k,String v){data.put(k,v);return this;}
 public boolean commit(){return true;}
 public void apply(){}
}"""
CHECK = r"""package xiao.bu.tv;
import android.content.Context;
import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import okhttp3.*;

class AppLog {
 static void i(String t,String s){}
 static void w(String t,String s){}
 static void w(String t,String s,Throwable e){}
}
class InstalledPlugins {
 static final int LIMIT=32*1024*1024;
 static void metadata(File f,String id){if(!"file-browser".equals(id))throw new AssertionError();}
}
class NetworkClient {
 static OkHttpClient.Builder releaseTransport(){return new OkHttpClient.Builder().addInterceptor(UpdateCheck::mirror);}
 static OkHttpClient sharedClient(){throw new AssertionError();}
 static HttpURLConnection openBounded(URL u,int t,boolean h){throw new AssertionError("unexpected snapshot");}
}
public class UpdateCheck {
 static final String URL="https://github.com/buhanzhe/ntv-plugin/releases/download/v1.1.0/file-browser.jar";
 static final String RAW="https://raw.githubusercontent.com/buhanzhe/ntv-plugin/latest/plugins/file-browser/dist/file-browser.jar";
 static boolean rawLookup, usedFallback;
 static final String CHECKED=URL+":checked";
 static final Context owner=new Context();
 // Deliberately identical sizes and response validators, but different bytes.
 static final byte[] OLD={1,2,3,4}, NEW={1,2,3,5};
 static final AtomicInteger lookups=new AtomicInteger(), transfers=new AtomicInteger(), confirmations=new AtomicInteger();
 static volatile boolean offline=false, corrupt=false, stale=false;
 static final CountDownLatch entered=new CountDownLatch(1), resume=new CountDownLatch(1);
 static Response response(Interceptor.Chain c,byte[] bytes){
  return new Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
   .header("ETag","stale").header("Content-Length",""+bytes.length).body(ResponseBody.create(null,bytes)).build();
 }
 static Response official(Interceptor.Chain c)throws IOException{
  if(offline)throw new IOException("offline");
  if(c.request().url().toString().equals("https://github.com/buhanzhe/ntv-plugin/releases/latest/download/file-browser.jar")){
   usedFallback=true;return response(c,NEW);
  }
  if(!"api.github.com".equals(c.request().url().host()))throw new IOException("origin unavailable");
  rawLookup=c.request().url().encodedPath().equals("/repos/buhanzhe/ntv-plugin/releases/latest");
  lookups.incrementAndGet();entered.countDown();
  try{if(!resume.await(4,TimeUnit.SECONDS))throw new AssertionError("blocked on cache refresh");}
  catch(InterruptedException e){throw new IOException(e);}
  String digest=okio.ByteString.of(NEW).sha256().hex();
  return response(c,("{\"tag_name\":\"v1.1.0\",\"assets\":[{\"browser_download_url\":\""+URL+"\",\"size\":4,\"digest\":\"sha256:"+digest+"\"}]}").getBytes("UTF-8"));
 }
 static Response mirror(Interceptor.Chain c)throws IOException{
  if(c.request().header("If-None-Match")!=null || c.request().header("If-Modified-Since")!=null)
   throw new AssertionError("old validators sent for a known replacement");
  int count=transfers.incrementAndGet();
  if(stale && count==1)return new Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1)
   .code(304).message("Not Modified").body(ResponseBody.create(null,new byte[0])).build();
  return response(c,corrupt ? OLD : NEW);
 }
 static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
 static void settle()throws Exception {
  java.lang.reflect.Field f=OfficialJarRelease.class.getDeclaredField("IN_FLIGHT");f.setAccessible(true);
  Set<?> active=(Set<?>)f.get(null);
  for(int i=0;i<300;i++){
   synchronized(active){if(active.isEmpty())return;}
   Thread.sleep(20);
  }
  throw new AssertionError("refresh did not complete");
 }
 static void exercise(File dir)throws Exception{
  File start=new File(dir,"start");
  Files.write(start.toPath(),OLD);
  RemoteFileMetadata metadata=new RemoteFileMetadata(URL,4,"","","stale",12345).verify(start,"fixture");
  File old=new File(dir,"file-browser-"+metadata.localMd5+".jar");
  check(start.renameTo(old),"fixture");
  owner.prefs.edit().putString(URL,metadata.toJson()).apply();
  GithubProxy.setBaseUrl("https://configured.test/");
  stale=true;
  OfficialJarRelease.checkForUpdate(owner,URL,old,confirmations::incrementAndGet);
  check(entered.await(3,TimeUnit.SECONDS),"release lookup missing");
  for(int i=0;i<6;i++)check(OfficialJarRelease.download(owner,URL,dir).equals(old),"nonblocking cache");
  resume.countDown();settle();
  File next=OfficialJarRelease.download(owner,URL,dir);
  check(lookups.get()==1 && transfers.get()==2 && confirmations.get()==1,"stale 304 retry and single update");
  check(!next.equals(old)&&Arrays.equals(Files.readAllBytes(next.toPath()),NEW),"replacement not activated");
  check(Arrays.equals(Files.readAllBytes(old.toPath()),OLD),"in-use code was overwritten");
  owner.prefs.putLong(CHECKED,0);
  OfficialJarRelease.checkForUpdate(owner,URL,next,confirmations::incrementAndGet);settle();
  check(lookups.get()==2&&transfers.get()==2&&confirmations.get()==1,"unchanged SHA fetched a JAR");
  offline=true;
  owner.prefs.putLong(CHECKED,0);
  OfficialJarRelease.checkForUpdate(owner,URL,next,confirmations::incrementAndGet);settle();
  check(OfficialJarRelease.download(owner,URL,dir).equals(next)&&transfers.get()==2,"offline rollback");
  offline=false;corrupt=true;
  owner.prefs.putString(URL,metadata.toJson()).putLong(CHECKED,0);
  OfficialJarRelease.checkForUpdate(owner,URL,old,confirmations::incrementAndGet);settle();
  check(OfficialJarRelease.download(owner,URL,dir).equals(old)&&transfers.get()>2&&confirmations.get()==1,"bad digest replaced working cache");
  // A broken cached entry never reaches the normal post-attach update check.
  corrupt=false;
  owner.prefs.putLong(CHECKED,System.currentTimeMillis());
  int beforeRepair = transfers.get();
  File repaired=OfficialJarRelease.recoverLoadFailure(owner,URL,old);
  check(repaired.equals(next)&&transfers.get()==beforeRepair+1,"failed entry did not trigger replacement");
  int requests=lookups.get();
  check(OfficialJarRelease.recoverLoadFailure(owner,URL,old).equals(next)&&lookups.get()==requests,
        "concurrent replacement downloaded again");
  check(OfficialJarRelease.recoverLoadFailure(owner,URL,next).equals(next)&&lookups.get()==requests,
        "entry failure caused a retry loop");
  check(old.isFile() && Arrays.equals(Files.readAllBytes(old.toPath()),OLD),"repair removed existing file");
  for(String id:new String[]{"bl","tvbox","file-browser"}){
   String raw=RAW.replace("file-browser",id);
   check(OfficialJarRelease.matches(raw),"missing official latest "+id);
   check(raw.equals(GithubProxy.githubSource(raw.replace("raw.githubusercontent.com","raw.github.com"))),"legacy Raw domain");
  }
  for(String other:new String[]{RAW.replace("latest","other"), RAW.replace("buhanzhe","someone"),
          RAW.replace("/dist/file-browser.jar","/dist/bl.jar"), RAW.replace("file-browser","unknown"),
          RAW.replace(".com/",".com.evil/"), RAW+"?x",RAW+"/../bl.jar"})
   check(!OfficialJarRelease.matches(other),"untrusted Raw path "+other);
  rawLookup=false;int beforeRaw=transfers.get();
  File rawFile=OfficialJarRelease.download(owner,RAW,dir);
  check(rawLookup && next.equals(rawFile) && transfers.get()==beforeRaw+1,"Raw must verify the mirror against latest");
  check(OfficialJarRelease.download(owner,RAW,dir).equals(next)&&transfers.get()==beforeRaw+1,"Raw cache miss");
  GithubProxy.setEnabled(false);
  check(OfficialJarRelease.download(new Context(),RAW,dir).equals(next)&&usedFallback,"Raw release fallback");
  System.out.println("PASS official latest Raw paths, origin restrictions, mirror digest, cache and release fallback");
  System.out.println("PASS same-tag replacement, failed-entry recovery, stale 304, concurrent re-entry, SHA hit, offline fallback and bad mirror");
 }
 public static void main(String[] args)throws Exception{
  try{exercise(new File(args[0]));}
  finally{java.lang.reflect.Field f=OfficialJarRelease.class.getDeclaredField("REFRESHER");f.setAccessible(true);
   ((ExecutorService)f.get(null)).shutdownNow();}
 }
}
"""


def main():
    with tempfile.TemporaryDirectory() as temp:
        work = Path(temp)
        files = []
        # Substitute only the TLS client factory. Both transports are local OkHttp interceptors.
        code = (SRC / "OfficialJarRelease.java").read_text(encoding="utf8")
        code = code[:code.index("    private static synchronized OkHttpClient client(")] + """
    private static OkHttpClient client(Context c){
        return new OkHttpClient.Builder().addInterceptor(UpdateCheck::official).build();
    }
}"""
        for name, source in {"Context": CONTEXT, "SharedPreferences": PREFS, "UpdateCheck": CHECK,
                             "OfficialJarRelease": code,
                             "Base64": "package android.util; public class Base64 { public static final int DEFAULT=0; public static byte[] decode(String s,int f){return java.util.Base64.getDecoder().decode(s);} }",
                             "SystemClock": "package android.os; public class SystemClock {public static long elapsedRealtime(){return System.nanoTime()/1000000;}}"}.items():
            f = work / (name + ".java")
            f.write_text(source, encoding="utf8")
            files.append(f)
        files.extend(SRC / (s + ".java") for s in ("GithubProxy", "RadioUiCatalog", "RemoteFileMetadata", "PythonArchiveTransfer"))
        libs = [next(CACHE.glob(f"{g}/{n}/{v}/*/{n}-{v}.jar")) for g, n, v in (
            ("com.squareup.okhttp3", "okhttp", "3.12.13"), ("com.squareup.okio", "okio", "1.15.0"),
            ("org.json", "json", "20170516"))]
        cp = os.pathsep.join(map(str, [work, *libs, SDK]))
        subprocess.run(["javac", "-encoding", "UTF-8", "-cp", cp, "-d", work, *files], check=True)
        subprocess.run(["java", "-cp", cp, "xiao.bu.tv.UpdateCheck", work], check=True, timeout=20)


if __name__ == "__main__":
    main()
