package xiao.bu.tv;

import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;
import android.widget.FrameLayout;
import java.io.*;
import java.lang.reflect.Constructor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;
import xiao.bu.tv.jar.ChannelPlugin;

/** Loads channel plugins after verifying downloaded JARs. */
final class JarChannelRuntime {
    interface Callback extends ChannelPlugin.Host {
        boolean current();
        default void ready() { }
        default void prepareVod() { }
        default void playVod(String url, JSONObject headers) { play(url); }
        default void stopVod() { }
    }
    static final class PlaybackReport {
        final Object session;
        final Bundle values;
        PlaybackReport(Object session,Bundle values){this.session=session;this.values=new Bundle(values);}
    }
    private interface PluginHost extends ChannelPlugin.PlayerUiHost, ChannelPlugin.PlaybackHost { }

    private static final class PreparedPlugin {
        final ClassLoader loader;
        final Constructor<? extends ChannelPlugin> constructor;
        final boolean blockHostChannelClick;

        PreparedPlugin(Context context, File jar, String installedId) throws Exception {
            JSONObject info = InstalledPlugins.metadata(jar, installedId);
            String entry = info.getString("entry");
            ClassLoader candidate;
            Constructor<? extends ChannelPlugin> resolved;
            try {
                candidate = InstalledPlugins.loader(context, jar);
                resolved = entryConstructor(candidate, entry);
            } catch (IOException | ClassNotFoundException | LinkageError error) {
                if (Build.VERSION.SDK_INT >= 26) throw error;
                AppLog.w("JarChannel", "Unable to load plugin with the original DEX cache", error);
                // Older Android can lose access to optimized DEX while the JAR remains valid.
                candidate = InstalledPlugins.channelRecoveryLoader(context, jar);
                resolved = entryConstructor(candidate, entry);
            }
            loader = candidate;
            constructor = resolved;
            blockHostChannelClick = info.optBoolean("blockHostChannelClick", false);
        }

        private static Constructor<? extends ChannelPlugin> entryConstructor(ClassLoader loader, String entry)
                throws ClassNotFoundException, NoSuchMethodException {
            return loader.loadClass(entry).asSubclass(ChannelPlugin.class).getConstructor();
        }
    }

