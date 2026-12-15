package xiao.bu.channel.bl;

import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Collision-aware danmaku driven by the display clock and periodically aligned to media time. */
final class BlDanmaku extends View {
    interface Clock {long position();boolean running();float playbackRate();}

    private static final int SAMPLE_MS=144,STALL_MS=540,SEEK_JUMP_MS=1200;
    private static final int MAX_SPRITE_WIDTH=2048,MAX_SPRITE_PIXELS=768*1024;
    private static final int MAX_SCANS_PER_FRAME=80,MAX_NEW_PER_FRAME=4;
    private static final Method POST_ON_ANIMATION=method(View.class,"postOnAnimation",Runnable.class);
    private static final class Drawn {
        BlDanmakuData.Line line;
        float width,size,y,speed;
        Bitmap sprite;
        int padding;
        float baseline;
    }

    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outline=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint spritePaint=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Clock clock;
    private final BlDanmakuPacing pacing=new BlDanmakuPacing();
    private final BlUi ui;
    private final SharedPreferences prefs;
    private final List<Drawn> visible=new ArrayList<>();
    private List<BlDanmakuData.Line> lines=Collections.emptyList();
    private int next,maximum,alpha,weight,bottomInset,spritePixels;
    private long previous=-1,life;
    private float scale,area;
    private boolean enabled,active=true,attached,scheduled,top,bottom,live;
    private String[] blocked=new String[0];
    long drawnCount,animationFrames;

    private double nextSample,anchorTime,lastAdvance,framePosition,anchorPosition,velocity;
    private long lastSample=-1;
    private boolean animating,scheduledOnVsync;
    private final Runnable frame=this::advanceFrame;
    private final Object[] frameArgument={frame};
    private final DisplayClock displayClock=new DisplayClock();

    BlDanmaku(BlUi ui,Clock clock,SharedPreferences prefs){
        super(ui.context);
        this.ui=ui;this.clock=clock;this.prefs=prefs;
        setFocusable(false);
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeJoin(Paint.Join.ROUND);
        outline.setStrokeWidth(Math.max(1,ui.px(2)));
        configure();
    }

    private static Method method(Class<?> type,String name,Class<?>... params){
        try{return type.getMethod(name,params);}
        catch(Exception unavailable){return null;}
    }

    // Keep the plugin loadable on API 14–15, where Choreographer and postOnAnimation are absent.
    private static final class DisplayClock {
        private Object choreographer;
        private Method frameTime;
        DisplayClock(){
            try{
                Class<?> type=Class.forName("android.view.Choreographer");
                choreographer=type.getMethod("getInstance").invoke(null);
                frameTime=type.getMethod("getFrameTimeNanos");
            }catch(Exception unavailable){frameTime=null;}
        }
        double millis(boolean onVsync){
            if(onVsync&&frameTime!=null){
                try{return ((Long)frameTime.invoke(choreographer))/1000000d;}
                catch(Exception unavailable){frameTime=null;}
            }
            return System.nanoTime()/1000000d;
        }
    }

    private void advanceFrame(){
        scheduled=false;
        if(!enabled||!active||!attached)return;
        double now=displayClock.millis(scheduledOnVsync);
        if(now>=nextSample){
            nextSample=now+SAMPLE_MS;
            boolean playing=clock.running();
            if(live)animating=playing;
            else samplePosition(now,playing);
        }
        double position=live?(animating?SystemClock.elapsedRealtime():framePosition):Math.max(0,estimate(now));
        if(animating)animationFrames++;
        boolean moved=framePosition!=position;
        framePosition=position;
        if(previous<0||(next<lines.size()&&lines.get(next).at<=position))invalidate();
        else if(moved&&!visible.isEmpty())invalidateMovingLines(position);
        int delay=pacing.delay((long)now,animating&&moved&&!visible.isEmpty());
        // Keep checking the media clock during gaps without waking up for
        // every display refresh. Wake early enough for 2x playback.
        boolean gap=visible.isEmpty()&&(next>=lines.size()||lines.get(next).at-position>3*SAMPLE_MS);
        schedule(!animating||gap?SAMPLE_MS:delay);
    }

    // Include both ends of each motion path. Fixed comments only need a redraw
    // at expiry. Never clip a new line or a layout/seek invalidation.
    private void invalidateMovingLines(double position){
        int topEdge=getHeight(),bottomEdge=0;
        for(int i=0;i<visible.size();i++){
            Drawn item=visible.get(i);
            if((item.line.mode==4||item.line.mode==5)&&position-item.line.at<life)continue;
            if(item.sprite==null){invalidate();return;}
            float y=item.y-item.baseline;
            topEdge=Math.min(topEdge,(int)y-1);
            bottomEdge=Math.max(bottomEdge,(int)y+item.sprite.getHeight()+2);
        }
        if(bottomEdge>topEdge)invalidate(0,Math.max(0,topEdge),getWidth(),Math.min(getHeight(),bottomEdge));
    }

    private double estimate(double now){return anchorPosition+(now-anchorTime)*velocity;}

