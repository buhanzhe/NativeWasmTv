"""Run production prefetch/fetch dispatch and reject encrypted decoder input."""
from pathlib import Path
import os,subprocess
root=Path(__file__).resolve().parents[1]
proxy=(root/'app/src/main/java/xiao/bu/tv/HlsProxyServer.java').read_text('utf-8')
methods=proxy[proxy.index('    private byte[] genericPrefetchedSegment('):proxy.index('    private boolean genericStartupReady(')]
stream=proxy[proxy.index('    private void streamAesSegment('):proxy.index('    private static byte[] parseAesIv(')]
fetch=proxy[proxy.index('    private ProxyResponse fetchOnce('):proxy.index('        HttpURLConnection connection = openUpstreamConnection(originUrl);',proxy.index('    private ProxyResponse fetchOnce('))]
fetch+='        return new ProxyResponse("video/MP2T",downloadRaw(originUrl));\n    }\n'
harness=r'''package xiao.bu.tv;
import java.io.*;import java.net.*;import java.util.*;import java.util.concurrent.*;
import javax.crypto.*;import javax.crypto.spec.*;
public class HlsPrefetchTransformCheck {
 final ThreadLocal<byte[]> streamCopyBuffer=ThreadLocal.withInitial(()->new byte[65536]);
 static class HlsSegmentBitrate{
  static class Sample {void add(byte[] b,int offset,int n){}}
  Sample begin(String u){return new Sample();}
  void complete(Sample sample,long at){}
 }
 final HlsSegmentBitrate segmentBitrate=new HlsSegmentBitrate();
 static void writeStreamingHeaders(OutputStream out,int status,String type,long n,String range){}
 STREAM_AES
 static Cipher cipher(int mode)throws Exception{
  Cipher c=Cipher.getInstance("AES/CBC/NoPadding");
  c.init(mode,new SecretKeySpec(new byte[16],"AES"),new IvParameterSpec(new byte[16]));
  return c;
 }
 static void largeSegment(long declared)throws Exception{
  final int size=24*1024*1024;
  HlsPrefetchTransformCheck p=new HlsPrefetchTransformCheck();
  InputStream plaintext=new InputStream(){
   int pos;
   public int read(){return pos==size?-1:pos++&255;}
   public int read(byte[] b,int off,int len){
    if(pos==size)return -1;
    int n=Math.min(size-pos,Math.min(len,499));
    for(int i=0;i<n;i++)b[off+i]=(byte)pos++;
    return n;
   }
  };
  int[] total={0};
  OutputStream out=new OutputStream(){
   public void write(int b){if((b&255)!=(total[0]++&255))throw new AssertionError("Wrong byte");}
   public void write(byte[] b,int off,int n){for(int i=0;i<n;i++)write(b[off+i]);}
  };
  try(InputStream encrypted=new CipherInputStream(plaintext,cipher(Cipher.ENCRYPT_MODE))){
   p.streamAesSegment(encrypted,out,cipher(Cipher.DECRYPT_MODE),declared,"segment");
  }
  check(total[0]==size,"Incomplete streamed output");
 }
 boolean running=true,playbackSuspended;int genericStartupPrefetchSegments;
 final Map<String,FutureTask<byte[]>> genericSegmentTasks=new LinkedHashMap<>();
 final Set<String> consumedGenericSegments=new LinkedHashSet<>();
 final ExecutorService genericPrefetchWorkers=Executors.newFixedThreadPool(3);
 int transformed,decrypted,raw;boolean invalid,finiteMedia,metadataProbeMode,byteRangeMediaPlaylist;
 static class AesSegmentKey {}
 static class SystemClock {static long elapsedRealtime(){return 0;}}
 static class ProxyResponse {final byte[] body;ProxyResponse(String type,byte[] body){this.body=body;}}
 boolean hasAesSegmentKey(String u){return u.contains("aes");}
 AesSegmentKey aesSegmentKey(String u){return hasAesSegmentKey(u)?new AesSegmentKey():null;}
 boolean needsCjsTransform(String u){return u.contains("cjs");}
 boolean canStreamWithoutRewrite(String u){return false;}
 boolean isTransportStream(String u,Object type){return u.endsWith(".ts");}
 boolean needsH5eDecrypt(String u){return false;}
 boolean needsCmgDecrypt(String u){return false;}
 byte[] getCctvSegment(String u){throw new AssertionError();}
 byte[] getCmgSegment(String u){throw new AssertionError();}
 byte[] downloadRaw(String u){raw++;return new byte[]{99};}
 byte[] transformCjsSegment(String u)throws IOException{transformed++;if(invalid)throw new IOException("rejected transform");return new byte[]{42};}
 byte[] decryptAes128Segment(String u,AesSegmentKey k){decrypted++;return new byte[]{7};}
 byte[] decryptAes128Segment(String u,AesSegmentKey k,OutputStream player){return decryptAes128Segment(u,k);}
 METHODS
 FETCH
 static void check(boolean ok,String text){if(!ok)throw new AssertionError(text);}
 static void checkCase(String name,int expected)throws Exception {
  HlsPrefetchTransformCheck p=new HlsPrefetchTransformCheck();
  try {
   String url="http://fixture.test/"+name+".ts";
   p.prefetchGenericSegments(Collections.singletonList(url),2);
   check(p.fetchOnce(url,null).body[0]==expected,name+" prefetch leaked raw bytes");
   check(p.fetchOnce(url,null).body[0]==expected,name+" normal fetch changed representation");
   check(name.contains("aes")?p.decrypted==2:name.contains("cjs")?p.transformed==2:p.raw==2,"wrong transform count");
  }finally{p.genericPrefetchWorkers.shutdownNow();}
 }
 public static void main(String[] a)throws Exception {
  largeSegment(24*1024*1024);largeSegment(-1);
  try {
   new HlsPrefetchTransformCheck().streamAesSegment(new ByteArrayInputStream(new byte[31]),
       new ByteArrayOutputStream(),cipher(Cipher.DECRYPT_MODE),32,"truncated");
   throw new AssertionError("Truncated segment was accepted");
  }catch(IOException expected){}
  System.out.println("PASS 24 MiB AES segments, known/unknown length and truncation on 16 MiB heap");
  checkCase("cjs",42);checkCase("aes",7);checkCase("clear",99);checkCase("aes-cjs",7);
  HlsPrefetchTransformCheck p=new HlsPrefetchTransformCheck();p.invalid=true;
  try {
   String url="http://fixture.test/cjs-invalid.ts";
   p.prefetchGenericSegments(Collections.singletonList(url),2);
   try{p.fetchOnce(url,null);throw new AssertionError("Rejected encrypted segment reached decoder");}
   catch(IOException expected){check(expected.getMessage().contains("rejected transform"),"failure lost");}
   check(p.raw==0,"failure fell back to ciphertext");
  }finally{p.genericPrefetchWorkers.shutdownNow();}
  System.out.println("PASS CJS/AES/plain prefetch and direct-fetch parity; invalid transform never reaches decoder");
 }
}'''.replace('METHODS',methods).replace('FETCH',fetch).replace('STREAM_AES',stream)
out=root/'.codex-tmp/hls-prefetch-transform';out.mkdir(parents=True,exist_ok=True)
p=out/'HlsPrefetchTransformCheck.java';p.write_text(harness,'utf-8')
java=Path(os.environ.get('JAVA_HOME','C:/Users/Administrator/.jdks/jbr-17.0.14'))/'bin'
subprocess.run([str(java/'javac.exe'),'-encoding','UTF-8','-d',str(out),str(p)],check=True)
subprocess.run([str(java/'java.exe'),'-Xmx16m','-cp',str(out),'xiao.bu.tv.HlsPrefetchTransformCheck'],check=True)