    private final Context context;
    private final FrameLayout root;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final LruCache<String, PreparedPlugin> preparedReleases = new LruCache<>(3);
    private ChannelPlugin plugin;
    private View view;
    private boolean playingVod;
    private boolean showVodControlsOnStart = true;
    private String vodTitle="";
    private boolean blockHostChannelClick;
    private boolean hostVideoHidden;
    private int hostVideoVisibility;
    private int generation;
    private boolean destroyed;
    private boolean active = true;
    private Runnable releaseCheck;
    private Callback callback;
    private PlaybackReport playbackReport;
    private android.webkit.WebView browser;
    private String resolution="720p";
    private float pageScale=1;
    private final ChannelFilePicker filePicker=new ChannelFilePicker();
    private DesktopWebProfile browserProfile;
    private String nativeUserAgent;
    JarChannelRuntime(Context context, FrameLayout root) { this.context=context;this.root=root; }
    void open(String source, final Callback callback) {
        close(); this.callback=callback; final int token=generation;
        worker.execute(()->{
            try {
                JarChannelSource spec=new JarChannelSource(source);
                File initial = spec.installed.isEmpty() ? download(spec) : InstalledPlugins.installed(context, spec.installed);
                if (initial == null) throw new IOException("本机未找到该频道插件，请重新导入插件订阅");
                File selected = initial;
                PreparedPlugin loaded;
                try {
                    loaded = preparePlugin(spec, initial);
                } catch (Exception | LinkageError failure) {
                    if (!spec.officialRelease || !JarPluginError.canRefresh(failure)) throw failure;
                    AppLog.w("JarChannel", "Cached plugin entry failed, checking for a replacement", failure);
                    try {
                        selected = OfficialJarRelease.recoverLoadFailure(context, spec.url, initial);
                    } catch (InterruptedException cancelled) {
                        Thread.currentThread().interrupt();
                        throw cancelled;
                    } catch (Exception unavailable) {
                        AppLog.w("JarChannel", "Unable to check for a replacement", unavailable);
                        throw failure;
                    }
                    if (selected.equals(initial)) throw failure;
                    loaded = preparePlugin(spec, selected);
                }
                final PreparedPlugin prepared = loaded;
                final File jar = selected;
                main.post(()->{
                    if(destroyed||token!=generation||!callback.current())return;
                    ChannelPlugin incoming=null;
                    try {
                        incoming=prepared.constructor.newInstance();
                        View content=incoming.create(context,prepared.loader,spec.config,new PluginHost(){
                            public ChannelPlugin.PlayerUi createPlayerUi(ChannelPlugin.PlayerControls playback) {
                                if (!(context instanceof android.app.Activity))
                                    throw new IllegalStateException("播放控件需要 Activity");
                                boolean television = context instanceof MainActivity
                                        ? ((MainActivity) context).isTelevisionDevice()
                                        : (context.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_TYPE_MASK)
                                                == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION;
                                VideoControlsOverlay controls = new VideoControlsOverlay((android.app.Activity) context, playback, television);
                                return new ChannelPlugin.PlayerUi() {
                                    public View view() { return controls; }
                                    public void show() { controls.show(); }
                                    public void hide() { controls.hide(); }
                                    public boolean visible() { return controls.visible(); }
                                    public boolean surfaceGesture(android.view.MotionEvent event) { return controls.handleSurfaceGesture(event); }
                                    public boolean remoteKey(android.view.KeyEvent event) { return controls.remoteKey(event); }
                                    public void dispose() { controls.hide(); }
                                };
                            }
                            public okhttp3.OkHttpClient httpClient(){return NetworkClient.sharedClient();}
                            public boolean isFullscreenEnabled(){return FullscreenPolicy.isEnabled(context);}
                            public void setFullscreenEnabled(boolean enabled){
                                if(token==generation&&callbackCurrent()&&context instanceof MainActivity)
                                    ((MainActivity)context).setFullscreenStartup(enabled);
                            }
                            public boolean isPlaybackDebugEnabled(){
                                return context instanceof MainActivity&&((MainActivity)context).isPlaybackDebugEnabled();
                            }
                            public void setPlaybackDebugEnabled(boolean enabled){
                                if(token==generation&&callbackCurrent()&&context instanceof MainActivity)
                                    ((MainActivity)context).setPlaybackDebugEnabled(enabled);
                            }
                            public void reportPlaybackDiagnostics(Object session,Bundle diagnostics){
                                if(token!=generation||!callbackCurrent())return;
                                if(session==null||diagnostics==null)clearPlaybackReport();
                                else playbackReport=new PlaybackReport(session,diagnostics);
                            }
                            public JSONObject python(JSONObject request) throws Exception {
                                if (Thread.currentThread().isInterrupted()) throw new IOException("频道已关闭");
                                return InstalledPlugins.python(context, request);
                            }
                            public void javascript(String source, ChannelPlugin.ScriptHost host) throws Exception {
                                NativeQuickJs.executeModule(source, new NativeQuickJs.Host() {
                                    public String invoke(int op, String[] arguments) throws Exception {
                                        return host.invoke(op, arguments);
                                    }
                                    public boolean isCancelled() { return host.isCancelled(); }
                                });
                            }
                            public boolean reportsVodPlaybackFailures() { return true; }
                            public boolean prepareVod() {
                                if (token != generation || !callback.current() || !playingVod()) return false;
                                callback.prepareVod();
                                return true;
                            }
                            public boolean stopVod() {
                                if (token != generation || !callback.current() || !resumeFromVod()) return false;
                                callback.stopVod();
                                return true;
                            }
                            public void playVod(String url, JSONObject headers) { playVod(url,headers,""); }
                            public void playVod(String url, JSONObject headers, String title) {
                                playVod(url, headers, title, true);
                            }
                            public void playVod(String url, JSONObject headers, String title, boolean showControlsOnStart) {
                                if(token!=generation||!callback.current()||view==null) return;
                                clearPlaybackReport();
                                vodTitle=title==null?"":title.trim();
                                showVodControlsOnStart=showControlsOnStart;
                                playingVod=true;
                                view.setVisibility(View.GONE);
                                hideHostVideo(false);
                                callback.playVod(url,headers);
                            }
                            public void chooseDirectory(android.webkit.ValueCallback<android.net.Uri[]> selected){
                                if(token!=generation||!callbackCurrent()){selected.onReceiveValue(null);return;}
                                if(context instanceof android.app.Activity)filePicker.openDirectory((android.app.Activity)context,selected);
                                else selected.onReceiveValue(null);
                            }
                            public void chooseFiles(android.webkit.ValueCallback<android.net.Uri[]> callback,String accept,boolean multiple){
                                if(token!=generation||!callbackCurrent()){callback.onReceiveValue(null);return;}
                                if(context instanceof android.app.Activity)filePicker.open((android.app.Activity)context,callback,accept,multiple);
                                else callback.onReceiveValue(null);
                            }
                            private boolean callbackCurrent(){return callback.current();}
                            public void play(String url){if(token==generation&&callback.current())callback.play(url);}
                            public void status(String message){if(token==generation&&callback.current())callback.status(message);}
                            public void configureBrowser(android.webkit.WebView web){
                                if(token!=generation||!callback.current())return;
                                if(browser!=web){browser=web;nativeUserAgent=web.getSettings().getUserAgentString();
                                    if("ntv-channel-media".equals(web.getTag()))browserProfile=new DesktopWebProfile(web);
                                    web.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(browser==web)applyBrowser();});}
                                applyBrowser();
                            }
                        });
                        if(content==null||content.getParent()!=null)throw new IOException("插件界面无效");
                        plugin=incoming;view=content;
                        blockHostChannelClick=prepared.blockHostChannelClick;
                        // Above media/artwork/browser, below subtitle, HUD and channel menus.
                        int browserIndex = root.indexOfChild(root.findViewById(R.id.web_source));
                        root.addView(content, browserIndex + 1, new FrameLayout.LayoutParams(-1, -1));
                        if (incoming instanceof ChannelPlugin.NativePage) {
                            hideHostVideo(true);
                            // On some legacy windows the new fullscreen view is attached
                            // before it receives a usable layout pass.
                            scheduleFullscreenLayout(content);
                        }
                        callback.ready();
                        if (spec.officialRelease && token == generation && callback.current())
                            watchRelease(spec.url, jar, token);
                        if(plugin instanceof ChannelPlugin.NativePage&&context instanceof MainActivity)
                            ((MainActivity)context).scheduleVideoInfoRefresh();
                    } catch(Exception|LinkageError e) {
                        if(incoming!=null)try{incoming.dispose();}catch(Throwable ignored){}
                        AppLog.e("JarChannel", "Plugin startup failed sdk=" + Build.VERSION.SDK_INT, e);
                        callback.status("频道插件启动失败："+JarPluginError.describe(e, true));
                    }
                });
            } catch(Exception|LinkageError e) {
                AppLog.e("JarChannel", "Plugin load failed sdk=" + Build.VERSION.SDK_INT, e);
                String detail = JarPluginError.describe(e, false);
                main.post(()->{if(!destroyed&&token==generation&&callback.current())callback.status("频道插件加载失败："+detail);});
            }
        });
    }

    private void watchRelease(String url, File running, int token) {
        AppLog.i("JarChannel", "Release opened " + running.getName());
        releaseCheck = new Runnable() {
            @Override public void run() {
                if (!active || destroyed || token != generation || releaseCheck != this) return;
                OfficialJarRelease.checkForUpdate(context, url, running, () -> main.post(() -> {
                    if (destroyed || token != generation || releaseCheck != this || !active) return;
                    main.removeCallbacks(this);
                    releaseCheck = null;
                    if (callback != null && callback.current())
                        android.widget.Toast.makeText(context, "频道插件已更新，重新进入后生效",
                                android.widget.Toast.LENGTH_LONG).show();
                }));
                main.postDelayed(this, 120000L);
            }
        };
        releaseCheck.run();
    }

    private PreparedPlugin preparePlugin(JarChannelSource spec, File jar) throws Exception {
        // Dalvik has a small per-process LinearAlloc area. Re-entering the same
        // verified, SHA-pinned channel must not load its DEX classes again. Local
        // installs can change in place and cannot safely be keyed by filename.
        boolean pinnedDalvik = Build.VERSION.SDK_INT <= 19 && spec.installed.isEmpty() && spec.sha != null;
        if (!pinnedDalvik && !OfficialJarRelease.matches(spec.url))
            return new PreparedPlugin(context, jar, spec.installed);
        String path = jar.getAbsolutePath();
        PreparedPlugin prepared = preparedReleases.get(path);
        if (prepared == null) {
            prepared = new PreparedPlugin(context, jar, spec.installed);
            preparedReleases.put(path, prepared);
        }
        return prepared;
    }

    private void scheduleFullscreenLayout(View content) {
        int token = generation;
        main.postDelayed(() -> {
            if (token == generation) layoutUnmeasuredChild(content);
        }, 100L);
    }

    private void layoutUnmeasuredChild(View content) {
        if (content.getParent() != root || !content.isShown()
                || content.getWidth() > 0 && content.getHeight() > 0) return;
        int left = root.getPaddingLeft(), top = root.getPaddingTop();
        int right = root.getWidth() - root.getPaddingRight();
        int bottom = root.getHeight() - root.getPaddingBottom();
        if (right <= left || bottom <= top) return;
        try {
            content.measure(View.MeasureSpec.makeMeasureSpec(right - left, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(bottom - top, View.MeasureSpec.EXACTLY));
            content.layout(left, top, right, bottom);
        } catch (RuntimeException | LinkageError error) {
            failNativePage("layout", error);
        }
    }

    void update(long position,boolean playing) {
        if(callback!=null&&!callback.current()){close();return;}
        if(plugin!=null)try{plugin.update(position,playing);}catch(Throwable error){failNativePage("update",error);}
    }
    void close() {
        generation++;
        if (releaseCheck != null) main.removeCallbacks(releaseCheck);
        releaseCheck = null;
        callback=null;
        clearPlaybackReport();
        playingVod=false;
        blockHostChannelClick=false;
        hideHostVideo(false);
        if(browserProfile!=null){browserProfile.dispose();browserProfile=null;}
        browser=null;
        filePicker.cancel();
        if(view!=null){root.removeView(view);view=null;}
        if(plugin!=null){try{plugin.dispose();}catch(Throwable error){xiao.bu.tv.AppLog.w("JarChannel","Plugin dispose",error);}plugin=null;}
    }
    void destroy(){destroyed=true;close();worker.shutdownNow();preparedReleases.evictAll();}
    boolean fileResult(int request,int result,android.content.Intent data){return filePicker.result(request,result,data);}
    void configure(String resolution,float scale){this.resolution=resolution;pageScale=scale;applyBrowser();}
    private void applyBrowser(){
        if(browser==null)return;
        if(browserProfile!=null){
            android.content.SharedPreferences prefs=context.getSharedPreferences(MainActivity.PREFERENCES,0);
            String mode=prefs.getString("web_view_user_agent","windows"),version=prefs.getString("web_view_browser_version","native");
            String ua="native".equals(mode)?nativeUserAgent:"ipad".equals(mode)?DesktopWebProfile.ipadUserAgent(nativeUserAgent,version):DesktopWebProfile.userAgent(mode,nativeUserAgent,version);
            if(!ua.equals(browser.getSettings().getUserAgentString()))browser.getSettings().setUserAgentString(ua);
            int width=JarBrowserViewport.width(resolution);
            int height=browser.getWidth()>0?Math.max(1,Math.round(width*browser.getHeight()/(float)browser.getWidth())):width*9/16;
            browserProfile.update(mode,nativeUserAgent,version,width,height,pageScale);
            browserProfile.applyToCurrentDocument();
        }
        JarBrowserViewport.apply(browser,resolution,pageScale);
    }
    boolean visible(){return view!=null&&view.isShown();}
    boolean showsNativePage(){return visible()&&plugin instanceof ChannelPlugin.NativePage&&!playingVod;}
    boolean blocksHostChannelClick(){return blockHostChannelClick&&plugin!=null&&callback!=null&&callback.current();}
    PlaybackReport playbackReport(){return visible()&&callback!=null&&callback.current()?playbackReport:null;}
    private void clearPlaybackReport(){
        if(playbackReport==null)return;
        playbackReport=null;
        if(context instanceof MainActivity)((MainActivity)context).clearPluginPlaybackDiagnostics();
    }
    boolean playingVod() { return playingVod && view != null; }
    boolean suppressVodStartupControls() { return playingVod() && !showVodControlsOnStart; }
    String vodTitle() { return playingVod ? vodTitle : ""; }
    boolean showVodEpisodes() {
        if (!playingVod() || !(plugin instanceof ChannelPlugin.NativePage)) return false;
        try {
            return ((ChannelPlugin.NativePage) plugin).showEpisodes();
        } catch (LinkageError oldPlugin) {
            return false;
        }
    }
    boolean hasVodRoutes() {
        if (!playingVod() || !(plugin instanceof ChannelPlugin.NativePage)) return false;
        try { return ((ChannelPlugin.NativePage) plugin).hasPlaybackRoutes(); }
        catch (LinkageError oldPlugin) { return false; }
    }
    void showVodRoutes() {
        if (!playingVod() || !(plugin instanceof ChannelPlugin.NativePage)) return;
        try { ((ChannelPlugin.NativePage) plugin).showPlaybackRoutes(); }
        catch (LinkageError oldPlugin) { }
    }
    Boolean vodFavoriteState() {
        if (!playingVod() || !(plugin instanceof ChannelPlugin.NativePage)) return null;
        try { return ((ChannelPlugin.NativePage) plugin).playbackFavoriteState(); }
        catch (LinkageError oldPlugin) { return null; }
    }
    void toggleVodFavorite() {
        if (!playingVod() || !(plugin instanceof ChannelPlugin.NativePage)) return;
        try { ((ChannelPlugin.NativePage) plugin).togglePlaybackFavorite(); }
        catch (LinkageError oldPlugin) { }
    }
    boolean continueVodPlayback() {
        if (!playingVod() || callback == null || !callback.current()
                || !(plugin instanceof ChannelPlugin.NativePage)) return false;
        ChannelPlugin.NativePage page = (ChannelPlugin.NativePage) plugin;
        try {
            try { return page.continueVodPlayback(); }
            catch (AbstractMethodError | NoSuchMethodError olderPlugin) { page.onVodPlaybackCompleted(); }
        } catch (RuntimeException | LinkageError error) {
            AppLog.w("JarChannel", "Plugin playback completion callback", error);
        }
        return false;
    }
    boolean returnFromFailedVod(String reason) {
        if (!playingVod || view == null || callback == null || !callback.current() || !(plugin instanceof ChannelPlugin.NativePage)) {
            return false;
        }
        try {
            return ((ChannelPlugin.NativePage) plugin).onVodPlaybackFailed(reason) && resumeFromVod();
        } catch (RuntimeException | LinkageError error) {
            xiao.bu.tv.AppLog.w("JarChannel", "Plugin playback failure callback", error);
            return false;
        }
    }
    boolean resumeFromVod() {
        if (!playingVod || view==null) return false;
        playingVod=false;
        hideHostVideo(true);
        view.setVisibility(View.VISIBLE);
        view.requestFocus();
        if (plugin instanceof ChannelPlugin.NativePage) scheduleFullscreenLayout(view);
        return true;
    }
    private void hideHostVideo(boolean hidden) {
        if (hostVideoHidden == hidden) return;
        View output = root.findViewById(R.id.video_surface);
        if (output == null) return;
        if (hidden) hostVideoVisibility = output.getVisibility();
        hostVideoHidden = hidden;
        output.setVisibility(hidden ? View.INVISIBLE : hostVideoVisibility);
        // Returning to the plugin replaces the host output to discard the last frame.
        // Its next VOD session needs a usable layout before it can create a Surface.
        if (!hidden && playingVod) scheduleFullscreenLayout(output);
    }
    boolean goBackIfPossible(){
        if(visible()&&plugin instanceof ChannelPlugin.NativePage) {
            try { if(((ChannelPlugin.NativePage)plugin).onBack())return true; }
            catch(RuntimeException|LinkageError error){failNativePage("back",error);return true;}
        }
        if(!visible()||browser==null||!browser.canGoBack())return false;
        browser.goBack();return true;
    }
    boolean dispatchMedia(android.view.KeyEvent event){
        if(visible()&&plugin instanceof ChannelPlugin.NativePage){
            try{return view.dispatchKeyEvent(event);}
            catch(RuntimeException|LinkageError error){failNativePage("key",error);return true;}
        }
        if(!visible()||browser==null||!"ntv-channel-media".equals(browser.getTag()))return false;
        String action;
        switch(event.getKeyCode()){
            case android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:action="toggle";break;
            case android.view.KeyEvent.KEYCODE_MEDIA_PLAY:action="play";break;
            case android.view.KeyEvent.KEYCODE_MEDIA_PAUSE:action="pause";break;
            case android.view.KeyEvent.KEYCODE_MEDIA_STOP:action="stop";break;
            case android.view.KeyEvent.KEYCODE_MEDIA_NEXT:action="nexttrack";break;
            case android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS:action="previoustrack";break;
            default:return false;
        }
        if(event.getAction()==android.view.KeyEvent.ACTION_DOWN&&event.getRepeatCount()==0)
            browser.evaluateJavascript("window.__NTV_FOLIA_FULL__&&window.__NTV_FOLIA_FULL__.media('"+action+"')",null);
        return true;
    }
    // Dispatch real pointer sequences to the plugin, preserving native WebView hit testing.
    boolean dispatchPointer(android.view.MotionEvent source, boolean rootCoordinates) {
        if (!visible()) return false;
        android.view.MotionEvent event = android.view.MotionEvent.obtain(source);
        try {
            if (!rootCoordinates) {
                int[] location = new int[2]; root.getLocationOnScreen(location);
                event.offsetLocation(source.getRawX()-source.getX()-location[0],
                        source.getRawY()-source.getY()-location[1]);
            }
            event.offsetLocation(root.getScrollX()-view.getLeft(), root.getScrollY()-view.getTop());
            android.graphics.Matrix inverse = new android.graphics.Matrix();
            if (view.getMatrix().invert(inverse)) event.transform(inverse);
            int action = event.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_DOWN) view.requestFocus();
            if (action == android.view.MotionEvent.ACTION_DOWN || action == android.view.MotionEvent.ACTION_UP
                    || action == android.view.MotionEvent.ACTION_MOVE || action == android.view.MotionEvent.ACTION_CANCEL)
                view.dispatchTouchEvent(event);
            else view.dispatchGenericMotionEvent(event);
            return true;
        } catch(RuntimeException|LinkageError error) {
            failNativePage("pointer",error);return true;
        } finally { event.recycle(); }
    }
    void inputText(String text) {
        if (!showsNativePage()) return;
        View editor = view.findFocus();
        if (!(editor instanceof EditText) || !editor.isShown() || !editor.isEnabled()) return;
        try {
            InputConnection input = editor.onCreateInputConnection(new EditorInfo());
            if (input != null) input.commitText(text, 1);
        } catch (RuntimeException | LinkageError error) {
            failNativePage("text input", error);
        }
    }
    boolean dispatchKey(android.view.KeyEvent event){if(!visible())return false;if(browser!=null){browser.requestFocus();return browser.dispatchKeyEvent(event);}return view.dispatchKeyEvent(event);}
    boolean hasNativeFocus(){return visible()&&browser==null&&view.hasFocus();}
    void setActive(boolean active){
        if (this.active != active && releaseCheck != null) {
            main.removeCallbacks(releaseCheck);
            if (active) main.post(releaseCheck);
        }
        this.active = active;
        if(plugin instanceof ChannelPlugin.NativePage){
            try{((ChannelPlugin.NativePage)plugin).setActive(active);}
            catch(RuntimeException|LinkageError error){failNativePage("active",error);return;}
        }
        if(browser!=null){if(active)browser.onResume();else{update(0,false);browser.onPause();}}
    }
    private void failNativePage(String action,Throwable error){
        xiao.bu.tv.AppLog.w("JarChannel","Plugin "+action,error);
        Callback owner=callback;
        close();
        if(owner!=null&&owner.current())owner.status("频道页面运行失败，请重新进入");
    }
    private File download(JarChannelSource spec) throws Exception {
        File dir=new File(context.getFilesDir(),"channel-jars");
        if(!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory())throw new IOException("无法创建插件目录");
        if (spec.officialRelease) return OfficialJarRelease.download(context, spec.url, dir, false);
        File jar=new File(dir,spec.sha+".jar");
        if(jar.exists()) {
            try(InputStream in=new FileInputStream(jar)) {
                if(spec.sha.equals(TvbusBundle.sha(RadioUiCatalog.read(in,InstalledPlugins.LIMIT)))) return jar;
            }
            if(!jar.delete())throw new IOException("无法清理损坏插件");
        }
        File temp=File.createTempFile("install-",".tmp",dir);
        try {
            // Verify each mirror before marking it healthy, including HTTP 200 error pages.
            RadioUiCatalog.downloadVerifiedRelease(OfficialJarRelease.pinnedRoutes(spec.url),temp,-1,spec.sha);
            if(!temp.setReadOnly())throw new IOException("无法将插件文件设为只读，请检查文件权限");
            if(!temp.renameTo(jar))throw new IOException("无法保存插件，请检查应用存储是否可写");
            return jar;
        } finally {temp.delete();}
    }
}
