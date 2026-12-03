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
methods += method('    private void finishPhoneSurfaceSwipe()', '    private boolean isTelevisionDevice()')
methods += method('    private boolean isWaitingForIncomingFrame(', '    private void animateSourceSwitch(')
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
class FrameHandoffCheck {
 static class WebSource {
  Runnable pending;
  boolean isPageVisible(){return false;}
  boolean flushSharedProfile(Runnable done){pending=done;return true;}
  void nativeChannelSwipeReady(int id){}void cancelChannelSwipe(){}
 }
 static class EpgManager {static class Program {}}
 WebSource webSourceView;
 static class WebLastFrame {boolean active(){return false;}void nativeReady(int id){}void conceal(){}void bind(int id){}}
 void ensureWebLastFrame(){if(webLastFrame==null)webLastFrame=new WebLastFrame();}
 WebLastFrame webLastFrame;
 static class PersonalBackground {int ready;void finishStartup(){ready++;}}
 PersonalBackground personalBackground=new PersonalBackground();
 static class DirectVideoView {
  boolean covered,released,detached;float x,y;int cancels;
  ViewGroup parent=new ViewGroup();
  android.view.ViewParent getParent(){return parent;}
  void releaseOutput(){released=true;}
  DirectVideoView animate(){return this;}void cancel(){cancels++;}
  void setFrameCovered(boolean value){covered=value;}
  void setTranslationX(float value){x=value;}void setTranslationY(float value){y=value;}
 }
 static class Root {
  android.view.ViewTreeObserver observer=new android.view.ViewTreeObserver();List<Runnable> posts=new ArrayList<>(),timeouts=new ArrayList<>();
  int getWidth(){return 1280;}void invalidate(){}android.view.ViewTreeObserver getViewTreeObserver(){return observer;}
  boolean isShown(){return true;}
  void post(Runnable run){posts.add(run);}
  void postDelayed(Runnable run,long delay){timeouts.add(run);}
  void removeCallbacks(Runnable run){posts.remove(run);timeouts.remove(run);}
  void draw(){if(observer.listener!=null)observer.listener.onPreDraw();List<Runnable> next=new ArrayList<>(posts);posts.clear();for(Runnable run:next)run.run();}
 }
 static class Channel {String key;Channel(String key){this.key=key;}}
 static class ChannelCatalog {
  static class Group {Channel[] channels={new Channel("A"),new Channel("B"),new Channel("C")};}
  static int wrapIndex(Channel[] channels,int i){return (i+channels.length)%channels.length;}
 }
 static class BrowseCursor {int selected;String selectedKey;}
 static class Ui {void removeCallbacks(Runnable r){}}
 Root root=new Root();Ui channelBar=new Ui();ChannelCatalog.Group group=new ChannelCatalog.Group();
 DirectVideoView videoView=new DirectVideoView(),standbyVideoView,retiringVideoView;
 int currentGroupIndex,browsingGroupIndex,currentChannelIndex,playRequestId=10,concealedVideoRequestId=-1,channelSwitchRequestId=-1;
 boolean channelSwitchAnimating,channelSwitchEntering,menu=true,observedCoverAtClose,finishing,videoRenderingStarted,audioOnlyPlayback;
 boolean openingQuickChannel,multimediaSuspended,windowContentActive=true;
 int pendingCjsChannelIndex=2,begins;
 float channelSwitchDirectionX,channelSwitchDirectionY;
 String remoteCatalogUrl="";int switches;
 Map<String,BrowseCursor> channelCursors=new HashMap<>();Runnable pendingChannelListSelection,advanceChannelSwipe=()->{};
 android.view.ViewTreeObserver.OnPreDrawListener channelListSelectionDraw;
 void cancelPendingChannelListSelection(){pendingChannelListSelection=null;}
 ChannelCatalog.Group currentGroup(){return group;}
 void closeChannelList(boolean overlay){observedCoverAtClose=videoView.covered;menu=false;}
 String groupNavigationKey(ChannelCatalog.Group g){return "group";}String channelNavigationKey(Channel c){return c.key;}
 boolean isFinishing(){return finishing;}void applyClockLocation(){}
 void switchChannel(int index){switches++;playRequestId++;videoRenderingStarted=false;concealIncomingChannel(playRequestId);}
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
  a.passwordAllowed=true;a.switchBrowsingChannel(2);DirectVideoView retained=a.videoView;
  check(a.observedCoverAtClose&&a.videoView.covered,"Menu close exposed old queued pixels");
  check(a.switches==0&&!a.menu,"Decoder work ran before closing draw");
  a.videoRenderingStarted=true;a.revealIncomingChannel(10);check(a.videoView.covered,"Old callback exposed outgoing pixels");
  a.root.draw();check(a.switches==1&&a.videoView.covered&&a.videoView==retained&&!retained.released,"Reusable output was exposed or destroyed");
  a.revealIncomingChannel(a.playRequestId);check(a.videoView.covered,"DOM/prepared event exposed old Surface");
  a.videoRenderingStarted=true;a.revealIncomingChannel(a.playRequestId);check(!a.videoView.covered,"Incoming decoded frame stayed hidden");
  a=new FrameHandoffCheck();a.switchBrowsingChannel(1);Runnable stale=a.pendingChannelListSelection;
  a.switchBrowsingChannel(2);stale.run();check(a.switches==0&&a.videoView.covered,"Stale menu selection changed presentation");
  a.root.draw();check(a.switches==1&&a.currentChannelIndex==2&&a.videoView.covered,"Latest selection exposed outgoing output");
  a.videoRenderingStarted=true;a.revealIncomingChannel(a.playRequestId-1);check(a.videoView.covered,"Stale first frame unmasked latest request");
  a.revealIncomingChannel(a.playRequestId);check(!a.videoView.covered,"Latest first frame not revealed");
  a=new FrameHandoffCheck();DirectVideoView outgoing=a.videoView,incoming=new DirectVideoView();
  a.videoView=incoming;a.standbyVideoView=outgoing;a.retiringVideoView=outgoing;
  a.channelSwitchAnimating=true;a.channelSwitchEntering=true;a.channelSwitchDirectionY=-1;a.channelSwitchRequestId=10;
  incoming.covered=true;incoming.y=50;a.abortChannelSwitchAnimation();
  check(a.videoView==incoming&&outgoing.covered&&outgoing.released&&outgoing.detached&&a.standbyVideoView==null,"Retired output remained active");
  check(!incoming.released&&!incoming.detached,"Retirement destroyed incoming output");
  a=new FrameHandoffCheck();outgoing=a.videoView;incoming=new DirectVideoView();
  a.videoView=incoming;a.standbyVideoView=outgoing;a.retiringVideoView=outgoing;a.channelSwitchRequestId=-1;
  // Profile flush can outlive the swipe. Rolling back must retain the cover.
  a.concealIncomingChannel(a.playRequestId+1);check(!a.ownsChannelPresentation(a.playRequestId),"Outgoing webpage still owns a deferred selection");a.finishPhoneSurfaceSwipe();
  check(a.videoView==outgoing&&outgoing.covered&&!outgoing.released&&incoming.detached,"Delayed profile flush re-exposed previous source");
  a.videoRenderingStarted=true;a.revealIncomingChannel(a.playRequestId);check(outgoing.covered,"Delayed outgoing callback uncovered reused output");
  a.playRequestId++;a.concealIncomingChannel(a.playRequestId);check(a.ownsChannelPresentation(a.playRequestId),"Incoming document not accepted");a.videoRenderingStarted=false;a.revealIncomingChannel(a.playRequestId);
  check(outgoing.covered,"Page-ready cleared the target cover");
  a.videoRenderingStarted=true;a.revealIncomingChannel(a.playRequestId);check(!outgoing.covered,"Delayed target frame never revealed");
  a=new FrameHandoffCheck();outgoing=a.videoView;incoming=new DirectVideoView();
  a.videoView=incoming;a.standbyVideoView=outgoing;a.retiringVideoView=outgoing;a.channelSwitchRequestId=-1;
  a.finishPhoneSurfaceSwipe();check(a.videoView==outgoing&&!outgoing.covered&&!outgoing.released&&incoming.detached,"Retained cast rollback lost its active decoder");
  a=new FrameHandoffCheck();a.webSourceView=new WebSource();a.passwordAllowed=false;
  a.startChannel(2,new EpgManager.Program(),"archive",false);
  check(!a.videoView.covered&&a.root.timeouts.isEmpty()&&a.pendingCjsChannelIndex==2,
    "Waiting for a password interrupted the active playback");
  a.passwordAllowed=true;a.startChannel(2,null,null,false);
  check(a.videoView.covered&&a.webSourceView.pending==null&&a.pendingCjsChannelIndex==-1,
    "Selection failed to cover the output or cancel the old plugin callback");
  Runnable deadline=a.root.timeouts.get(0);
  a.root.draw();check(a.webSourceView.pending!=null,"Profile flush did not start after draw");
  Runnable staleBegin=a.webSourceView.pending;
  deadline.run();check(a.webSourceView.pending==staleBegin,"Draw and deadline both started a flush");
  a.startChannel(1,null,null,false);staleBegin.run();
  check(a.begins==0,"Prior profile callback started playback after newer selection");
  a.root.timeouts.get(0).run();
  a.webSourceView.pending.run();
  check(a.begins==1&&a.root.observer.listener==null,"Missing pre-draw stalled the new playback");
  System.out.println("PASS "+checks+" frame ownership checks: menu/source isolation, password, draw deadline, stale callbacks and retained cast");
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
