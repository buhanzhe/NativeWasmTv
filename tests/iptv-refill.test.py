"""Replay the IJK buffering watchdog with measured UHD TS queues and a fake clock."""
from pathlib import Path
import os
import subprocess
import tempfile

src = Path(__file__).resolve().parents[1] / 'app/src/main/java/xiao/bu/tv'
activity = (src / 'MainActivity.java').read_text(encoding='utf-8')

def method(start):
    pos = activity.index(start)
    return activity[pos:activity.index('\n    }', pos) + 6]

start = activity.index('final long bufferingRecoveryMs = watchedPlayer.getDuration()')
ui = activity.index('channelBar.postDelayed(', start)
watch = activity.index('channelBar.postDelayed(', ui + 1)
end = activity.index('}, bufferingRecoveryMs);', watch) + len('}, bufferingRecoveryMs);')
watchdog = activity[start:ui] + activity[watch:end]

java = r'''package xiao.bu.tv;
class IptvCheck {
 static final long PLAYBACK_BUFFERING_RECOVERY_MS = 10000L;
 static class SystemClock {static long now; static long elapsedRealtime(){return now;}}
 static class Proxy {
  long bytes; boolean progress=true;
  long getUpstreamDownloadedBytes(){return bytes;}
  boolean mediaMakingProgress(long ms){return progress;}
 }
 static class IjkMediaPlayer {
  int width=3840; long video,audio,duration; boolean playing=true;
  long getDuration(){return duration;} boolean isPlaying(){return playing;}
  int getVideoWidth(){return width;} int getVideoHeight(){return width*9/16;}
  long getVideoCachedDuration(){return video;} long getAudioCachedDuration(){return audio;}
 }
 static class IjkStreamMetrics {
  static long payloadCachedBytes(IjkMediaPlayer p, boolean video){return p.video*23000000L/8000L;}
 }
 static class Queue {Runnable task; long delay; void postDelayed(Runnable r,long d){task=r;delay=d;}}
 Queue channelBar=new Queue(); Proxy proxy=new Proxy(); IjkMediaPlayer player=new IjkMediaPlayer();
 boolean buffering=true,videoRenderingStarted=true,windowContentActive=true,directHttpTs=true;
 boolean autoSwitchSource,audioOnlyPlayback,playbackProgressObserved;
 int liveHttpTsRequestId=16,continuousHttpSourceRequestId=16,playRequestId=16,stallRecoveryRequestId=-1;
 int bufferingEventId,vodBufferMode,playbackRecoveryAttempts,triedCustomSources=1,autoSwitchSourceSeconds=5;
 int sources=1,reopens,switches,ordinary,warnings; Object quickChannel,catchupProgram;
 long estimatedVideoBitrate=23044426L,bufferingStartedAt; String message="";
 IptvCheck currentChannel(){return this;} int sourceCount(){return sources;}
 boolean isFinishing(){return false;} void showPlaybackNotice(String m){warnings++;message=m;}
 boolean switchCustomSource(int step,boolean automatic,String reason){switches++;return true;}
 boolean refreshContinuousHttpPlayback(int id,String reason){reopens++;return true;}
 void recoverStalledPlayback(int id,IjkMediaPlayer p,String reason){ordinary++;}
 SIZE
 RECOVER
 void start(){
  final int eventId=++bufferingEventId,requestId=playRequestId;
  final IjkMediaPlayer watchedPlayer=player;
  WATCHDOG
 }
 void tick(long ms,long v,long a,long bytesPerSecond){
  SystemClock.now=ms;player.video=v;player.audio=a;proxy.bytes=bytesPerSecond*ms/1000;
  Runnable task=channelBar.task;channelBar.task=null;task.run();
 }
 static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
 public static void main(String[] args){
  // The first refill reached 5000ms and ended after 21.767s. The next one
  // kept receiving ~1.16 MB/s but only the audio queue was growing.
  IptvCheck p=new IptvCheck();p.estimatedVideoBitrate=0;p.start();
  check(p.channelBar.delay==10000,"watchdog deadline");
  p.tick(15026,2840,5952,1167881);
  check(p.reopens==0&&p.message.contains("9 Mbps")&&p.message.contains("23 Mbps"),"healthy slow refill");
  p.tick(20000,4400,7600,1168541);
  check(p.warnings==1&&p.reopens==0,"repeat notice or premature teardown");
  p.buffering=false;p.tick(21767,5000,8149,1168541);
  check(p.reopens==0&&p.channelBar.task==null,"callback survived refill");
  p=new IptvCheck();p.start();p.tick(15029,40,5973,1168565);
  check(p.reopens==1&&p.ordinary==0&&p.channelBar.task==null,"damaged TS still waiting for 90s");
  p=new IptvCheck();p.start();p.tick(10000,800,1600,3240000);p.tick(15000,840,2400,3240000);
  check(p.reopens==0&&p.warnings==0,"brief plateau or false rate warning");
  p.tick(20000,800,2800,3240000);check(p.reopens==1,"stagnant video");
  p=new IptvCheck();p.sources=2;p.autoSwitchSource=true;p.autoSwitchSourceSeconds=15;p.start();
  p.tick(10000,0,5000,1168565);check(p.switches==0&&p.reopens==0,"ignored user timeout");
  p.tick(15000,0,9000,1168565);check(p.switches==1&&p.reopens==0,"backup route");
  p=new IptvCheck();p.sources=2;p.start();p.tick(10000,0,5000,1168565);
  check(p.reopens==1&&p.switches==0,"automatic route change disabled");
  p=new IptvCheck();p.start();p.proxy.progress=false;p.tick(10000,0,0,0);
  check(p.ordinary==1&&p.reopens==0,"dead connection policy changed");
  for(int i=0;i<13;i++){
   p=new IptvCheck();
   switch(i){
    case 0:p.player.width=1920;break;case 1:p.directHttpTs=false;break;
    case 2:p.player.duration=50000;break;case 3:p.audioOnlyPlayback=true;break;
    case 4:p.catchupProgram=p;break;case 5:p.quickChannel=p;break;
    case 6:p.videoRenderingStarted=false;break;case 7:p.liveHttpTsRequestId=15;break;
    case 8:p.player.playing=false;break;case 9:p.windowContentActive=false;break;
   }
   p.start();
   if(i==10)p.playRequestId++;if(i==11)p.bufferingEventId++;if(i==12)p.player=new IjkMediaPlayer();
   p.tick(30000,0,11648,1137314);
   check(p.reopens+p.switches+p.warnings+p.ordinary==0,"isolation "+i);
  }
  System.out.println("PASS 4K TS refill, audio-only growth, route preferences, timing and stale callback guards");
 }
}
'''.replace(' SIZE', method('    private static boolean isUhdSize(')).replace(
    ' RECOVER', method('    private boolean recoverBlockedLiveTs(')).replace(' WATCHDOG', watchdog)

with tempfile.TemporaryDirectory(prefix='ntv-iptv-refill-') as folder:
    harness = Path(folder) / 'IptvCheck.java'
    harness.write_text(java, encoding='utf-8')
    jdk = Path(os.environ['JAVA_HOME']) / 'bin'
    subprocess.run([str(jdk / 'javac'), '-encoding', 'UTF-8', '-d', folder, str(harness),
                    str(src / 'LiveTsRefill.java'), str(src / 'MediaBitrateEstimator.java')], check=True)
    subprocess.run([str(jdk / 'java'), '-cp', folder, 'xiao.bu.tv.IptvCheck'], check=True)