    private void samplePosition(double now,boolean playing){
        long sample=Math.max(0,clock.position());
        double estimated=estimate(now);
        boolean jumped=lastSample<0||Math.abs(sample-estimated)>=SEEK_JUMP_MS;
        if(jumped||sample>lastSample)lastAdvance=now;
        boolean moving=playing&&now-lastAdvance<STALL_MS;
        if(jumped){
            estimated=sample;
            previous=-1;
        }else if(!moving&&animating){
            estimated=framePosition;
        }
        lastSample=sample;
        anchorPosition=estimated;
        anchorTime=now;
        double rate=clock.playbackRate();
        double correction=Math.max(-rate*.05,Math.min(rate*.05,(sample-estimated)/2000));
        velocity=moving?rate+correction:0;
        animating=moving;
    }

    void videoSize(int width,int height){
        pacing.videoSize(android.os.Build.VERSION.SDK_INT,width,height);
    }

    void configure(){
        pacing.reset();
        enabled=prefs.getBoolean("dm_enabled",true);
        top=prefs.getBoolean("dm_top",true);
        bottom=prefs.getBoolean("dm_bottom",true);
        scale=Math.max(.6f,Math.min(1.8f,prefs.getFloat("dm_size",1)));
        area=Math.max(.25f,Math.min(1,prefs.getFloat("dm_area",.5f)));
        alpha=Math.round(Math.max(.2f,Math.min(1,prefs.getFloat("dm_alpha",.9f)))*255);
        outline.setColor(alpha<<24);
        life=(long)(8000/Math.max(.5f,Math.min(2,prefs.getFloat("dm_speed",1))));
        maximum=Math.max(8,Math.min(48,prefs.getInt("dm_density",24)));
        weight=prefs.getInt("dm_weight",0);
        blocked=prefs.getString("dm_block","").split("[,，\n]");
        for(int i=0;i<blocked.length;i++)blocked[i]=blocked[i].trim();
        restartLayout();
        setVisibility(enabled?VISIBLE:GONE);
        start();
    }

    void replaceLines(List<BlDanmakuData.Line> value){
        live=false;
        lines=value;
        restartLayout();
        start();
    }

    void updateLines(List<BlDanmakuData.Line> value){
        boolean hadRecentLines=previous>=0&&bound(Math.max(0,previous-life),false)<bound(previous,true);
        lines=value;
        if(previous>=0){
            next=hadRecentLines||!visible.isEmpty()?bound(previous,true):bound(Math.max(0,previous-life),false);
        }
        start();
    }

    private void restartLayout(){
        visible.clear();
        spritePixels=0;
        previous=-1;
        next=0;
    }

    void inset(int pixels){
        pixels=Math.max(ui.px(62),pixels);
        if(bottomInset==pixels)return;
        int change=pixels-bottomInset;
        bottomInset=pixels;
        for(Drawn item:visible)if(item.line.mode==4)item.y-=change;
        invalidate();
    }

    void addLive(List<BlDanmakuData.Line> batch){
        if(!live){live=true;lines=new ArrayList<>();restartLayout();}
        long now=SystemClock.elapsedRealtime();
        for(BlDanmakuData.Line line:batch){line.at=now;lines.add(line);}
        if(lines.size()>400){
            int remove=lines.size()-400;
            lines.subList(0,remove).clear();
            next=Math.max(0,next-remove);
        }
        start();
    }

    void enabled(boolean value){prefs.edit().putBoolean("dm_enabled",value).apply();configure();}
    boolean enabled(){return enabled;}
    int loaded(){return lines.size();}
    int visibleCount(){return visible.size();}

    private void schedule(int delay){
        if(scheduled||!enabled||!active||!attached)return;
        scheduled=true;
        scheduledOnVsync=false;
        if(delay==0&&POST_ON_ANIMATION!=null){
            try{
                POST_ON_ANIMATION.invoke(this,frameArgument);
                scheduledOnVsync=true;
                return;
            }catch(Exception unavailable){/* Use the View handler on older implementations. */}
        }
        postDelayed(frame,delay==0?16:delay);
    }

    // A quality switch keeps the same timeline. Freeze visible sprites while the
    // decoder is replaced, instead of rebuilding the previous eight seconds.
    void holdPosition(long at){
        if(live||previous<0||Math.abs(at-previous)>=SEEK_JUMP_MS){
            resync();
            return;
        }
        framePosition=anchorPosition=lastSample=at;
        velocity=0;
        animating=false;
        nextSample=0;
    }

    void resync(){
        lastSample=-1;
        nextSample=0;
        restartLayout();
        start();
    }

    void active(boolean value){active=value;if(value)nextSample=0;start();}
    void start(){
        if(active&&enabled&&attached){
            if(!scheduled)schedule(0);
        }else{
            removeCallbacks(frame);
            scheduled=false;
        }
        invalidate();
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();attached=true;start();}
    @Override protected void onDetachedFromWindow(){
        attached=false;removeCallbacks(frame);scheduled=false;super.onDetachedFromWindow();
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){
        super.onSizeChanged(w,h,oldw,oldh);restartLayout();
    }

