"""Exercise production EPG cache boundaries and spinner scheduling with deterministic clocks."""
import os, subprocess, tempfile
from pathlib import Path

root = Path(__file__).resolve().parents[1]
epg = (root/'app/src/main/java/xiao/bu/tv/EpgManager.java').read_text(encoding='utf-8')
cache = epg[epg.index('    static final class CurrentProgram {'):epg.index('    String logoFor(')]
spinner = (root/'app/src/main/java/xiao/bu/tv/LoadingSpinnerView.java').read_text(encoding='utf-8')
files = {
 'xiao/bu/tv/EpgManager.java': '''package xiao.bu.tv;import java.util.*;
 class Channel {}
 class EpgManager {
  static class Program {long startMillis,stopMillis;String title;Program(long a,long b,String t){startMillis=a;stopMillis=b;title=t;}boolean isPlaying(long n){return n>=startMillis&&n<stopMillis;}}
  static class Guide {final Object revision=new Object();Map<Channel,List<Program>> items=new HashMap<>();}
  Guide guide=new Guide(),preview;static int lookups;
  String currentProgramPlaceholder(){return "暂无当前节目";}
  static List<Program> displayPrograms(Guide priority,Guide g,Channel c,long now){
   lookups++;List<Program> p=(priority==null?g:priority).items.get(c);return p==null?Collections.<Program>emptyList():p;}
 CACHE
 }'''.replace('CACHE', cache),
 'android/content/Context.java': 'package android.content;public class Context {}',
 'android/util/AttributeSet.java': 'package android.util;public interface AttributeSet {}',
 'android/os/SystemClock.java': 'package android.os;public class SystemClock {public static long uptimeMillis(){return 1234;}}',
 'android/graphics/Paint.java': '''package android.graphics;public class Paint {public static final int ANTI_ALIAS_FLAG=1;
 public enum Style {STROKE}public enum Cap {ROUND}public Paint(int f){}public void setStyle(Style s){}public void setStrokeCap(Cap c){}public void setColor(int c){}public void setStrokeWidth(float s){}}''',
 'android/graphics/Color.java': 'package android.graphics;public class Color {public static final int WHITE=-1;}',
 'android/graphics/RectF.java': 'package android.graphics;public class RectF {public void set(float a,float b,float c,float d){}}',
 'android/graphics/Canvas.java': 'package android.graphics;public class Canvas {public void drawOval(RectF r,Paint p){}public void drawArc(RectF r,float a,float b,boolean c,Paint p){}}',
 'android/view/View.java': '''package android.view;import java.util.*;import android.content.*;import android.util.*;import android.graphics.*;
 public class View {public static final int VISIBLE=0,GONE=8;public boolean shown=true;public int window=0,draws;public ArrayList<Runnable> queue=new ArrayList<>();
 public View(Context c,AttributeSet a){}public void invalidate(){draws++;}public int getWidth(){return 30;}public int getHeight(){return 30;}
 public boolean isShown(){return shown;}public int getWindowVisibility(){return window;}
 public boolean postDelayed(Runnable r,long d){queue.add(r);return true;}public boolean removeCallbacks(Runnable r){return queue.removeIf(x->x==r);}
 protected void onDraw(Canvas c){}protected void onAttachedToWindow(){}protected void onDetachedFromWindow(){}protected void onVisibilityChanged(View v,int n){}protected void onWindowVisibilityChanged(int n){}
 }''',
 'xiao/bu/tv/LoadingSpinnerView.java': spinner,
 'xiao/bu/tv/Check.java': '''package xiao.bu.tv;import java.util.*;import android.content.*;import android.graphics.*;import android.view.*;
 public class Check {
 static void ok(boolean v,String m){if(!v)throw new AssertionError(m);}
 static void visible(LoadingSpinnerView r,boolean v){r.shown=v;r.onVisibilityChanged(r,v?View.VISIBLE:View.GONE);}
 static void window(LoadingSpinnerView r,int v){r.window=v;r.onWindowVisibilityChanged(v);}
 public static void main(String[] args){
  Channel c=new Channel(),other=new Channel();EpgManager m=new EpgManager();
  m.guide.items.put(c,Arrays.asList(new EpgManager.Program(100,200,"A"),new EpgManager.Program(150,250,"overlap"),new EpgManager.Program(300,400,"B")));
  EpgManager.CurrentProgram x=new EpgManager.CurrentProgram();
  ok(x.titleFor(m,c,99).equals("暂无当前节目"),"before programme");ok(x.titleFor(m,c,100).equals("A"),"start inclusive");
  int before=EpgManager.lookups;for(int n=0;n<10000;n++)ok(x.titleFor(m,c,180).equals("A"),"overlap preserves first active");
  ok(EpgManager.lookups==before,"warm row rescanned guide");
  ok(x.titleFor(m,c,200).equals("overlap"),"stop exclusive");ok(x.titleFor(m,c,250).equals("暂无当前节目"),"gap");
  ok(x.titleFor(m,c,300).equals("B"),"gap ends at exact start");ok(x.titleFor(m,c,400).equals("暂无当前节目"),"after final programme");
  ok(x.titleFor(m,c,120).equals("A"),"clock moves backwards");
  m.guide=new EpgManager.Guide();m.guide.items.put(c,Arrays.asList(new EpgManager.Program(100,500,"refreshed")));
  ok(x.titleFor(m,c,130).equals("refreshed"),"refresh invalidates cache");
  m.preview=new EpgManager.Guide();m.preview.items.put(c,Arrays.asList(new EpgManager.Program(100,500,"preview")));
  ok(x.titleFor(m,c,130).equals("preview"),"new preview invalidates warm row");m.preview=null;
  ok(x.titleFor(m,c,130).equals("refreshed"),"finished preview restores full guide");ok(x.titleFor(m,other,130).equals("暂无当前节目"),"recycled row changed channel");
  EpgManager second=new EpgManager();ok(x.titleFor(second,c,130).equals("暂无当前节目"),"manager changed");ok(x.titleFor(null,c,130).equals(""),"disabled EPG");
  LoadingSpinnerView r=new LoadingSpinnerView(new Context());r.onDraw(new Canvas());ok(r.queue.isEmpty(),"unattached spinner scheduled");r.onAttachedToWindow();ok(r.queue.size()==1,"attached starts one callback");
  for(int n=0;n<20;n++){r.onDraw(new Canvas());r.queue.remove(0).run();ok(r.queue.size()==1,"duplicate callback");}
  window(r,View.GONE);ok(r.queue.isEmpty(),"background window retained callback");r.onDraw(new Canvas());ok(r.queue.isEmpty(),"background draw restarted callback");
  window(r,View.VISIBLE);ok(r.queue.size()==1,"foreground did not restart");visible(r,false);ok(r.queue.isEmpty(),"hidden parent retained callback");
  visible(r,true);ok(r.queue.size()==1,"parent reveal did not restart");r.onDetachedFromWindow();r.onDraw(new Canvas());ok(r.queue.isEmpty(),"detached retained callback");
  r.onAttachedToWindow();ok(r.queue.size()==1,"reattach did not restart");
  System.out.println("PASS 10000 warm EPG lookups without rescanning; boundaries/overlap/clock/refresh/recycling; spinner visibility/window/detach and single callback");
 }
 }'''
}
with tempfile.TemporaryDirectory(prefix='ntv-ui-perf-') as temp:
    out = Path(temp)
    for name, value in files.items():
        p=out/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(value,encoding='utf-8')
    jdk=Path(os.environ.get('JAVA_HOME',root/'.codex-tmp/jdk8/runtime/jdk8u504-b01'))/'bin'
    subprocess.run([str(jdk/'javac.exe'),'-encoding','UTF-8','-d',temp]+[str(out/name) for name in files],check=True)
    subprocess.run([str(jdk/'java.exe'),'-cp',temp,'xiao.bu.tv.Check'],check=True)
