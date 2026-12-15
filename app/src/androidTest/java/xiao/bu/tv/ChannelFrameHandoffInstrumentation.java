package xiao.bu.tv;

import android.app.Instrumentation;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.json.JSONArray;
import org.json.JSONObject;

/** Fixture base provides live0/1/2.m3u8 with red/green/blue video;
 * channel 2's manifest is delayed so the outgoing frame can be sampled. */
public final class ChannelFrameHandoffInstrumentation extends Instrumentation {
    private volatile MainActivity activity;
    private Bundle args;
    private String base, fixtureRun;
    private int checks;
    public void onCreate(Bundle args){super.onCreate(args);this.args=args;start();}
    @Override public void callActivityOnCreate(Activity created,Bundle state){
        if(created instanceof MainActivity)created.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                |WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON|WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        super.callActivityOnCreate(created,state);
    }
    @Override public void callActivityOnResume(Activity resumed){
        super.callActivityOnResume(resumed);
        if(resumed instanceof MainActivity)activity=(MainActivity)resumed;
    }
    private Object get(String name)throws Exception{
        Field field=MainActivity.class.getDeclaredField(name);field.setAccessible(true);return field.get(activity);
    }
    private void set(String name,Object value)throws Exception{
        Field field=MainActivity.class.getDeclaredField(name);field.setAccessible(true);field.set(activity,value);
    }
    private Object call(String name,Class<?>[] types,Object... values)throws Exception{
        Method method=MainActivity.class.getDeclaredMethod(name,types);method.setAccessible(true);return method.invoke(activity,values);
    }
    private interface Work {void run()throws Exception;}
    private interface Condition {boolean get()throws Exception;}
    private void main(Work work)throws Exception{
        Throwable[] error={null};runOnMainSync(()->{try{work.run();}catch(Throwable e){error[0]=e;}});
        if(error[0]!=null)throw new AssertionError(error[0]);
    }
    private void check(boolean value,String reason){checks++;if(!value)throw new AssertionError(reason);}
    private void until(Condition condition,String message)throws Exception{
        long end=SystemClock.elapsedRealtime()+20000;
        while(!condition.get()&&SystemClock.elapsedRealtime()<end)SystemClock.sleep(30);
        check(condition.get(),message);
    }
    private void ready(int channel)throws Exception{
        until(()->(Integer)get("currentChannelIndex")==channel&&(Boolean)get("prepared")
                &&(Boolean)get("videoRenderingStarted")&&get("catchupProgram")==null
                &&liveUrl(channel).equals(get("activePlayerStreamUrl")),"Target first frame missing: "+channel);
        SystemClock.sleep(180);
        Bundle progress=new Bundle();progress.putString("stream","First frame: channel "+channel+"\n");sendStatus(0,progress);
    }
    private String liveUrl(int channel){return base+"live"+channel+".m3u8?frameRun="+fixtureRun;}
    private void touch(int action,long down,float x,float y)throws Exception{
        View root=(View)get("root");int[] at=new int[2];main(()->root.getLocationOnScreen(at));
        MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,at[0]+x*root.getWidth(),at[1]+y*root.getHeight(),0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);sendPointerSync(event);event.recycle();
    }
    private void swipe(boolean up)throws Exception{
        long down=SystemClock.uptimeMillis();float begin=up?.7f:.3f,delta=up?-.35f:.35f;
        touch(MotionEvent.ACTION_DOWN,down,.8f,begin);
        for(int i=1;i<=6;i++){touch(MotionEvent.ACTION_MOVE,down,.8f,begin+delta*i/6);SystemClock.sleep(18);}
        touch(MotionEvent.ACTION_UP,down,.8f,begin+delta);
    }
    private int videoPixel()throws Exception{
        DirectVideoView video=(DirectVideoView)get("videoView");int[] point=new int[2];main(()->video.getLocationOnScreen(point));
        Bitmap screen=getUiAutomation().takeScreenshot();check(screen!=null,"Screenshot unavailable");
        try{return screen.getPixel(Math.min(screen.getWidth()-1,Math.max(0,point[0]+video.getWidth()*2/5)),
                Math.min(screen.getHeight()-1,Math.max(0,point[1]+video.getHeight()*3/10)));}
        finally{screen.recycle();}
    }
    private void expectVideoColor(int channel, String context)throws Exception{
        int color=videoPixel();
        check(matchesColor(color,channel),context+": "+Integer.toHexString(color));
    }
    private static boolean matchesColor(int color,int channel){
        int[] rgb={Color.red(color),Color.green(color),Color.blue(color)};
        return rgb[channel]>rgb[(channel+1)%3]+65&&rgb[channel]>rgb[(channel+2)%3]+65;
    }
    private void watchHandoff(int outgoing,int incoming,String label)throws Exception{
        long started=SystemClock.elapsedRealtime(),deadline=started+12000;
        int samples=0;
        while(SystemClock.elapsedRealtime()<deadline){
            int color=videoPixel();
            samples++;
            if(matchesColor(color,incoming)){
                long firstPicture=SystemClock.elapsedRealtime()-started;
                for(int i=0;i<3;i++){
                    SystemClock.sleep(38);
                    expectVideoColor(incoming,label+" after the new frame");
                }
                Bundle progress=new Bundle();
                progress.putString("stream",label+": "+samples+" composed frames, new picture at "
                        +firstPicture+" ms\n");
                sendStatus(0,progress);
                return;
            }
            check(matchesColor(color,outgoing),label+" blank/wrong frame at "
                    +(SystemClock.elapsedRealtime()-started)+" ms: "+Integer.toHexString(color));
        }
        throw new AssertionError(label+" did not present the incoming video");
    }
    private void choose(int channel)throws Exception{
        int outgoing=getInt("currentChannelIndex");
        boolean outgoingReady=(Boolean)get("videoRenderingStarted");
        main(()->{
            call("openChannelList",new Class[]{boolean.class},false);
            check(!(Boolean)get("channelSwitchAnimating")&&get("retiringVideoView")==null,"Menu inherited running swipe");
            DirectVideoView spare=(DirectVideoView)get("standbyVideoView");
            if(spare!=null)check(spare.isFrameCovered(),"Retired Surface still shows an older channel");
            call("switchBrowsingChannel",new Class[]{int.class},channel);
            check((Integer)get("concealedVideoRequestId")==getInt("playRequestId"),"Closing draw has wrong cover owner");
        });
        if(channel==2&&outgoingReady)watchHandoff(outgoing,channel,"Channel list switch");
        ready(channel);check(!((DirectVideoView)get("videoView")).isFrameCovered(),"Target frame remained concealed");
        expectVideoColor(channel,"Wrong target frame");
    }
    private void choosePlugin()throws Exception{
        main(()->{
            call("openChannelList",new Class[]{boolean.class},false);
            call("switchBrowsingChannel",new Class[]{int.class},3);
            check(((DirectVideoView)get("videoView")).isFrameCovered(),"Plugin entry left the previous Surface visible");
            check(get("retainedVideoFrame")==null,"Plugin entry inherited the previous channel");
            WebLastFrame snapshot=(WebLastFrame)get("webLastFrame");
            check(snapshot==null||!snapshot.hasFrame(),"Plugin entry inherited the previous snapshot");
        });
        SystemClock.sleep(250);
        int color=videoPixel();
        check(Color.red(color)<Color.green(color)+55,"Previous red frame remained on plugin entry: "+Integer.toHexString(color));
    }
    private void changeSource()throws Exception{
        long down=SystemClock.uptimeMillis();
        touch(MotionEvent.ACTION_DOWN,down,.76f,.40f);
        for(int i=1;i<=6;i++){
            touch(MotionEvent.ACTION_MOVE,down,.76f-.40f*i/6,.40f);
            SystemClock.sleep(18);
        }
        touch(MotionEvent.ACTION_UP,down,.36f,.40f);
        watchHandoff(0,2,"Horizontal source switch");
        until(()->getInt("currentSourceIndex")==1&&(Boolean)get("videoRenderingStarted")
                &&liveUrl(2).equals(get("activePlayerStreamUrl")),"Second source did not render");
        SystemClock.sleep(180);
        expectVideoColor(2,"Second source kept the previous picture");
        main(()->call("switchChannel",new Class[]{int.class,int.class},0,0));
        ready(0);
    }
    private int getInt(String name)throws Exception{return (Integer)get(name);}
    private static Object pluginField(Object owner,String name)throws Exception{
        if(owner==null)return null;
        Field field=owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }
    private static Object pluginCall(Object owner,String name,Class<?>[] types,Object... values)throws Exception{
        Method method=owner.getClass().getDeclaredMethod(name,types);
        method.setAccessible(true);
        return method.invoke(owner,values);
    }
    private Object openVideoPlugin(String id,String query,String className)throws Exception{
        byte[] bytes;
        try(InputStream input=getContext().getAssets().open(id+".jar")){
            bytes=RadioUiCatalog.read(input,InstalledPlugins.LIMIT);
        }
        File folder=new File(activity.getFilesDir(),"installed-plugins");
        check(folder.isDirectory()||folder.mkdirs(),"Plugin cache unavailable");
        String digest=TvbusBundle.sha(bytes);
        File jar=new File(folder,digest+".jar");
        if(!jar.isFile())RemoteFileMetadata.writeAtomically(jar,bytes,"Fixture JAR");
        check(jar.setReadOnly(),"Fixture JAR must be read-only");
        activity.getSharedPreferences("installed-plugins",0).edit().putString(id,digest).commit();
        Object previous=pluginField(get("jarChannelRuntime"),"plugin");
        main(()->call("playQuickMedia",new Class[]{String.class,String.class,File.class,Bitmap.class,boolean.class},
                "ntv-plugin://local/"+id+".jar"+query,id,null,null,false));
        until(()->{
            Object plugin=pluginField(get("jarChannelRuntime"),"plugin");
            return plugin!=null&&plugin!=previous&&plugin.getClass().getSimpleName().equals(className);
        },"Plugin page did not open: "+id);
        return pluginField(get("jarChannelRuntime"),"plugin");
    }
    private void waitForPicture(int channel,String label)throws Exception{
        until(()->matchesColor(videoPixel(),channel),label);
    }
    private void expectCleanPluginHandoff(String label)throws Exception{
        SystemClock.sleep(140);
        long started=SystemClock.elapsedRealtime(),deadline=started+12000;
        boolean loadingFrame=false;
        while(SystemClock.elapsedRealtime()<deadline){
            int color=videoPixel();
            check(!matchesColor(color,0),label+" showed the previous video's red frame");
            if(matchesColor(color,2)){
                check(loadingFrame,label+" did not sample the loading gap");
                expectVideoColor(2,label+" new frame");
                Bundle progress=new Bundle();
                progress.putString("stream",label+": no old pixels during loading; blue frame after "
                        +(SystemClock.elapsedRealtime()-started+140)+" ms\n");
                sendStatus(0,progress);
                return;
            }
            loadingFrame=true;
        }
        throw new AssertionError(label+" did not render the second video");
    }
    private void tvboxVideoHandoff(boolean dash)throws Exception{
        final Object box=openVideoPlugin("tvbox","?url="+android.net.Uri.encode(base+"config"),"TvBoxPlugin");
        until(()->pluginField(box,"currentSite")!=null,"TVBox fixture site did not load");
        Object home=pluginField(box,"currentSite"),site=pluginField(home,"site");
        JSONObject item=((JSONArray)pluginField(home,"videos")).getJSONObject(dash?1:0);
        main(()->pluginCall(box,"openVideo",new Class[]{site.getClass(),JSONObject.class,boolean.class},site,item,true));
        waitForPicture(0,"TVBox first video's red frame");
        DirectVideoView earlier=(DirectVideoView)get("videoView");
        View dashOutput=dash?(View)pluginField(pluginField(box,"dashPlayer"),"surface"):null;
        Object playback=pluginField(box,"playback");
        Object next=pluginCall(playback,"at",new Class[]{int.class,int.class},0,1);
        main(()->{
            pluginCall(box,"startPlayback",new Class[]{playback.getClass(),boolean.class},next,true);
            if(dash)check(dashOutput.getVisibility()==View.INVISIBLE,"TVBox still shows the old DASH output");
            else check(get("videoView")!=earlier&&earlier.getParent()==null,"TVBox retained the old output when selecting an episode");
        });
        expectCleanPluginHandoff(dash?"TVBox DASH episode switch":"TVBox host episode switch");
    }

    private void pluginVideos()throws Exception{
        tvboxVideoHandoff(false);
        tvboxVideoHandoff(true);
        String blOrigin=android.net.Uri.encode(base.substring(0,base.length()-1));
        activity.getSharedPreferences("ntv-bl-instrumentation",0).edit()
                .putBoolean("systemPlayer",true).putBoolean("prefer_dash",false).commit();
        final Object bl=openVideoPlugin("bl","?testPreferences=true&apiOrigin="+blOrigin
                +"&passportOrigin="+blOrigin+"&liveOrigin="+blOrigin,"BlPlugin");
        JSONObject video=new JSONObject().put("bvid","BVFRAMEQA").put("aid",1).put("title","Frame fixture")
                .put("pages",new JSONArray().put(new JSONObject().put("cid",11).put("part","Red"))
                        .put(new JSONObject().put("cid",22).put("part","Blue")));
        main(()->pluginCall(bl,"startVideo",new Class[]{JSONObject.class,int.class,long.class},video,0,0L));
        waitForPicture(0,"BL first video's red frame");
        Object blPlayer=pluginField(bl,"player");
        View oldBlOutput=(View)pluginField(blPlayer,"surface");
        main(()->{
            pluginCall(bl,"selectPart",new Class[]{int.class,long.class},1,22L);
            check(oldBlOutput.getParent()==null&&pluginField(blPlayer,"surface")!=oldBlOutput,
                    "BL left the old output attached while resolving the next part");
        });
        expectCleanPluginHandoff("BL part switch");
    }
    public void onStart(){
        Bundle result=new Bundle();ChannelCatalog.Group[] saved=null;int code=0;
        SharedPreferences preferences=getTargetContext().getSharedPreferences(MainActivity.PREFERENCES,0);
        PowerManager power=(PowerManager)getTargetContext().getSystemService(android.content.Context.POWER_SERVICE);
        PowerManager.WakeLock wake=power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                |PowerManager.ACQUIRE_CAUSES_WAKEUP,"ntv:channel-frame-test");
        String[] keys={"last_channel_snapshot_v2","last_channel_favorite_key","last_group_index_v2","last_channel_index_v2"};
        java.util.Map<String,?> previous=preferences.getAll();
        boolean priorFixture=preferences.getString(keys[0],"").contains("Frame regression");
        try{
            wake.acquire(120000L);
            base=args.getString("base");check(base!=null,"Missing fixture base");
            // Per-run URLs keep previously learned source health out of the fixture selection.
            fixtureRun=java.util.UUID.randomUUID().toString();
            getTargetContext().startActivity(new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            until(()->activity!=null,"Player activity did not resume");
            SystemClock.sleep(1500);saved=ChannelCatalog.GROUPS;
            if("true".equals(args.getString("plugins"))){
                pluginVideos();
                result.putString("stream","PASS "+checks+" plugin frame checks: TVBox and BL");
                code=Activity.RESULT_OK;
            }else{
            StringBuilder m3u=new StringBuilder("#EXTM3U\n");
            for(int i=0;i<3;i++)m3u.append("#EXTINF:-1 group-title=\"Frame regression\",Channel ").append(i).append('\n').append(liveUrl(i)).append('\n');
            m3u.append("#EXTINF:-1 group-title=\"Frame regression\",File browser\nntv-plugin://local/file-browser.jar\n");
            Method parse=PlaylistManager.class.getDeclaredMethod("parse",byte[].class,String.class);parse.setAccessible(true);
            ChannelCatalog.Group[] groups=(ChannelCatalog.Group[])parse.invoke(null,m3u.toString().getBytes("UTF-8"),base+"list.m3u");
            groups[0].channels[0]=groups[0].channels[0].withAdditionalUrl(liveUrl(2));
            main(()->{
                ChannelCatalog.GROUPS=groups;set("currentGroupIndex",0);set("currentChannelIndex",0);set("currentSourceIndex",0);
                set("autoSwitchSource",false);set("autoSwitchSourceSeconds",0);set("catchupProgram",null);
                set("rememberChannelSource",false);set("continuousTsEnabled",false);
                String requestedDecoder=args.getString("decode");
                if(requestedDecoder!=null)set("defaultDecodeMode",requestedDecoder);
                call("switchChannel",new Class[]{int.class,int.class},0,0);
            });
            ready(0);check((Long)call("seekableDuration",new Class[]{})==0,"Fixture is not live");
            main(()->call("switchChannel",new Class[]{int.class,int.class},2,0));
            watchHandoff(0,2,"Direct channel switch");
            ready(2);choose(0);
            for(int i=0;i<2;i++){
                swipe(true);ready(1);until(()->!(Boolean)get("channelSwitchAnimating"),"Up swipe stuck");choose(2);
                swipe(false);ready(1);until(()->!(Boolean)get("channelSwitchAnimating"),"Down swipe stuck");choose(0);
            }
            // Open/select while the surface entrance animation is still active.
            swipe(true);choose(2);swipe(false);choose(0);
            changeSource();
            choosePlugin();
            result.putString("stream","PASS "+checks+" real frame checks: gestures, delayed channel/source changes, target colour and clean plugin entry");code=-1;
            }
        }catch(Throwable error){
            String state="";
            try{
                tv.danmaku.ijk.media.player.IMediaPlayer player=(tv.danmaku.ijk.media.player.IMediaPlayer)get("player");
                state=" channel="+get("currentChannelIndex")+" prepared="+get("prepared")+" rendered="+get("videoRenderingStarted")
                        +" covered="+((DirectVideoView)get("videoView")).isFrameCovered()+" playing="+(player!=null&&player.isPlaying())
                        +" position="+(player==null?-1:player.getCurrentPosition());
            }catch(Throwable ignored){}
            result.putString("stream",android.util.Log.getStackTraceString(error)+state);
        }
        finally{
            if(wake.isHeld())wake.release();
            try{if(activity!=null)main(()->activity.finish());}catch(Throwable ignored){}
            waitForIdleSync();
            if(saved!=null)ChannelCatalog.GROUPS=saved;
            SharedPreferences.Editor restore=preferences.edit();
            for(String key:keys){
                Object value=priorFixture?null:previous.get(key);
                if(value instanceof String)restore.putString(key,(String)value);
                else if(value instanceof Integer)restore.putInt(key,(Integer)value);
                else restore.remove(key);
            }
            restore.commit();
        }
        finish(code,result);
    }
}