    private int bound(long at,boolean after){
        int low=0,high=lines.size();
        while(low<high){
            int mid=(low+high)/2;
            long time=lines.get(mid).at;
            if(time<at||(after&&time==at))low=mid+1;else high=mid;
        }
        return low;
    }

    private boolean allowed(BlDanmakuData.Line line){
        if(line.weight<weight||line.mode==4&&!bottom||line.mode==5&&!top)return false;
        for(String word:blocked)if(!word.isEmpty()&&line.text.contains(word))return false;
        return true;
    }

    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);
        if(!enabled)return;
        double now=framePosition;
        if(previous<0||now-previous>3000){
            restartLayout();
            next=bound(Math.max(0,(long)now-life),false);
        }
        previous=(long)now;
        int bottomEdge=getHeight()-bottomInset;
        for(int i=visible.size()-1;i>=0;i--){
            Drawn item=visible.get(i);
            if(now-item.line.at>=life||item.y<item.size||item.y>bottomEdge){
                if(item.sprite!=null)spritePixels-=item.sprite.getWidth()*item.sprite.getHeight();
                visible.remove(i);
            }
        }
        admitLines(now,bottomEdge);
        for(int i=0;i<visible.size();i++){
            Drawn item=visible.get(i);
            int mode=item.line.mode;
            double elapsed=Math.max(0,now-item.line.at);
            float x=mode==4||mode==5?(getWidth()-item.width)/2:
                    mode==6?-item.width+item.speed*(float)elapsed:getWidth()-item.speed*(float)elapsed;
            if(item.sprite!=null){
                canvas.drawBitmap(item.sprite,x-item.padding,item.y-item.baseline,spritePaint);
            }else{
                drawText(canvas,item,x,item.y);
            }
            drawnCount++;
        }
    }

    private void admitLines(double now,int bottomEdge){
        float row=ui.px(40)*scale;
        int lanes=Math.max(1,(int)((Math.min(getHeight()*area,bottomEdge)-ui.px(32))/row));
        int scanned=0,created=0;
        while(next<lines.size()&&lines.get(next).at<=now&&scanned++<MAX_SCANS_PER_FRAME&&created<MAX_NEW_PER_FRAME){
            if(visible.size()>=maximum){
                next=bound((long)now,true);
                return;
            }
            BlDanmakuData.Line line=lines.get(next++);
            if(now-line.at>=life||!allowed(line))continue;
            float size=ui.px(Math.max(16,Math.min(36,line.size)))*scale;
            paint.setTextSize(size);
            float width=paint.measureText(line.text),speed=(getWidth()+width)/life;
            for(int lane=0;lane<lanes;lane++){
                float y=line.mode==4?bottomEdge-lane*row:(lane+1)*row;
                if(y<size||y>bottomEdge||!laneFree(line,y,speed,row,now))continue;
                Drawn item=new Drawn();
                item.line=line;item.size=size;item.width=width;item.speed=speed;item.y=y;
                buildSprite(item);
                visible.add(item);
                created++;
                break;
            }
        }
    }

    private boolean laneFree(BlDanmakuData.Line line,float y,float speed,float row,double now){
        for(int i=0;i<visible.size();i++){
            Drawn old=visible.get(i);
            if(Math.abs(old.y-y)>=row)continue;
            if(line.mode>=4||old.line.mode>=4)return false;
            double oldElapsed=now-old.line.at;
            double gap=old.speed*oldElapsed-old.width-speed*(now-line.at)-ui.px(24);
            if(gap<0||(speed>old.speed&&gap/(speed-old.speed)<life-oldElapsed))return false;
        }
        return true;
    }

    private void buildSprite(Drawn item){
        int padding=(int)Math.ceil(outline.getStrokeWidth())+2;
        float baseline=padding-paint.ascent();
        int width=(int)Math.ceil(item.width)+2*padding;
        int height=(int)Math.ceil(baseline+paint.descent())+padding;
        // Cache only visible text, with a hard memory limit for old TVs and large font settings.
        if(width>MAX_SPRITE_WIDTH||width*height>MAX_SPRITE_PIXELS-spritePixels)return;
        item.sprite=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
        item.sprite.setDensity(Bitmap.DENSITY_NONE);
        item.padding=padding;
        item.baseline=baseline;
        drawText(new Canvas(item.sprite),item,padding,baseline);
        spritePixels+=width*height;
    }

    private void drawText(Canvas canvas,Drawn item,float x,float y){
        paint.setTextSize(item.size);
        outline.setTextSize(item.size);
        paint.setColor((item.line.color&0x00ffffff)|(alpha<<24));
        canvas.drawText(item.line.text,x,y,outline);
        canvas.drawText(item.line.text,x,y,paint);
    }

    void close(){active=false;removeCallbacks(frame);scheduled=false;restartLayout();lines=Collections.emptyList();}
}
