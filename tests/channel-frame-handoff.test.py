"""Exercise production menu handoff and Surface retirement with controlled draw timing."""
from pathlib import Path
import os
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
src = (root / 'app/src/main/java/xiao/bu/tv/MainActivity.java').read_text(encoding='utf8')

def method(start, end):
    return src[src.index(start):src.index(end, src.index(start))]

methods = method('    private void switchBrowsingChannel(', '    private void cancelPendingChannelListSelection(')
methods += method('    private void prepareLegacyVideoSurface(', '    private DirectVideoView standbyVideoView')
methods += method('    private void finishPhoneSurfaceSwipe()', '    boolean isTelevisionDevice()')
methods += method('    private final Runnable advanceChannelSwipe =', '    private void animateSourceSwitch(')
methods += method('    private int profileSwitchIntent;', '    private void startChannelAfterProfile(')

observer = '''package android.view;
public class ViewTreeObserver {
 public interface OnPreDrawListener {boolean onPreDraw();}
 public OnPreDrawListener listener;
 public boolean isAlive(){return true;}
 public void addOnPreDrawListener(OnPreDrawListener value){listener=value;}
 public void removeOnPreDrawListener(OnPreDrawListener value){if(listener==value)listener=null;}
}'''
java = r'''import java.util.*;
class ViewGroup implements android.view.ViewParent {
 void removeView(FrameHandoffCheck.DirectVideoView v){v.detached=true;v.parent=null;}
}
class FrameLayout extends ViewGroup {
 static class LayoutParams {
  int width,height,gravity,leftMargin,topMargin,rightMargin,bottomMargin;
  LayoutParams(int w,int h,int g){width=w;height=h;gravity=g;}
  void setMargins(int l,int t,int r,int b){leftMargin=l;topMargin=t;rightMargin=r;bottomMargin=b;}
 }
 int indexOfChild(FrameHandoffCheck.DirectVideoView v){return 0;}
 void addView(FrameHandoffCheck.DirectVideoView v,int index,LayoutParams params){v.parent=this;v.params=params;}
}
class FrameHandoffCheck {
 static class WebSource {
  Runnable pending;
  boolean isPageVisible(){return false;}
  boolean canAnimateChannelSwipe(){return false;}
  boolean flushSharedProfile(Runnable done){pending=done;return true;}
  void nativeChannelSwipeReady(int id){}void cancelChannelSwipe(){}
 }
 static class EpgManager {static class Program {}}
 WebSource webSourceView;
 static class View {static final int VISIBLE=0,NO_ID=-1;}
 static class R {static class id {static final int video_surface=1;}}
 static class Build {static class VERSION {static int SDK_INT=19;}}
 static class JarChannelSource {static boolean matches(String url){return url.endsWith(".jar");}}
 static class JarRuntime {boolean visible(){return false;}boolean playingVod(){return false;}}
 JarRuntime jarChannelRuntime;
 static class WebLastFrame {
  boolean snapshot;int bound=-1;
  boolean active(){return snapshot;}boolean hasFrame(){return snapshot;}
  void nativeReady(int id){if(id==bound)clear();}void clear(){snapshot=false;bound=-1;}
  void bind(int id){bound=id;}
  void captureForSwitch(Runnable done){snapshot=true;done.run();}
  void captureForSwitch(DirectVideoView v,Runnable done){captureForSwitch(done);}
 }
 void ensureWebLastFrame(){if(webLastFrame==null)webLastFrame=new WebLastFrame();}
 WebLastFrame webLastFrame;
 static class PersonalBackground {int ready;void finishStartup(){ready++;}}
 PersonalBackground personalBackground=new PersonalBackground();
 Object legacyVideoSurface;boolean legacySurfaceIsIjk;
 static class DirectVideoView {
  Object getVideoSurface(){return this;}
  boolean covered,released,detached;float x,y;int cancels;
  ViewGroup parent=new FrameLayout();
  DirectVideoView(){}
  DirectVideoView(FrameHandoffCheck owner){}
  android.view.ViewParent getParent(){return parent;}
  FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(1280,720,17);
  FrameLayout.LayoutParams getLayoutParams(){return params;}
  void setId(int id){}void setClickable(boolean clicked){}
  void setOnClickListener(java.util.function.Consumer<DirectVideoView> click){}
  void releaseOutput(){released=true;}
  DirectVideoView animate(){return this;}void cancel(){cancels++;}
  void setFrameCovered(boolean value){covered=value;}
  boolean isFrameCovered(){return covered;}
  int getVisibility(){return View.VISIBLE;}
  boolean texture,eligible=true;
  boolean isTextureOutput(){return texture;}boolean hasReadyHdFrame(){return eligible&&!covered;}
  void setTranslationX(float value){x=value;}void setTranslationY(float value){y=value;}
 }
 static class Root {
  android.view.ViewTreeObserver observer=new android.view.ViewTreeObserver();List<Runnable> posts=new ArrayList<>(),timeouts=new ArrayList<>();
  int getWidth(){return 1280;}int getHeight(){return 720;}void invalidate(){}android.view.ViewTreeObserver getViewTreeObserver(){return observer;}
  boolean isShown(){return true;}
  void post(Runnable run){posts.add(run);}
  void postOnAnimation(Runnable run){if(Build.VERSION.SDK_INT<16)throw new AssertionError("No animation callbacks on ICS");post(run);}
  void postDelayed(Runnable run,long delay){timeouts.add(run);}
  void removeCallbacks(Runnable run){posts.remove(run);timeouts.remove(run);}
  void draw(){if(observer.listener!=null)observer.listener.onPreDraw();List<Runnable> next=new ArrayList<>(posts);posts.clear();for(Runnable run:next)run.run();}
 }
 static class Channel {String key,url="https://fixture.invalid/video";Channel(String key){this.key=key;}String sourceUrl(int index){return url;}}
 static class ChannelCatalog {
  static class Group {Channel[] channels={new Channel("A"),new Channel("B"),new Channel("C")};}
  static int wrapIndex(Channel[] channels,int i){return (i+channels.length)%channels.length;}
 }
 static class BrowseCursor {int selected;String selectedKey;}
 static class Ui {
  Runnable pending;
  void removeCallbacks(Runnable r){if(pending==r)pending=null;}
  void post(Runnable r){pending=r;}
  void postDelayed(Runnable r,long delay){pending=r;}
  void advance(){Runnable r=pending;pending=null;r.run();}
 }
 Root root=new Root();Ui channelBar=new Ui();ChannelCatalog.Group group=new ChannelCatalog.Group();
 DirectVideoView videoView=new DirectVideoView(),standbyVideoView,retiringVideoView,retainedVideoFrame;
 Channel quickChannel;
 int currentGroupIndex,browsingGroupIndex,currentChannelIndex,currentSourceIndex,playRequestId=10,concealedVideoRequestId=-1,channelSwitchRequestId=-1;
 boolean channelSwitchAnimating,channelSwitchEntering,menu=true,observedCoverAtClose,finishing,videoRenderingStarted,audioOnlyPlayback;
 boolean openingQuickChannel,multimediaSuspended,windowContentActive=true;
 int pendingCjsChannelIndex=2,begins;
 long systemVideoFrameDeadline=1500;
 float channelSwitchDirectionX,channelSwitchDirectionY;
 String remoteCatalogUrl="";int switches;
 Map<String,BrowseCursor> channelCursors=new HashMap<>();Runnable pendingChannelListSelection,finishGestureRebound=()->{};
 static class AppLog {static void i(String tag,String message){}}
 static final String TAG="test";static final Object GESTURE_SWITCH_EASING=new Object();
 boolean gestureReboundAnimating;
 boolean beginPhoneSurfaceSwipe(float x,float y){return false;}
 float fromY,toY;
 void setPlaybackLayerTranslation(float x,float y){videoView.x=x;videoView.y=y;}
 void animatePlaybackLayers(float x,float y,long duration,Object easing){fromY=videoView.y;toY=y;}
 android.view.ViewTreeObserver.OnPreDrawListener channelListSelectionDraw;
 void cancelPendingChannelListSelection(){pendingChannelListSelection=null;}
 ChannelCatalog.Group currentGroup(){return group;}
 void closeChannelList(boolean overlay){observedCoverAtClose=videoView.covered;menu=false;}
 String groupNavigationKey(ChannelCatalog.Group g){return "group";}String channelNavigationKey(Channel c){return c.key;}
 boolean isFinishing(){return finishing;}void applyClockLocation(){}
 boolean television;
 boolean isTelevisionDevice(){return television;}
 boolean isWebViewSource(String url){return url!=null&&url.startsWith("webview://");}
 boolean isAudioArtworkChannel(Channel c,int index){return false;}
 void openChannelList(){}void applyVideoDisplaySettings(DirectVideoView v){}void attachVideoSurfaceCallbacks(DirectVideoView v){}
 void switchChannel(int index){switches++;playRequestId++;videoRenderingStarted=false;concealIncomingChannel(playRequestId,clearsRetainedFrame(group.channels[index]));}
 boolean passwordAllowed=true;
 boolean requireGroupPassword(int group,int channel,boolean restore,Runnable resume){return passwordAllowed;}
 void resetPlaybackLayerImmediately(){videoView.x=videoView.y=0;}
 void invalidatePlaybackDebugInfo(){}
 void startChannelAfterProfile(int index,EpgManager.Program archive,String url,boolean fresh){begins++;}
 METHODS
 static int checks;
 static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
 public static void main(String[] args){
  FrameHandoffCheck a=new FrameHandoffCheck();a.passwordAllowed=false;a.switchBrowsingChannel(2);
  check(a.menu&&!a.videoView.covered&&a.switches==0,"Locked group changed outgoing presentation");
  a.passwordAllowed=true;a.videoRenderingStarted=true;a.switchBrowsingChannel(2);DirectVideoView retained=a.videoView;
  check(!a.observedCoverAtClose&&a.retainedVideoFrame==retained,"Menu close flashed before the new frame");
  check(a.switches==0&&!a.menu&&a.root.observer.listener==null,"Ordinary switch waited for a draw gate");
  a.revealIncomingChannel(10);check(a.retainedVideoFrame==retained,"Old callback cleared the retained frame");
  a.root.draw();check(a.switches==1&&!a.videoView.covered&&a.videoView==retained&&!retained.released,"Reusable output was covered or destroyed");
  a.revealIncomingChannel(a.playRequestId);check(a.retainedVideoFrame==retained,"Prepared event cleared the retained frame");
  a.videoRenderingStarted=true;a.revealIncomingChannel(a.playRequestId);check(a.retainedVideoFrame==null,"Decoded frame did not take ownership");
  a=new FrameHandoffCheck();a.videoRenderingStarted=true;retained=a.videoView;
  a.concealIncomingChannel(a.playRequestId,false);a.stageChannelOutput();
  check(a.videoView!=retained&&a.retainedVideoFrame==retained&&!retained.detached&&a.videoView.covered,
    "Legacy decoder must start on a separate output below the old picture");
  a.videoRenderingStarted=false;a.revealIncomingChannel(a.playRequestId);
  check(a.videoView.covered&&!retained.detached,"Preparation retired the outgoing Surface");
  a.videoRenderingStarted=true;a.revealIncomingChannel(a.playRequestId);
  check(!retained.detached&&!a.videoView.covered,"Incoming output needs a draw before the old Surface retires");
  a.concealIncomingChannel(a.playRequestId+1,false);
  check(retained.detached&&a.retainedVideoFrame==a.videoView,"Rapid selection orphaned the old Surface");
  a.root.draw();check(!a.videoView.detached,"A stale reveal retired the current Surface");
  for(boolean texture:new boolean[]{false,true}){
   Build.VERSION.SDK_INT=28;
   a=new FrameHandoffCheck();a.television=true;a.videoRenderingStarted=true;
   retained=a.videoView;retained.texture=texture;
   a.startChannel(1,null,null,false);
   check(a.begins==1&&a.webLastFrame==null&&!retained.covered,"Live TV switched to a UI bitmap before tuning");
   ++a.playRequestId;a.videoRenderingStarted=false;a.stageChannelOutput();
   DirectVideoView fresh=a.videoView;
   check(fresh!=retained&&!retained.covered&&!retained.released&&fresh.covered&&a.waitingForTvVideoFrame(100),
       "The original TV plane must stay visible until the new first frame");
   check(!a.waitingForTvVideoFrame(1500),"Missing frame event blocked the playback-clock fallback");
   a.concealIncomingChannel(++a.playRequestId,false);a.stageChannelOutput();
   check(a.videoView==fresh&&a.retainedVideoFrame==retained,"Rapid tune allocated another output");
   a.videoRenderingStarted=true;a.revealIncomingChannel(a.playRequestId-1);a.root.draw();
   check(!retained.detached&&fresh.covered,"Stale callback uncovered the pending surface");
   a.revealIncomingChannel(a.playRequestId);a.root.draw();
   check(!fresh.covered&&!fresh.released&&retained.detached&&!a.waitingForTvVideoFrame(200),"First frame did not replace the TV layer");
  }
  for(int skip=0;skip<5;skip++){
   a=new FrameHandoffCheck();a.videoRenderingStarted=true;a.television=skip!=0;
   retained=a.videoView;retained.eligible=skip!=1;a.channelSwitchAnimating=skip==2;a.openingQuickChannel=skip==3;
   if(skip==4){a.ensureWebLastFrame();a.webLastFrame.snapshot=true;}
   a.concealIncomingChannel(a.playRequestId,false);a.stageChannelOutput();
   check(a.videoView==retained&&!a.waitingForTvVideoFrame(100),"Unexpected output replacement for guard "+skip);
  }
  a=new FrameHandoffCheck();a.television=true;a.videoRenderingStarted=true;retained=a.videoView;
  a.concealIncomingChannel(a.playRequestId,false);a.stageChannelOutput();a.videoRenderingStarted=false;
  a.concealIncomingChannel(++a.playRequestId,true);
  check(retained.detached&&a.videoView.covered&&a.retainedVideoFrame==null,"A plugin inherited the staged TV picture");
  Build.VERSION.SDK_INT=15;
  for(boolean ijk:new boolean[]{false,true}){
   a=new FrameHandoffCheck();retained=a.videoView;
   a.legacyVideoSurface=retained;a.legacySurfaceIsIjk=ijk;
   a.prepareLegacyVideoSurface(ijk);
   check(a.videoView==retained,"ICS reopened the same output producer");
   a.prepareLegacyVideoSurface(!ijk);
   check(a.videoView!=retained&&a.videoView.covered&&a.retainedVideoFrame==retained,"ICS reused a producer across players");
   DirectVideoView next=a.videoView;a.prepareLegacyVideoSurface(!ijk);
   check(a.videoView==next,"Pending start replaced its incoming Surface again");
  }
  a=new FrameHandoffCheck();retained=a.videoView;retained.params.setMargins(1,2,3,4);
  a.retainedVideoFrame=retained;a.concealedVideoRequestId=a.playRequestId;a.stageIncomingSurface(retained);
  FrameLayout.LayoutParams layout=a.videoView.params;
  check(layout!=retained.params&&layout.width==1280&&layout.height==720&&layout.gravity==17
    &&layout.leftMargin==1&&layout.topMargin==2&&layout.rightMargin==3&&layout.bottomMargin==4,
    "ICS output replacement changed the picture geometry");
  a.videoRenderingStarted=true;a.revealIncomingChannel(a.playRequestId);
  check(!retained.detached&&!a.videoView.covered,"ICS revealed the surface too late or retired too early");
  a.root.timeouts.get(a.root.timeouts.size()-1).run();
  check(retained.detached&&retained.released&&!a.videoView.detached,"ICS did not retire only the outgoing output");
  Build.VERSION.SDK_INT=19;
  a=new FrameHandoffCheck();a.switchBrowsingChannel(1);Runnable stale=a.pendingChannelListSelection;
  a.switchBrowsingChannel(2);stale.run();check(a.switches==0&&a.videoView.covered,"Stale menu selection changed presentation");
  a.root.draw();check(a.switches==1&&a.currentChannelIndex==2&&a.videoView.covered,"Latest selection exposed outgoing output");
  a.videoRenderingStarted=true;a.revealIncomingChannel(a.playRequestId-1);check(a.videoView.covered,"Stale first frame unmasked latest request");
  a.revealIncomingChannel(a.playRequestId);check(!a.videoView.covered,"Latest first frame not revealed");
  for(int direction:new int[]{-1,1}){
   a=new FrameHandoffCheck();a.webSourceView=new WebSource();a.videoRenderingStarted=true;
   a.videoView.y=direction*180;a.beginChannelSwipe(0,direction);
   check(a.channelSwitchAnimating&&a.videoView.y==direction*180&&a.channelBar.pending==a.startChannelSwipeExit,
     "Releasing a live channel swipe snapped the dragged video back to center");
   a.channelSwitchRequestId=++a.playRequestId;a.concealIncomingChannel(a.playRequestId,false);
   DirectVideoView dragged=a.videoView;a.stageChannelOutput();
   check(a.videoView==dragged&&!dragged.covered,"Legacy swipe replaced or hid the output during its exit");
   a.videoRenderingStarted=false;a.channelBar.advance();
   check(a.fromY==direction*180&&a.toY==direction*720,"Legacy exit lost the finger position or direction");
   a.channelBar.advance();
   check(a.fromY==-direction*720&&a.toY==0&&a.videoView.covered,
     "Old picture re-entered from the opposite edge before the first new frame");
   a.videoRenderingStarted=true;a.revealIncomingChannel(a.playRequestId);
   check(!a.videoView.covered&&a.channelSwitchAnimating,"First frame interrupted the incoming animation");
   a.channelBar.advance();
   check(!a.channelSwitchAnimating&&a.videoView.y==0&&!a.videoView.released,"Swipe did not finish cleanly");
  }
  a=new FrameHandoffCheck();a.webSourceView=new WebSource();a.videoRenderingStarted=true;
  a.beginChannelSwipe(0,-1);a.abortChannelSwitchAnimation();
  check(a.channelBar.pending==null,"Cancelled swipe left a queued exit animation");
  a.videoView.x=-300;a.beginChannelSwipe(-1,0);
  check(!a.channelSwitchAnimating&&a.videoView.x==0,"Horizontal live source change lost its stationary frame");
  a=new FrameHandoffCheck();DirectVideoView outgoing=a.videoView,incoming=new DirectVideoView();
  a.videoView=incoming;a.standbyVideoView=outgoing;a.retiringVideoView=outgoing;
  a.channelSwitchAnimating=true;a.channelSwitchEntering=true;a.channelSwitchDirectionY=-1;a.channelSwitchRequestId=10;
  a.retainedVideoFrame=outgoing;incoming.covered=true;incoming.y=50;a.abortChannelSwitchAnimation();
  check(a.retainedVideoFrame==null,"Completed phone swipe retained a detached output");
  check(a.videoView==incoming&&outgoing.covered&&outgoing.released&&outgoing.detached&&a.standbyVideoView==null,"Retired output remained active");
  check(!incoming.released&&!incoming.detached,"Retirement destroyed incoming output");
  a=new FrameHandoffCheck();outgoing=a.videoView;incoming=new DirectVideoView();
  a.videoView=incoming;a.standbyVideoView=outgoing;a.retiringVideoView=outgoing;a.channelSwitchRequestId=-1;
  // Profile flush can outlive the swipe. Rolling back must retain the cover.
  a.concealIncomingChannel(a.playRequestId+1,true);check(!a.ownsChannelPresentation(a.playRequestId),"Outgoing webpage still owns a deferred selection");a.finishPhoneSurfaceSwipe();
  check(a.videoView==outgoing&&outgoing.covered&&!outgoing.released&&incoming.detached,"Delayed profile flush re-exposed previous source");
  a.videoRenderingStarted=true;a.revealIncomingChannel(a.playRequestId);check(outgoing.covered,"Delayed outgoing callback uncovered reused output");
  a.playRequestId++;a.concealIncomingChannel(a.playRequestId,true);check(a.ownsChannelPresentation(a.playRequestId),"Incoming document not accepted");a.videoRenderingStarted=false;a.revealIncomingChannel(a.playRequestId);
  check(outgoing.covered,"Page-ready cleared the target cover");
  a.videoRenderingStarted=true;a.revealIncomingChannel(a.playRequestId);check(!outgoing.covered,"Delayed target frame never revealed");
  a=new FrameHandoffCheck();outgoing=a.videoView;incoming=new DirectVideoView();
  a.videoView=incoming;a.standbyVideoView=outgoing;a.retiringVideoView=outgoing;a.channelSwitchRequestId=-1;
  a.finishPhoneSurfaceSwipe();check(a.videoView==outgoing&&!outgoing.covered&&!outgoing.released&&incoming.detached,"Retained cast rollback lost its active decoder");
  a=new FrameHandoffCheck();a.webSourceView=new WebSource();a.passwordAllowed=false;
  a.startChannel(2,new EpgManager.Program(),"archive",false);
  check(!a.videoView.covered&&a.root.timeouts.isEmpty()&&a.pendingCjsChannelIndex==2,
    "Waiting for a password interrupted the active playback");
  a.passwordAllowed=true;a.videoRenderingStarted=true;a.startChannel(2,null,null,false);
  check(a.webSourceView.pending!=null&&!a.videoView.covered&&a.retainedVideoFrame==a.videoView,
    "Ordinary profile flush waited for the screen or cleared the current frame");
  Runnable staleBegin=a.webSourceView.pending;
  a.group.channels[1].url="ntv-plugin://local/files.jar";
  a.ensureWebLastFrame();a.webLastFrame.snapshot=true;
  a.webSourceView.pending=null;
  a.startChannel(1,null,null,false);staleBegin.run();
  check(a.videoView.covered&&a.webSourceView.pending==null&&a.pendingCjsChannelIndex==-1,
    "Selection failed to cover the output or cancel the old plugin callback");
  check(a.begins==0&&a.retainedVideoFrame==null&&!a.webLastFrame.hasFrame(),"Plugin inherited a previous frame or deferred selection");
  Runnable deadline=a.root.timeouts.get(0);
  a.root.draw();check(a.webSourceView.pending!=null,"Profile flush did not start after draw");
  Runnable currentBegin=a.webSourceView.pending;
  deadline.run();check(a.webSourceView.pending==currentBegin,"Draw and deadline both started a flush");
  a.startChannel(1,null,null,false);currentBegin.run();
  check(a.begins==0,"Prior profile callback started playback after newer selection");
  a.root.timeouts.get(0).run();
  a.webSourceView.pending.run();
  check(a.begins==1&&a.root.observer.listener==null,"Missing pre-draw stalled the new playback");
  System.out.println("PASS "+checks+" frame ownership checks: retained picture, plugin clearing, password, draw deadline and stale callbacks");
 }
}'''.replace('METHODS', methods)
with tempfile.TemporaryDirectory() as folder:
    out = Path(folder)
    target = out / 'android/view/ViewTreeObserver.java'
    target.parent.mkdir(parents=True)
    target.write_text(observer, encoding='utf8')
    parent = out / 'android/view/ViewParent.java'
    parent.write_text('package android.view; public interface ViewParent {}', encoding='utf8')
    check = out / 'FrameHandoffCheck.java'
    check.write_text(java, encoding='utf8')
    jdk = Path(os.environ.get('JAVA_HOME', root / '.codex-tmp/jdk8/runtime/jdk8u504-b01')) / 'bin'
    subprocess.run([str(jdk / 'javac.exe'), '-encoding', 'UTF-8', '-d', folder, str(check), str(target), str(parent)], check=True)
    subprocess.run([str(jdk / 'java.exe'), '-cp', folder, 'FrameHandoffCheck'], check=True)
