package xiao.bu.filebrowserprobe;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.media.MediaPlayer;
import dalvik.system.DexClassLoader;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.JSONObject;
import xiao.bu.tv.jar.ChannelPlugin;

/** Runs the delivered DEX, not a recompiled copy of the plugin sources. */
public final class Probe extends Instrumentation {
    Bundle args; Activity activity; ChannelPlugin plugin; View root; ClassLoader loader;
    StringBuilder report = new StringBuilder();
    boolean cpuOverlayPaused;
    final ComponentName cpuOverlay=new ComponentName("com.android.systemui","com.android.systemui.LoadAverageService");
    interface Read { boolean ready() throws Exception; }
    public void onCreate(Bundle arguments) { args=arguments; super.onCreate(arguments); start(); }
    void check(boolean ok,String text) { if(!ok)throw new AssertionError(text); log("PASS "+text); }
    void log(String text) { report.append(text).append('\n'); Bundle b=new Bundle();b.putString("stream",text+"\n");sendStatus(0,b); }
    Object field(Object object,String name)throws Exception { Field f=object.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(object); }
    void ui(Runnable action) { runOnMainSync(action); }
    void waitFor(String label,Read read)throws Exception { waitFor(label,25000,read); }
    void waitFor(String label,long timeout,Read read)throws Exception { long end=SystemClock.elapsedRealtime()+timeout;while(SystemClock.elapsedRealtime()<end){if(read.ready())return;Thread.sleep(150);}throw new AssertionError("Timeout: "+label); }
    Button button(View view,String text) {
        if(view instanceof Button && ((Button)view).getText().toString().equals(text))return (Button)view;
        if(view instanceof ViewGroup){ViewGroup g=(ViewGroup)view;for(int i=0;i<g.getChildCount();i++){Button b=button(g.getChildAt(i),text);if(b!=null)return b;}}
        return null;
    }
    ViewGroup smbForm(String address, String user, String password, String domain) throws Exception {
        Method open = plugin.getClass().getDeclaredMethod("connectForm");
        open.setAccessible(true);
        open.invoke(plugin);
        ViewGroup form = (ViewGroup) field(plugin,"form");
        ((EditText)form.findViewWithTag("smb-address")).setText(address);
        View secret = form.findViewWithTag("smb-password");
        if (user.isEmpty()) {
            check(!secret.isShown(),"guest access does not prompt for credentials");
        } else {
            Button toggle = button(form,"账号设置");
            if (toggle != null) toggle.performClick();
            ((EditText)form.findViewWithTag("smb-user")).setText(user);
            ((EditText)secret).setText(password);
            ((EditText)form.findViewWithTag("smb-domain")).setText(domain);
        }
        return form;
    }
    void click(String title) { ui(()->{Button b=button(root,title);if(b==null)throw new AssertionError("Missing button "+title);b.performClick();}); }
    GridView list()throws Exception{return (GridView)field(plugin,"list");}
    String message()throws Exception{return ((TextView)field(plugin,"status")).getText().toString();}
    void loaded()throws Exception { waitFor("directory loaded",()->!message().contains("正在读取"));check(!message().contains("失败"),"directory loads: "+((TextView)field(plugin,"path")).getText()+" / "+message()); }
    void row(String title)throws Exception {
        loaded(); final GridView list=list(); final int[] index={-1};
        ui(()->{for(int i=0;i<list.getCount();i++)if(list.getAdapter().getItem(i).toString().endsWith(title)){index[0]=i;break;}
            if(index[0]<0)throw new AssertionError("Missing row "+title);list.requestFocusFromTouch();list.setSelection(index[0]);});
        waitForIdleSync();Thread.sleep(200);
        sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);waitForIdleSync();
    }
    VideoView video()throws Exception{return (VideoView)field(plugin,"video");}
    int position()throws Exception{final int[] p={0};ui(()->{try{p[0]=video().getCurrentPosition();}catch(Exception e){throw new RuntimeException(e);}});return p[0];}
    void playback(String name)throws Exception {
        waitFor(name+" prepare",()->{final boolean[] ready={false};ui(()->{try{
            if(message().contains("播放失败"))throw new AssertionError(message());
            VideoView v=video();ready[0]=v!=null&&v.isPlaying()&&v.getDuration()>0;
        }catch(Exception e){throw new RuntimeException(e);}});return ready[0];});
        VideoView v=video();Field media=VideoView.class.getDeclaredField("mMediaPlayer");media.setAccessible(true);
        Object controls=field(plugin,"controller");check(controls.getClass().getSimpleName().equals("VideoControlsOverlay"),name+" reuses web-TV playback controls");
        MediaPlayer player=(MediaPlayer)media.get(v);check(player.getVideoWidth()>0&&player.getVideoHeight()>0,name+" decoded dimensions "+player.getVideoWidth()+"x"+player.getVideoHeight());
        int before=position();Thread.sleep(2200);int after=position();check(after>before+1000,name+" clock advances "+before+" -> "+after);
        log("CAPTURE "+name);Thread.sleep(1500);
        // Exercise the plugin's actual remote dispatch, including its popup-controller state.
        ui(()->root.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER)));
        check(!v.isPlaying(),name+" remote pause");
        ui(()->root.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER)));
        check(v.isPlaying(),name+" remote resume");
        int previous=position();ui(()->root.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_RIGHT)));
        waitFor(name+" seek",()->position()>previous+7000);check(true,name+" remote seek +10s");
        ui(()->((ChannelPlugin.NativePage)plugin).setActive(false));check(!v.isPlaying(),name+" background pause");
        ui(()->((ChannelPlugin.NativePage)plugin).setActive(true));waitFor(name+" resume",()->v.isPlaying());
        check(true,name+" foreground resume");
    }
    void back(){ui(()->{if(!((ChannelPlugin.NativePage)plugin).onBack())throw new AssertionError("Back unhandled");});}

    void key(int code) { sendKeyDownUpSync(code); waitForIdleSync(); }

    String focusedButton() {
        final String[] title = {""};
        ui(() -> {
            View focused = root.findFocus();
            if (focused instanceof Button) title[0] = ((Button) focused).getText().toString();
        });
        return title[0];
    }

    void remoteBrowse() throws Exception {
        GridView files = list();
        waitFor("initial grid layout and window focus", () -> root.hasWindowFocus() && files.getWidth() > 0
                && files.hasFocus() && files.getSelectedItemPosition() == 0);
        key(KeyEvent.KEYCODE_DPAD_LEFT);
        check("本机".equals(focusedButton()), "DPAD left moves from the grid to the sidebar");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        check("外接存储".equals(focusedButton()), "DPAD down moves between sidebar entries");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        loaded();
        check(Integer.valueOf(1).equals(field(plugin,"storageTab")), "DPAD center opens external storage");
        if("true".equals(args.getString("kitkatInternalOnly")))
            check(files.getCount()==0,"Internal sdcard0 alias is absent from external storage");
        if(files.getCount()>0){
            waitFor("external storage grid focus",()->files.hasFocus()&&files.getSelectedItemPosition()==0);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            loaded();
            check(field(plugin,"current")!=null,"Remote opens the listed mounted storage");
            key(KeyEvent.KEYCODE_BACK);
            loaded();
            waitFor("external storage card restored",()->files.hasFocus()&&files.getSelectedItemPosition()==0);
            check(true,"Back restores the mounted storage card");
        }
        if(files.hasFocus())key(KeyEvent.KEYCODE_DPAD_LEFT);
        check("外接存储".equals(focusedButton()), "External storage has a usable sidebar focus");
        key(KeyEvent.KEYCODE_DPAD_UP);
        check("本机".equals(focusedButton()), "DPAD up returns to the local storage button");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        loaded();
        check(Integer.valueOf(0).equals(field(plugin,"storageTab")), "DPAD center reopens local storage");
        if(files.hasFocus())key(KeyEvent.KEYCODE_DPAD_LEFT);
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        check("SMB".equals(focusedButton()), "SMB is reachable by remote");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        check("刷新".equals(focusedButton()), "DPAD down reaches the sidebar refresh action");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        loaded();
        waitFor("refresh restores grid focus",()->files.hasFocus()&&files.getSelectedItemPosition()==0);
        check(true,"Remote refresh reloads the library and restores focus");
        key(KeyEvent.KEYCODE_DPAD_LEFT);
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        check("SMB".equals(focusedButton()), "SMB remains reachable after refresh");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        if("true".equals(args.getString("scanComplete"))){
            waitFor("LAN discovery completes",()->{
                LinearLayout scan=(LinearLayout)field(plugin,"discovery");
                String text=((TextView)scan.findViewWithTag("scan-status")).getText().toString();
                return text.contains("扫描完成")||text.contains("未发现设备");
            });
            check(true,"LAN discovery runs to completion");
        }
        check("手动连接".equals(focusedButton()), "SMB scan focuses a control while the device grid is empty");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        check(root.findFocus() instanceof EditText, "remote opens and focuses the SMB address form");
        View address = root.findFocus();
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        check(root.findFocus() instanceof EditText && root.findFocus() != address,
                "remote moves between SMB fields");
        key(KeyEvent.KEYCODE_DPAD_UP);
        check(root.findFocus()==address,"DPAD up returns to the SMB address field");
        key(KeyEvent.KEYCODE_BACK);
        check(field(plugin, "form") == null && files.hasFocus(), "return from SMB restores library grid focus");

        key(KeyEvent.KEYCODE_DPAD_LEFT);
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        check(files.hasFocus(), "DPAD right re-enters the grid from the sidebar");
        check(files.getCount() > 1, "library has another grid card for focus restoration");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        int selected = files.getSelectedItemPosition();
        check(selected > 0, "DPAD right selects the next grid card");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        loaded();
        key(KeyEvent.KEYCODE_BACK);
        loaded();
        waitFor("restored grid card", () -> files.hasFocus() && files.getSelectedItemPosition() == selected);
        check(true, "Back restores the parent card selection");

        key(KeyEvent.KEYCODE_DPAD_UP);
        check("打开文件".equals(focusedButton()), "DPAD up from the first row opens media picker focus");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        check(files.hasFocus()&&files.getSelectedItemPosition()==selected,"DPAD down restores the selected media card");
        key(KeyEvent.KEYCODE_DPAD_UP);
        check("打开文件".equals(focusedButton()), "Media picker focus is repeatable");
    }

    void remoteHttp() throws Exception {
        remoteBrowse();
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        waitFor("HTTP video playing", () -> video() != null && video().isPlaying());
        int initial = position();
        Thread.sleep(1400);
        check(position() > initial + 700, "video served over HTTP advances");
        key(KeyEvent.KEYCODE_ENTER);
        check(!video().isPlaying(), "ENTER pauses video");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        check(video().isPlaying(), "DPAD center resumes video");
        int beforeSeek = position();
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        waitFor("HTTP video seeks", () -> position() >= beforeSeek + 6000);
        check(true, "DPAD right seeks the HTTP video");
        key(KeyEvent.KEYCODE_BACK);
        check(video() == null && "打开文件".equals(focusedButton()), "Back returns focus to the media picker");
    }

    void systemPicker() throws Exception {
        check(button(root,"选择目录")==null,"Directory authorization is correctly hidden on KitKat");
        key(KeyEvent.KEYCODE_DPAD_UP);
        check("打开文件".equals(focusedButton()),"Remote can open the system file chooser");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        log("SYSTEM_PICKER_OPEN");
        ProbeActivity screen=(ProbeActivity)activity;
        waitFor("system file chooser returned",55000,()->screen.pickerResult>=0);
        if("true".equals(args.getString("cancelPicker"))){
            check(screen.pickerResult==0,"Cancel returns cleanly from the system file chooser");
            check(video()==null&&field(plugin,"picture")==null&&field(plugin,"media")==null,
                    "Cancelling the chooser leaves the library visible");
        }else{
            check(screen.pickerResult==1,"System chooser returned an authorized media URI");
            playback("system-picker-video");
            key(KeyEvent.KEYCODE_BACK);
            check(video()==null,"Remote Back closes the selected video");
        }
        check("打开文件".equals(focusedButton()),"System file chooser restores the remote focus");
    }

    boolean hasThumbnail(String title)throws Exception {
        boolean[] found={false};
        ui(()->{
            try{
                GridView grid=list();
                for(int i=0;i<grid.getChildCount();i++){
                    View child=grid.getChildAt(i);
                    if(String.valueOf(child.getContentDescription()).startsWith(title+"，")){
                        android.graphics.Bitmap bitmap=(android.graphics.Bitmap)field(child,"thumbnail");
                        found[0]=bitmap!=null&&bitmap.getWidth()<=320&&bitmap.getHeight()<=320;
                    }
                }
            }catch(Exception error){throw new RuntimeException(error);}
        });
        return found[0];
    }

    boolean portraitDisplayed()throws Exception {
        boolean[] ready={false};
        ui(()->{
            try{
                ImageView image=(ImageView)field(plugin,"picture");
                if(image!=null&&"photo-portrait.jpg".contentEquals(image.getContentDescription())
                        &&image.getDrawable() instanceof android.graphics.drawable.BitmapDrawable){
                    android.graphics.Bitmap bitmap=((android.graphics.drawable.BitmapDrawable)image.getDrawable()).getBitmap();
                    ready[0]=bitmap.getHeight()>bitmap.getWidth()&&bitmap.getHeight()>320;
                }
            }catch(Exception error){throw new RuntimeException(error);}
        });
        return ready[0];
    }

    void checkPreviewAlignment(String prefix) throws Exception {
        ui(() -> {
            try {
                GridView grid=list();
                check(grid.getChildCount()>=2,prefix+" has multiple visible cards");
                android.graphics.RectF first=(android.graphics.RectF)field(grid.getChildAt(0),"previewRect");
                for(int i=0;i<grid.getChildCount();i++){
                    View card=grid.getChildAt(i);
                    android.graphics.RectF preview=(android.graphics.RectF)field(card,"previewRect");
                    android.graphics.Rect icon=(android.graphics.Rect)field(card,"iconRect");
                    if(preview.left!=first.left||preview.top!=first.top||Math.abs(preview.bottom-first.bottom)>1
                            ||Math.abs(preview.width()-first.width())>1||Math.abs(icon.exactCenterX()-preview.centerX())>1
                            ||Math.abs(icon.exactCenterY()-preview.centerY())>1)
                        throw new AssertionError("Unaligned preview at card "+i);
                    float density=grid.getResources().getDisplayMetrics().density;
                    if(card.getHeight()-preview.bottom>45*density)
                        throw new AssertionError("Unused space below card "+i);
                    if(!field(card,"icon").getClass().getName().equals("xiao.bu.channel.files.FileIcons$Vector"))
                        throw new AssertionError("Resource icon is not drawn from a vector");
                }
            }catch(Exception error){throw new RuntimeException(error);}
        });
        check(true,prefix+" aligns preview edges, centers vector icons and uses a compact card");
    }

    void mediaCases(String prefix)throws Exception {
        loaded();
        int expected=Boolean.parseBoolean(args.getString("alignment"))?5:4;
        check(list().getCount()==expected,prefix+" shows images, music and video and hides the text file");
        waitFor(prefix+" picture thumbnail",()->hasThumbnail("photo-landscape.jpg"));
        waitFor(prefix+" video thumbnail",()->hasThumbnail("video.mp4"));
        check(true,prefix+" shows real picture and video thumbnails");
        checkPreviewAlignment(prefix);
        log("CAPTURE "+prefix+"-preview");
        Thread.sleep(500);
        row("photo-landscape.jpg");
        waitFor(prefix+" picture view",()->field(plugin,"picture")!=null);
        if ("smb".equals(prefix) && "true".equals(args.getString("rapidPictures"))) {
            for (int step=0; step<8; step++) {
                key(KeyEvent.KEYCODE_DPAD_RIGHT);
                Thread.sleep(65);
                key(KeyEvent.KEYCODE_DPAD_LEFT);
                Thread.sleep(65);
            }
        }
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        waitFor(prefix+" next picture",()->portraitDisplayed());
        check(true,prefix+" opens a full-size portrait image on the remote next key");
        back();
        check(field(plugin,"picture")==null&&list().hasFocus(),prefix+" picture return restores focus");
        if ("smb".equals(prefix) && "true".equals(args.getString("rapidPictures"))) {
            waitFor("cancelled previews release temporary files",()->{
                String[] files=activity.getCacheDir().list((directory,name)->name.startsWith("file-preview-"));
                return files!=null&&files.length==0;
            });
            check(true,"Rapid remote photo changes keep the last picture and release staged files");
        }
        row("music.mp3");
        waitFor(prefix+" music prepared",()->Boolean.TRUE.equals(field(plugin,"mediaReady")));
        MediaPlayer song=(MediaPlayer)field(plugin,"media");
        int first=song.getCurrentPosition();
        Thread.sleep(1200);
        check(song.isPlaying()&&song.getCurrentPosition()>first+700,prefix+" audio-only playback advances");
        key(KeyEvent.KEYCODE_DPAD_UP);key(KeyEvent.KEYCODE_DPAD_DOWN);
        check(song==field(plugin,"media"),prefix+" audio stays open on vertical keys");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        check(!song.isPlaying(),prefix+" remote pauses music");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        check(song.isPlaying(),prefix+" remote resumes music");
        int beforeSeek=song.getCurrentPosition();
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        waitFor(prefix+" audio seek",()->song.getCurrentPosition()>=beforeSeek+7000);
        back();
        check(field(plugin,"media")==null&&field(plugin,"proxy")==null,prefix+" music return releases playback");
        row("video.mp4");playback(prefix+"-video");back();
        check(video()==null&&field(plugin,"proxy")==null,prefix+" video return releases playback");
    }

    void mediaPreview()throws Exception {
        String downloads=args.getString("mediaFolder");
        if(downloads!=null){row("下载");row(downloads);}
        else{row("本机存储");row("Android");row("data");row("xiao.bu.filebrowserprobe");row("files");row("media-check");}
        mediaCases("local");
        String address=args.getString("mediaSmb");
        if(address!=null){
            boolean guest="true".equals(args.getString("guest"));
            ui(()->{try{
                ViewGroup form=smbForm(address,guest?"":"viewer",guest?"":"test-password","");
                button(form,"连接").performClick();
            }catch(Exception error){throw new RuntimeException(error);}});
            waitFor("SMB media directory",()->field(plugin,"form")==null&&list().getCount()==4);
            mediaCases("smb");
            check(!activity.getSharedPreferences("file-browser",0).getAll().containsValue("test-password"),
                    "SMB password stays out of preferences");
        }
    }
    void performance()throws Exception {
        File directory=new File(activity.getExternalFilesDir(null),"subfolder");directory.mkdirs();
        for(int i=0;i<600;i++)new File(directory,String.format(java.util.Locale.US,"clip-%03d.mp4",i)).createNewFile();
        row("subfolder");loaded();check(list().getCount()==600,"performance directory contains 600 entries");
        final ArrayList<Long> heartbeat=new ArrayList<>();final boolean[] running={true};
        final Handler handler=new Handler(Looper.getMainLooper());
        final Runnable pulse=new Runnable(){long last=SystemClock.uptimeMillis();public void run(){long now=SystemClock.uptimeMillis();if(running[0]){heartbeat.add(now-last);last=now;handler.postDelayed(this,16);}}};
        ui(()->handler.post(pulse));
        for(int i=0;i<20;i++){final int index=i*30;ui(()->{try{list().setSelection(index);}catch(Exception e){throw new RuntimeException(e);}});waitForIdleSync();Thread.sleep(32);}
        ui(()->{running[0]=false;handler.removeCallbacks(pulse);});
        Collections.sort(heartbeat);if(!heartbeat.isEmpty())log("PERF main_queue_p95_ms="+heartbeat.get(Math.min(heartbeat.size()-1,(int)(heartbeat.size()*.95)))+" samples="+heartbeat.size());
        final long[] draw=new long[24];final int[] children={0};
        ui(()->{try{
            children[0]=list().getChildCount();android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(root.getWidth(),root.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas=new android.graphics.Canvas(bitmap);for(int i=0;i<28;i++){long start=System.nanoTime();root.draw(canvas);if(i>=4)draw[i-4]=System.nanoTime()-start;}bitmap.recycle();
        }catch(Exception e){throw new RuntimeException(e);}});
        Arrays.sort(draw);android.os.Debug.MemoryInfo memory=new android.os.Debug.MemoryInfo();android.os.Debug.getMemoryInfo(memory);
        check(children[0]<24,"grid only instantiates visible cards: "+children[0]);
        log("PERF software_draw_p95_ms="+(draw[22]/1000000.0)+" process_pss_kib="+memory.getTotalPss()+" java_heap_kib="+((Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/1024));
        back();loaded();
    }
    public void onStart(){int result=Activity.RESULT_CANCELED;
        try {
            final String http = args.getString("http");
            final boolean media = "true".equals(args.getString("media"));
            final boolean picker = "true".equals(args.getString("systemPicker"));
            if (http != null || media || picker) setInTouchMode(false);
            activity=startActivitySync(new Intent(getTargetContext(),ProbeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            try{cpuOverlayPaused=activity.stopService(new Intent().setComponent(cpuOverlay));}catch(SecurityException ignored){}
            File jar=new File(activity.getFilesDir(),"file-browser.jar");
            if(jar.exists()&&!jar.delete())throw new IOException("Cannot replace probe-owned JAR");
            java.net.URLConnection download = http == null ? null : new java.net.URL(http + "/" + args.getString("jar")).openConnection();
            if (download != null) { download.setConnectTimeout(5000); download.setReadTimeout(5000); }
            try(InputStream in=download == null ? activity.getAssets().open("file-browser.jar") : download.getInputStream();OutputStream out=new FileOutputStream(jar)){byte[] b=new byte[32768];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}
            jar.setReadOnly();File dex=activity.getDir("dex",0);loader=new DexClassLoader(jar.getPath(),dex.getPath(),null,getClass().getClassLoader());
            plugin=(ChannelPlugin)loader.loadClass("xiao.bu.channel.files.FileBrowserPlugin").newInstance();
            ui(()->{try{root=plugin.create(activity,loader,new JSONObject(),new ChannelPlugin.DirectoryHost(){
                public void play(String url){}public void status(String text){}public void configureBrowser(android.webkit.WebView web){}
                public void chooseFiles(android.webkit.ValueCallback<Uri[]> callback,String type,boolean multiple){
                    if(picker){((ProbeActivity)activity).openFiles(callback,type,multiple);return;}
                    callback.onReceiveValue(new Uri[]{http == null ? Uri.fromFile(new File(activity.getExternalFilesDir(null),"sample.mp4")) : Uri.parse(http + "/sample.mp4")});
                }
                public void chooseDirectory(android.webkit.ValueCallback<Uri[]> callback){callback.onReceiveValue(null);}
            });activity.setContentView(root);if(http!=null||media||picker)((ProbeActivity)activity).pluginView=root;}catch(Exception e){throw new RuntimeException(e);}});
            check(Build.VERSION.SDK_INT>=14,"Android "+Build.VERSION.RELEASE+" / API "+Build.VERSION.SDK_INT);loaded();
            if (picker) { systemPicker(); result = Activity.RESULT_OK; return; }
            if (http != null) { remoteHttp(); result = Activity.RESULT_OK; return; }
            if (media) { mediaPreview(); result = Activity.RESULT_OK; return; }
            if(Boolean.parseBoolean(args.getString("screenshots"))){
                log("CAPTURE browser");Thread.sleep(2000);
                row("本机存储");row("Android");row("data");row("xiao.bu.filebrowserprobe");row("files");loaded();log("CAPTURE media");Thread.sleep(2000);
                click("外接存储");loaded();log("CAPTURE external");Thread.sleep(2000);click("SMB");
                waitFor("scan screenshots",()->{LinearLayout scan=(LinearLayout)field(plugin,"discovery");String text=((TextView)scan.findViewWithTag("scan-status")).getText().toString();return text.contains("扫描完成")||text.contains("未发现");});
                log("CAPTURE discovery");Thread.sleep(2000);click("手动连接");
                ui(()->((android.view.inputmethod.InputMethodManager)activity.getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0));
                log("CAPTURE connection");Thread.sleep(2000);result=Activity.RESULT_OK;return;
            }
            check(button(root,"选择目录")==null,"modern directory picker hidden on old Android");
            row("本机存储");row("Android");row("data");row("xiao.bu.filebrowserprobe");row("files");loaded();
            check(list().getCount()==2,"local video filtering and subdirectory (text file hidden)");
            row("sample.mp4");playback("local");back();check(video()==null,"local return releases player");
            if(Boolean.parseBoolean(args.getString("perf")))performance();
            boolean skipScan=false;
            if (!skipScan) {
                click("SMB");
                waitFor("LAN scan",()->{LinearLayout scan=(LinearLayout)field(plugin,"discovery");return scan!=null&&((TextView)scan.findViewWithTag("scan-status")).getText().toString().contains("扫描完成");});
                ui(()->{try{
                    LinearLayout scan=(LinearLayout)field(plugin,"discovery");
                    GridView devices=(GridView)scan.findViewWithTag("scan-devices");
                    int found=-1;
                    for(int i=0;i<devices.getCount();i++) {
                        java.net.URI uri=java.net.URI.create(String.valueOf(devices.getAdapter().getItem(i)));
                        if(args.getString("scanHost").equals(uri.getHost())) found=i;
                    }
                    check(found>=0,"automatic LAN discovery found fixture host");
                    devices.performItemClick(null,found,found);
                    check(field(plugin,"form")==null,"choosing a host never opens the account form");
                    ((ChannelPlugin.NativePage)plugin).onBack();
                }catch(Exception e){throw new RuntimeException(e);}});
            }
            ui(()->{try{
                boolean guest=Boolean.parseBoolean(args.getString("guest"));
                smbForm(args.getString("smb"),guest?"":"viewer",guest?"":"test-password","");
            }catch(Exception e){throw new RuntimeException(e);}});
            click("连接");waitFor("SMB connection",()->{java.util.concurrent.Future<?> job=(java.util.concurrent.Future<?>)field(plugin,"pending");if(job.isDone())job.get();if(message().contains("失败"))throw new AssertionError(message());return field(plugin,"form")==null;});check(true,"SMB connection form accepted");loaded();row("电影 sample.mp4");playback("smb");
            Object proxy=field(plugin,"proxy");String proxyUrl=(String)proxy.getClass().getMethod("url").invoke(proxy);
            back();check(video()==null&&field(plugin,"proxy")==null,"SMB return releases player and proxy");
            try{new java.net.Socket("127.0.0.1",new java.net.URL(proxyUrl).getPort()).close();throw new AssertionError("proxy port still open");}catch(java.net.ConnectException expected){check(true,"SMB proxy port closed");}
            loaded();check(!activity.getSharedPreferences("file-browser",0).getAll().containsValue("test-password"),"SMB password not persisted");
            check(true,"delivered JAR loaded through DexClassLoader");result=Activity.RESULT_OK;
        }catch(Throwable error){log("FAIL "+android.util.Log.getStackTraceString(error));
            try{if(args.getString("smb")!=null&&loader!=null&&plugin!=null&&field(plugin,"form")!=null){
                Object session=loader.loadClass("xiao.bu.channel.files.SmbSession").getConstructor(String.class,String.class,String.class,String.class).newInstance(args.getString("smb"),"","viewer","test-password");
                try{session.getClass().getMethod("list",String.class).invoke(session,args.getString("smb"));}finally{session.getClass().getMethod("close").invoke(session);}
            }}catch(Throwable detail){log("SMB_DIAGNOSTIC "+android.util.Log.getStackTraceString(detail));}
        }
        finally{ui(()->{if(plugin!=null)plugin.dispose();if(activity!=null){if(cpuOverlayPaused)try{activity.startService(new Intent().setComponent(cpuOverlay));}catch(SecurityException ignored){}activity.finish();}});Bundle end=new Bundle();end.putString("stream",report.toString()+"FILE_BROWSER_RESULT="+(result==Activity.RESULT_OK?"PASS":"FAIL")+"\n");finish(result,end);}
    }
}
