"""Run actual player option setup and adaptive transitions for progressive live media."""
import os
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = (root / 'app/src/main/java/xiao/bu/tv/MainActivity.java').read_text(encoding='utf8')

def method(signature):
    start = source.index(signature)
    end = source.index('{', start) + 1
    depth = 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[start:end]

start = source.index('        final boolean remoteCatalogPlayback = isRemoteCatalogPlayback();')
end = source.index('        nextPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "reconnect", 1);', start)
initial = source[start:end]
start = source.index('                        boolean broadcastLive = isActiveCctvWebSource()')
end = source.index('\n                    }', start)
adaptive = source[start:end]
methods = '\n'.join(method('    private int ' + name + '()') for name in
                    ['liveIjkMinFrames', 'liveIjkFirstBufferMs', 'liveIjkNextBufferMs', 'liveIjkLastBufferMs'])

java = r'''package xiao.bu.tv;
import java.util.*;
class BroadcastRefillCheck {
 static final String LIVE_DELAY_AUTO="auto",LIVE_DELAY_LOW="low",LIVE_DELAY_BALANCED="balanced",LIVE_DELAY_STABLE="stable";
 static final String RTSP_TRANSPORT_TCP="tcp";
 static class Build {static class VERSION {static int SDK_INT=19;} static class VERSION_CODES {static final int KITKAT=19;}}
 String liveDelayMode="stable",activePlayerStreamUrl="http://proxy/live.m3u8";
 String rtspTransport=RTSP_TRANSPORT_TCP;
 int sourceRequestId=16,liveHttpTsRequestId=-1;
 boolean cctv,ysp,proxyStatefulCmgSource,activeEmbeddedYangshipinResolver,realtimeCastSource,remote;
 boolean directHttpMedia,lowResourceDevice,legacySoftwareVideo,radioChannel,customSource=true,hls=true;
 static class IjkMediaPlayer {static final int OPT_CATEGORY_PLAYER=1;Map<String,Integer> options=new HashMap<>();
  void setOption(int category,String key,int value){options.put(key,value);}}
 static class IjkStreamMetrics {static boolean extendedMetricsAvailable(IjkMediaPlayer p){return true;}}
 static class Channel {String yangshipinPid;}
 static class Proxy {boolean finite,generic;boolean finiteMedia(){return finite;}boolean buffersGenericLiveMedia(){return generic;}}
 static class LitePlayback {boolean isVirtualMseSource(String url){return false;}}
 static class JarRuntime {boolean playingVod(){return false;}}
 LitePlayback liteWebPlayback;
 JarRuntime jarChannelRuntime;
 Channel channel=new Channel();Proxy proxy=new Proxy();IjkMediaPlayer nextPlayer=new IjkMediaPlayer();
 boolean isActiveCctvWebSource(){return cctv;}boolean isRemoteCatalogPlayback(){return remote;}
 boolean isResolvedHlsSource(String u){return hls;}
 boolean isRtspSource(String url){return url.startsWith("rtsp://");}
 boolean isNativeStreamingSource(String url){return url.startsWith("rtsp://")||url.startsWith("rtmp://")
         ||url.startsWith("udp://")||url.startsWith("rtp://");}
 void configure(){String streamUrl=activePlayerStreamUrl;String mediaPath=java.net.URI.create(streamUrl).getPath();INITIAL}
 void adapt(int level){Proxy next=proxy;IjkMediaPlayer ijk=nextPlayer;ADAPTIVE}
 METHODS
 static int checks;static void check(boolean b,String m){checks++;if(!b)throw new AssertionError(m);}
 int option(String k){Integer v=nextPlayer.options.get(k);if(v==null)throw new AssertionError("Missing "+k);return v;}
 public static void main(String[]args){
  BroadcastRefillCheck ts=new BroadcastRefillCheck();ts.hls=false;
  ts.activePlayerStreamUrl="https://cdn.example/live.TS?token=x";ts.configure();
  check(ts.option("first-high-water-mark-ms")==500&&ts.option("next-high-water-mark-ms")==1000
    &&ts.option("last-high-water-mark-ms")==5000,"HTTP TS must ramp up without delaying the first frame");
  ts.proxy.finite=true;ts.configure();
  check(ts.option("next-high-water-mark-ms")==5000,"Finite playback reserve changed");
  ts.proxy.finite=false;ts.activePlayerStreamUrl="https://cdn.example/movie.mp4?name=live.ts";ts.configure();
  check(ts.option("next-high-water-mark-ms")==5000,"Query string must not change the media buffer policy");
  ts.activePlayerStreamUrl="http://fixture.test/live/4K";ts.liveHttpTsRequestId=16;ts.configure();
  check(ts.option("first-high-water-mark-ms")==500&&ts.option("next-high-water-mark-ms")==1000
    &&ts.option("last-high-water-mark-ms")==5000,"Extensionless live TS must use the same ramp");
  ts.sourceRequestId++;ts.configure();
  check(ts.option("next-high-water-mark-ms")==5000,"TS classification leaked across requests");
  // All supported delay modes must recover after a download/decrypt gap,
  // including an automatic upshift followed by a return to level zero.
  for(String mode:new String[]{"low","auto","balanced","stable"})for(int kind=0;kind<3;kind++){
   BroadcastRefillCheck a=new BroadcastRefillCheck();a.liveDelayMode=mode;
   a.lowResourceDevice=true;a.proxy.generic=true;
   if(kind==0){a.activeEmbeddedYangshipinResolver=true;} // Imported webview:// page has no PID metadata.
   if(kind==1){a.proxyStatefulCmgSource=true;a.channel.yangshipinPid="600001859";} // Built-in/native route.
   if(kind==2){a.cctv=true;} // H5E progressive stream.
   a.configure();check(a.option("packet-buffering")==1,"Progressive broadcast has no refill recovery: "+mode+"/"+kind);
   int first=mode.equals("low")||mode.equals("auto")?250:1000;
   check(a.option("first-high-water-mark-ms")==first,"Broadcast startup was changed to full refill reserve");
   check(a.option("next-high-water-mark-ms")<=5000,"Unbounded refill delay");
   check(a.option("infbuf")==0,"Unbounded packet memory");
   check(a.option("max-buffer-size")<=15*1024*1024,"Small device memory budget increased");
   for(int level:new int[]{0,1,2,1,0}){
    a.adapt(level);check(a.option("packet-buffering")==1,"Adaptive level "+level+" disabled broadcast recovery");
   }
  }
  BroadcastRefillCheck iptv=new BroadcastRefillCheck();iptv.proxy.generic=true;
  iptv.configure();check(iptv.option("packet-buffering")==1,"Stable IPTV refill changed");
  iptv.liveDelayMode="low";iptv.configure();check(iptv.option("packet-buffering")==0,"Low latency clear IPTV startup changed");
  iptv.adapt(1);check(iptv.option("packet-buffering")==1,"IPTV adaptive reserve lost");
  iptv.adapt(0);check(iptv.option("packet-buffering")==0,"IPTV adaptive lowest level changed");
  BroadcastRefillCheck direct=new BroadcastRefillCheck();direct.directHttpMedia=true;direct.proxy.generic=true;
  direct.liveDelayMode="low";direct.configure();check(direct.option("packet-buffering")==1,"Direct HTTP lost refill");
  BroadcastRefillCheck vod=new BroadcastRefillCheck();vod.proxy.finite=true;vod.configure();
  check(vod.option("packet-buffering")==1&&vod.option("first-high-water-mark-ms")==500,"Finite HLS changed");
  BroadcastRefillCheck cast=new BroadcastRefillCheck();cast.realtimeCastSource=true;cast.configure();
  check(cast.option("packet-buffering")==0&&cast.option("sync-av-start")==0,"Realtime casting delayed");
  for(String protocol:new String[]{"rtsp","rtmp","udp","rtp"}){
   BroadcastRefillCheck live=new BroadcastRefillCheck();live.hls=false;live.activePlayerStreamUrl=protocol+"://source";
   int packetBuffering=protocol.equals("rtsp")?0:1;
   live.configure();check(live.option("packet-buffering")==packetBuffering&&live.option("first-high-water-mark-ms")==1000
     &&live.option("last-high-water-mark-ms")==5000,"Native transport startup or refill policy changed: "+protocol);
  }
  BroadcastRefillCheck rtsp=new BroadcastRefillCheck();rtsp.hls=false;rtsp.activePlayerStreamUrl="rtsp://source";
  rtsp.configure();check(rtsp.option("packet-buffering")==0&&rtsp.option("sync-av-start")==1
    &&rtsp.option("infbuf")==0,"Legacy RTSP/TCP needs the normal clocks and bounded queue without the extra gate");
  rtsp.rtspTransport="udp";
  rtsp.configure();check(rtsp.option("packet-buffering")==1,"Legacy RTSP/UDP lost refill");
  rtsp.rtspTransport=RTSP_TRANSPORT_TCP;Build.VERSION.SDK_INT=25;
  rtsp.configure();check(rtsp.option("packet-buffering")==1,"Newer RTSP/TCP lost refill");
  System.out.println("PASS "+checks+" broadcast refill/startup/memory checks, adaptive up/down transitions, clear IPTV, HTTP VOD and realtime casting");
 }
}'''.replace('INITIAL', initial).replace('ADAPTIVE', adaptive).replace('METHODS', methods)
with tempfile.TemporaryDirectory(prefix='ntv-broadcast-refill-') as folder:
    path = Path(folder) / 'BroadcastRefillCheck.java'
    path.write_text(java, encoding='utf8')
    jdk = Path(os.environ.get('JAVA_HOME', 'C:/Users/Administrator/.jdks/jbr-17.0.14')) / 'bin'
    subprocess.run([str(jdk/'javac.exe'), '-encoding', 'UTF-8', '-d', folder, str(path)], check=True)
    subprocess.run([str(jdk/'java.exe'), '-cp', folder, 'xiao.bu.tv.BroadcastRefillCheck'], check=True)
