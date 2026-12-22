"""Exercise player release races and legacy software decode limits."""
from pathlib import Path
import subprocess,tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'app/src/main/java/xiao/bu/tv/MainActivity.java').read_text(encoding='utf-8')
a=s.index('    private void prepareIjkPlayerAfterRelease(');b=s.index('    private boolean isDirectThirdPartyRecordingSource',a)
methods=s[a:b]
a=s.index('    private void onLegacyReleaseTimeout(');b=s.index('    private boolean hasActivePlayer()',a)
methods+=s[a:b]
a=s.index('    private boolean checkLegacySoftwareVideo(');b=s.index('    @SuppressLint',a)
methods+=s[a:b]
java=r'''import java.io.IOException;import java.util.*;import java.util.concurrent.*;
class ReleaseGateCheck {
 static class Build {static class VERSION {static int SDK_INT=19;}}
 static class SystemClock {static long now;static long elapsedRealtime(){return now;}}
 static class AppLog {static void w(String t,String m){}static void w(String t,String m,Throwable e){}}
 static class PlaybackErrorReporting {static int calls;static void caught(int request,String component,String kind,Throwable error){calls++;}}
 static class AndroidMediaPlayer extends IjkMediaPlayer {
  int binds;boolean nativeIoFailure;
  void setDisplay(SurfaceHolder h){binds++;}void setSurface(Object o){binds++;}
  @Override public void prepareAsync(){
   if(nativeIoFailure) ReleaseGateCheck.<RuntimeException>nativeThrow(new IOException("Prepare Async failed."));
   super.prepareAsync();
  }
 }
 @SuppressWarnings("unchecked") static <E extends Throwable> void nativeThrow(Throwable error) throws E {throw (E)error;}
 static class SurfaceHolder {}
 Object legacyVideoSurface;boolean legacySurfaceIsIjk;
 static class VideoView {SurfaceHolder getVideoSurfaceHolder(){return null;}Object getVideoSurface(){return null;}}
 VideoView videoView=new VideoView();String lastSystemPlaybackError="";void releasePlayer(boolean keep){player=null;}void hideLoading(){}String playbackNotice="";void showPlaybackNotice(String message){playbackNotice=message;}static class Channel {String name="";}Channel currentChannel(){return new Channel();}
 static class android {static class media {static class MediaPlayer {static final int MEDIA_ERROR_UNKNOWN=1;}}}
 Channel activePlayerChannel=new Channel();int recoveredBy,route;
 boolean retryWarmedSource(int request){return recoverBy(1);}
 boolean returnFromFailedSniffedPlayback(String reason){return recoverBy(2);}
 boolean returnFromFailedJarPlayback(String reason){return recoverBy(3);}
 boolean fallbackMissingSystemSource(Channel channel,int what){check(channel==activePlayerChannel&&what==1);return recoverBy(4);}
 boolean recoverBy(int option){if(route!=option)return false;recoveredBy=option;return true;}
 static class IjkMediaPlayer {
  int prepares;boolean fail,failAllocation,playing=true;long cachedMs=1200,frames;
  float sourceFps=24f;
  public void prepareAsync(){prepares++;if(failAllocation)throw new OutOfMemoryError();if(fail)throw new IllegalStateException("prepare failed");}
  boolean isPlaying(){return playing;}
  long getVideoCachedDuration(){return cachedMs;}
 }
 static class IjkStreamMetrics {
  static float sourceFrameRate(IjkMediaPlayer player){return player.sourceFps;}
  static long outputFrameCount(IjkMediaPlayer player){return player.frames;}
 }
 static final String DECODER_RELEASE_TIMEOUT="release timeout",DECODE_MEMORY_LOW="memory low",LEGACY_SOFTWARE_SLOW="slow decoder";
 String stopped="";
 boolean memoryLow,videoRenderingStarted=true,windowContentActive=true,buffering;
 float playbackSpeed=1f;
 long legacySlowDecodeSince,legacyFrameSampleAt,legacyFrameCount;
 int videoWidth=640,videoHeight=360;
 boolean isLegacySoftwareVideo(){return Build.VERSION.SDK_INT<=15&&!(player instanceof AndroidMediaPlayer);}
 boolean decodeMemoryLow(){return memoryLow;}
 void stopForDecodeLimit(String reason){stopped=reason;player=null;}
 static class Ui {Map<Runnable,Long> timers=new LinkedHashMap<>();void postDelayed(Runnable r,long d){timers.put(r,SystemClock.now+d);}void removeCallbacks(Runnable r){timers.remove(r);}void advance(long delta){SystemClock.now+=delta;for(Runnable r:new ArrayList<>(timers.keySet()))if(timers.get(r)<=SystemClock.now){timers.remove(r);r.run();}}}
 static String TAG="test";Ui channelBar=new Ui();IjkMediaPlayer player;int playRequestId=1;boolean finishing;
 CountDownLatch playerReleaseComplete=new CountDownLatch(1);Runnable pendingIjkPrepareAfterRelease,pendingSystemPrepareAfterRelease;
 int recoveries;boolean isFinishing(){return finishing;}void recoverStalledPlayback(int id,IjkMediaPlayer p,String reason){recoveries++;}
 int watchdogs;void armPlayerStartupWatchdog(IjkMediaPlayer p,int id){watchdogs++;}
 boolean legacyPlayerReleasePending,legacyPlayerReleaseTimedOut;
 int legacyPlayerReleaseGeneration,waits,errors;
 Runnable pendingChannelSetupAfterRelease;
 Channel pendingPlayerChannel;
 void updateLoadingStatus(String message){waits++;}
 void clearPendingPlayer(){pendingPlayerChannel=null;}
 void cancelCustomSourceTimeout(){}void abortChannelSwitchAnimation(){}
 void recordLoadError(String message){errors++;}
 METHODS
 static void check(boolean b){if(!b)throw new AssertionError();}
 public static void main(String[] args){
  ReleaseGateCheck blocked=new ReleaseGateCheck();
  blocked.legacyPlayerReleaseGeneration=4;blocked.legacyPlayerReleasePending=true;
  blocked.pendingChannelSetupAfterRelease=()->{throw new AssertionError("Expired setup ran");};
  blocked.showLegacyReleaseWait();blocked.onLegacyReleaseTimeout(3);
  check(blocked.waits==1&&blocked.errors==0&&blocked.pendingChannelSetupAfterRelease!=null);
  blocked.onLegacyReleaseTimeout(4);
  check(blocked.legacyPlayerReleasePending&&blocked.pendingChannelSetupAfterRelease==null&&blocked.errors==1);
  blocked.pendingPlayerChannel=new Channel();blocked.showLegacyReleaseWait();
  check(blocked.pendingPlayerChannel==null&&blocked.waits==1&&blocked.errors==2&&blocked.playbackNotice.contains("重启设备"));
  blocked=new ReleaseGateCheck();blocked.legacyPlayerReleasePending=true;blocked.onLegacyReleaseTimeout(0);
  check(blocked.errors==0&&blocked.legacyPlayerReleaseTimedOut);
  blocked.pendingPlayerChannel=new Channel();blocked.showLegacyReleaseWait();check(blocked.errors==1);
  blocked=new ReleaseGateCheck();blocked.onLegacyReleaseTimeout(0);check(!blocked.legacyPlayerReleaseTimedOut);
  ReleaseGateCheck a=new ReleaseGateCheck();a.player=new IjkMediaPlayer();
  a.prepareIjkPlayerAfterRelease(a.player,1);check(a.player.prepares==0&&a.watchdogs==0&&a.channelBar.timers.size()==1);
  a.playerReleaseComplete.countDown();a.resumeIjkPreparationAfterRelease(a.playerReleaseComplete);
  check(a.player.prepares==1&&a.watchdogs==1&&a.channelBar.timers.isEmpty());a.channelBar.advance(3000);check(a.player.prepares==1&&a.watchdogs==1);
  a=new ReleaseGateCheck();a.player=new IjkMediaPlayer();IjkMediaPlayer old=a.player;CountDownLatch stale=a.playerReleaseComplete;
  a.prepareIjkPlayerAfterRelease(old,1);a.channelBar.removeCallbacks(a.pendingIjkPrepareAfterRelease);a.pendingIjkPrepareAfterRelease=null;
  a.playRequestId=2;a.player=new IjkMediaPlayer();a.playerReleaseComplete=new CountDownLatch(1);a.prepareIjkPlayerAfterRelease(a.player,2);
  stale.countDown();a.resumeIjkPreparationAfterRelease(stale);check(a.player.prepares==0&&old.prepares==0&&a.pendingIjkPrepareAfterRelease!=null);
  a.playerReleaseComplete.countDown();a.resumeIjkPreparationAfterRelease(a.playerReleaseComplete);check(a.player.prepares==1&&old.prepares==0);
  a=new ReleaseGateCheck();a.player=new IjkMediaPlayer();a.prepareIjkPlayerAfterRelease(a.player,1);a.finishing=true;a.playerReleaseComplete.countDown();a.resumeIjkPreparationAfterRelease(a.playerReleaseComplete);check(a.player.prepares==0);
  a=new ReleaseGateCheck();a.player=new IjkMediaPlayer();a.prepareIjkPlayerAfterRelease(a.player,1);a.channelBar.advance(2000);check(a.player.prepares==1&&a.pendingIjkPrepareAfterRelease==null);a.playerReleaseComplete.countDown();a.resumeIjkPreparationAfterRelease(a.playerReleaseComplete);check(a.player.prepares==1);
  a=new ReleaseGateCheck();a.player=new IjkMediaPlayer();a.playerReleaseComplete.countDown();a.prepareIjkPlayerAfterRelease(a.player,1);check(a.player.prepares==1&&a.channelBar.timers.isEmpty());
  a=new ReleaseGateCheck();AndroidMediaPlayer system=new AndroidMediaPlayer();a.player=system;
  a.prepareSystemPlayerAfterRelease(system,1,true);check(system.prepares==0&&system.binds==0);
  a.playerReleaseComplete.countDown();a.resumeIjkPreparationAfterRelease(a.playerReleaseComplete);
  check(system.prepares==1&&system.binds==1);a.channelBar.advance(3000);check(system.prepares==1);
  a=new ReleaseGateCheck();system=new AndroidMediaPlayer();a.player=system;
  a.prepareSystemPlayerAfterRelease(system,1,false);check(system.prepares==0&&system.binds==0);
  a.playerReleaseComplete.countDown();a.resumeIjkPreparationAfterRelease(a.playerReleaseComplete);
  check(system.prepares==1&&system.binds==0);
  check(PlaybackErrorReporting.calls==0);
  a=new ReleaseGateCheck();a.player=new IjkMediaPlayer();a.player.fail=true;a.playerReleaseComplete.countDown();a.prepareIjkPlayerAfterRelease(a.player,1);check(PlaybackErrorReporting.calls==1&&a.recoveries==1);
  a=new ReleaseGateCheck();system=new AndroidMediaPlayer();system.fail=true;a.player=system;a.playerReleaseComplete.countDown();a.prepareSystemPlayerAfterRelease(system,1,true);check(PlaybackErrorReporting.calls==2&&!a.lastSystemPlaybackError.isEmpty());
  a=new ReleaseGateCheck();system=new AndroidMediaPlayer();system.nativeIoFailure=true;a.player=system;
  a.playerReleaseComplete.countDown();a.prepareSystemPlayerAfterRelease(system,1,true);
  check(PlaybackErrorReporting.calls==3&&a.player==null&&!a.lastSystemPlaybackError.isEmpty()&&a.lastSystemPlaybackError.equals(a.playbackNotice));
  for(int route=1;route<=4;route++){
   a=new ReleaseGateCheck();system=new AndroidMediaPlayer();system.fail=true;a.player=system;a.route=route;
   a.playerReleaseComplete.countDown();a.prepareSystemPlayerAfterRelease(system,1,true);
   check(a.recoveredBy==route&&a.player==system&&a.playbackNotice.isEmpty());
  }
  Build.VERSION.SDK_INT=15;
  a=new ReleaseGateCheck();old=new IjkMediaPlayer();a.player=old;
  a.prepareIjkPlayerAfterRelease(old,1);a.channelBar.advance(2000);
  check(a.player==old&&old.prepares==0);
  a.channelBar.advance(6000);check(a.player==null&&old.prepares==0&&DECODER_RELEASE_TIMEOUT.equals(a.stopped));
  a=new ReleaseGateCheck();system=new AndroidMediaPlayer();a.player=system;
  a.prepareSystemPlayerAfterRelease(system,1,true);a.channelBar.advance(8000);
  check(a.player==null&&system.prepares==0&&system.binds==0&&DECODER_RELEASE_TIMEOUT.equals(a.stopped));
  a=new ReleaseGateCheck();old=new IjkMediaPlayer();a.player=old;a.playerReleaseComplete.countDown();
  a.memoryLow=true;a.prepareIjkPlayerAfterRelease(old,1);
  check(a.player==null&&old.prepares==0&&DECODE_MEMORY_LOW.equals(a.stopped));
  a=new ReleaseGateCheck();old=new IjkMediaPlayer();a.player=old;a.playerReleaseComplete.countDown();
  old.failAllocation=true;a.prepareIjkPlayerAfterRelease(old,1);
  check(a.player==null&&old.prepares==1&&DECODE_MEMORY_LOW.equals(a.stopped));
  a=new ReleaseGateCheck();old=new IjkMediaPlayer();a.player=old;
  old.sourceFps=12f;
  for(int second=1;second<=8;second++){
   old.frames+=12;
   check(!a.checkLegacySoftwareVideo(old,second*1000L,12f));
  }
  old.cachedMs=0;
  for(int second=9;second<=15;second++)check(!a.checkLegacySoftwareVideo(old,second*1000L,0f));
  old.cachedMs=1200;a.buffering=true;
  for(int second=16;second<=22;second++)check(!a.checkLegacySoftwareVideo(old,second*1000L,0f));
  a.buffering=false;a.playbackSpeed=0.5f;
  for(int second=23;second<=29;second++){
   old.frames+=6;
   check(!a.checkLegacySoftwareVideo(old,second*1000L,6f));
  }
  // A frozen frame count overrides a stale native FPS sample.
  for(int second=30;second<=34;second++)check(!a.checkLegacySoftwareVideo(old,second*1000L,12f));
  check(a.checkLegacySoftwareVideo(old,35000L,12f)&&a.player==null&&LEGACY_SOFTWARE_SLOW.equals(a.stopped));
  // Low-end devices may show fewer than half the source frames after buffering.
  for(int width:new int[]{640,960}){
   a=new ReleaseGateCheck();old=new IjkMediaPlayer();a.player=old;
   a.videoWidth=width;a.videoHeight=width*9/16;old.sourceFps=25f;
   for(int second=1;second<=30;second++){
    old.frames+=second%2==0?9:12;
    check(!a.checkLegacySoftwareVideo(old,second*1000L,0f));
   }
   // Don't include a long UI gap or buffering in the slow decode window.
   for(int second=31;second<=35;second++)check(!a.checkLegacySoftwareVideo(old,second*1000L,25f));
   check(!a.checkLegacySoftwareVideo(old,43000L,25f));
   a.buffering=true;check(!a.checkLegacySoftwareVideo(old,44000L,0f));
   a.buffering=false;
   for(int second=45;second<=57;second++){
    old.frames+=2;check(!a.checkLegacySoftwareVideo(old,second*1000L,25f));
   }
   old.frames+=2;check(a.checkLegacySoftwareVideo(old,58000L,25f));
  }
  a=new ReleaseGateCheck();old=new IjkMediaPlayer();a.player=old;
  a.videoWidth=1280;a.videoHeight=720;
  for(int second=1;second<=6;second++){
   old.frames+=10;check(!a.checkLegacySoftwareVideo(old,second*1000L,24f));
  }
  old.frames+=10;check(a.checkLegacySoftwareVideo(old,7000L,24f));
  System.out.println("PASS release races, native errors, ICS release timeout, low-memory exit and sustained video stall");
 }
}'''.replace('METHODS',methods)
with tempfile.TemporaryDirectory() as tmp:
 p=Path(tmp)/'ReleaseGateCheck.java';p.write_text(java,encoding='utf-8')
 subprocess.run(['javac','-encoding','UTF-8',str(p)],check=True)
 subprocess.run(['java','-cp',tmp,'ReleaseGateCheck'],check=True)
