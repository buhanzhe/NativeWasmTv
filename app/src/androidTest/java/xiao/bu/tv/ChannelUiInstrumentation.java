package xiao.bu.tv;

import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ListView;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.List;

/** Tests keys without committing channel changes or changing saved preferences. */
public final class ChannelUiInstrumentation extends Instrumentation {
    private MainActivity activity;
    private Throwable failure;
    private boolean epgOnly;
    private boolean logoOnly;
    private boolean cacheOnly;
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        epgOnly = args != null && "true".equals(args.getString("epgOnly"));
        logoOnly = args != null && "true".equals(args.getString("logoOnly"));
        cacheOnly = args != null && "true".equals(args.getString("cacheOnly"));
        start();
    }
    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private static Object get(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object);
    }
    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); field.set(object,value);
    }
    private static Object call(Object object, String name) throws Exception {
        Method method=object.getClass().getDeclaredMethod(name); method.setAccessible(true); return method.invoke(object);
    }
    private interface Check { void run() throws Exception; }
    private void main(final Check check) throws Exception {
        runOnMainSync(new Runnable() { @Override public void run() {
            try { check.run(); } catch (Throwable error) { failure=error; }
        }});
        if (failure != null) throw new Exception(failure);
    }
    private void key(int code) { activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code)); }
    private void pass(String text) { Bundle result=new Bundle(); result.putString("stream","PASS "+text+"\n"); sendStatus(0,result); }

    private void uiScalePolicy() {
        check(Math.abs(UiScalePolicy.viewportScale(1920, 1080, 3f) * 46f - 44f) < .1f,
                "1080p high-DPI baseline must be 44dp");
        check(Math.abs(UiScalePolicy.viewportScale(800, 480, 1.5f) * 46f - 44f) < .1f,
                "480p baseline must be 44dp");
        check(UiScalePolicy.viewportScale(1280, 720, 4f) * 46f * 4f <= 120.1f,
                "Small screen must retain six rows");
        float baseline = UiScalePolicy.resolve(1920, 1080, "auto", -1f, 3f);
        check(Math.abs(UiScalePolicy.resolve(1920, 1080, "standard", -1f, 3f)-baseline)<.001f,
                "Standard must match automatic baseline");
        check(Math.abs(UiScalePolicy.resolve(1920, 1080, "small", -1f, 3f)/baseline-.8f)<.02f,
                "80% must adjust automatic baseline");
        check(Math.abs(UiScalePolicy.resolve(1920, 1080, "extra_extra_large", -1f, 3f)/baseline-2f)<.02f,
                "200% must adjust automatic baseline");
        pass("44dp baseline, screen height bounds and relative display-size presets");
    }

    private void logoCache() throws Exception {
        final File directory = new File(getTargetContext().getCacheDir(), "logo-regression-" + System.nanoTime());
        check(directory.mkdirs(), "Cannot create logo fixture directory");
        final Context context = new ContextWrapper(getTargetContext()) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getCacheDir() { return directory; }
        };
        final android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(248, 120, android.graphics.Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(android.graphics.Color.BLUE);
        java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png);
        final byte[] bytes = png.toByteArray();
        final java.net.ServerSocket server = new java.net.ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"));
        final java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
        Thread peer = new Thread(new Runnable() { public void run() {
            while (!server.isClosed()) {
                try {
                    java.net.Socket socket = server.accept();
                    try {
                        socket.setSoTimeout(3000);
                        java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(), "UTF-8"));
                        String line;
                        while ((line = reader.readLine()) != null && line.length() > 0) { }
                        requests.incrementAndGet();
                        java.io.OutputStream output = socket.getOutputStream();
                        output.write(("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: " + bytes.length + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                        output.write(bytes); output.flush();
                    } finally { socket.close(); }
                } catch (Exception ignored) { if (!server.isClosed()) return; }
            }
        }}, "logo-cache-test-peer");
        peer.start();
        final ChannelLogoLoader[] loader = new ChannelLogoLoader[1];
        final android.widget.ImageView[] image = new android.widget.ImageView[1];
        final ChannelLogoCache disk = new ChannelLogoCache(directory);
        final String url = "http://127.0.0.1:" + server.getLocalPort() + "/logo.png";
        final String cacheKey = ChannelLogoLoader.cacheKey(context,"测试频道",url);
        try {
            for (int stage = 0; stage < 4; stage++) {
                if (stage == 2) check(disk.fileFor(cacheKey).setLastModified(System.currentTimeMillis() - ChannelLogoCache.VALID_MS - 1000L), "Cannot expire PNG fixture");
                if (stage == 3) {
                    FileOutputStream broken = new FileOutputStream(disk.fileFor(cacheKey));
                    try { broken.write(new byte[]{1, 2, 3}); } finally { broken.close(); }
                }
                main(new Check() { public void run() {
                    if (loader[0] != null) loader[0].close();
                    loader[0] = new ChannelLogoLoader();
                    image[0] = new android.widget.ImageView(context);
                    loader[0].load(image[0], "测试频道", url);
                }});
                final boolean[] visible = {false};
                long deadline = SystemClock.uptimeMillis() + 5000L;
                while (!visible[0] && SystemClock.uptimeMillis() < deadline) {
                    main(new Check() { public void run() { visible[0] = image[0].getVisibility() == View.VISIBLE && image[0].getDrawable() != null; }});
                    if (!visible[0]) SystemClock.sleep(20);
                }
                check(visible[0], "Logo did not display at stage " + stage);
                check(requests.get() == (stage < 2 ? 1 : stage), "Repeated network request or stale PNG at stage " + stage);
                check(disk.read(cacheKey, System.currentTimeMillis()) != null, "Successful image not cached as PNG");
            }
            File file = disk.fileFor(cacheKey);
            check(disk.read(cacheKey, file.lastModified() + ChannelLogoCache.VALID_MS) == null, "PNG survived 24h expiry");
            check(disk.read(cacheKey, file.lastModified() - 1L) == null, "Clock rollback extends cache");
            check(disk.fileFor("../频道").getCanonicalFile().getParentFile().equals(file.getCanonicalFile().getParentFile()), "Unsafe cache name");
            pass("PNG cache: cold loader reuses source-specific cache; 24h expiry and corrupt file redownload; cached image displays");
            int before = requests.get();
            Channel[] rows = new Channel[141];
            StringBuilder xml = new StringBuilder("<tv>");
            for (int i = 0; i < 140; i++) {
                String id = "fixture" + i;
                xml.append("<channel id='").append(id).append("'><icon src='").append(url)
                        .append("?i=").append(i).append("'/></channel>");
                rows[i] = new Channel("" + i, id, id, "http://example.test", null, null, null, id);
            }
            rows[140] = new Channel("141", "同台另一名称", "duplicate", "http://example.test", null, null)
                    .withLogo(url + "?i=12");
            EpgManager manager = new EpgManager(context);
            Method parse = EpgManager.class.getDeclaredMethod("parse", byte[].class);
            parse.setAccessible(true);
            Object parsed = parse.invoke(null, (Object)xml.append("</tv>").toString().getBytes("UTF-8"));
            Object guide = get(manager, "guide");
            Method merge = EpgManager.class.getDeclaredMethod("mergeGuide", guide.getClass(), guide.getClass());
            merge.setAccessible(true);
            merge.invoke(null, guide, parsed);
            ChannelCatalog.Group[] groups = {new ChannelCatalog.Group("测试", 0, rows)};
            long began = SystemClock.elapsedRealtime();
            main(() -> {
                loader[0].prepare(context, groups, manager, 0, 40);
                loader[0].cancelVisible();
            });
            while (get(loader[0], "sweep") != null && SystemClock.elapsedRealtime() - began < 45000)
                SystemClock.sleep(20);
            check(get(loader[0], "sweep") == null, "Background sweep did not finish");
            check(requests.get() == before + 140, "Logo sweep did not deduplicate: " + (requests.get() - before));
            for (int i = 0; i < 140; i++)
                check(disk.fresh(ChannelLogoLoader.cacheKey(context, rows[i].name, manager.logoFor(rows[i])),
                        System.currentTimeMillis()), "Missing prefetched logo " + i);
            main(() -> {
                for (int i = 36; i < 48; i++) {
                    android.widget.ImageView target = new android.widget.ImageView(context);
                    loader[0].load(target, rows[i].name, manager.logoFor(rows[i]));
                    check(target.getDrawable() != null, "First screen bind waited for I/O: " + i);
                }
                loader[0].close();
                loader[0] = new ChannelLogoLoader();
                loader[0].prepare(context, groups, manager, 0, 40);
            });
            long reuse = SystemClock.elapsedRealtime();
            while (get(loader[0], "sweep") != null && SystemClock.elapsedRealtime() - reuse < 5000)
                SystemClock.sleep(10);
            check(get(loader[0], "sweep") == null && requests.get() == before + 140, "Cold disk reuse fetched logos");
            pass("140 distinct PNGs, 141 rows, closed menu, 12 synchronous first-screen binds; warm "
                    + (reuse - began) + " ms, cold disk reuse " + (SystemClock.elapsedRealtime() - reuse) + " ms, no refetch");
        } finally {
            main(new Check() { public void run() { if (loader[0] != null) loader[0].close(); }});
            server.close(); peer.join(1000); bitmap.recycle();
            File folder = new File(directory, "channel-logos-v1");
            File[] files = folder.listFiles();
            if (files != null) for (File file : files) file.delete();
            folder.delete(); directory.delete();
        }
    }

    private static File fixture(File parent, String name, int size) throws Exception {
        File file = new File(parent, name);
        file.getParentFile().mkdirs();
        try (FileOutputStream output = new FileOutputStream(file)) { output.write(new byte[size]); }
        return file;
    }

    private static org.json.JSONObject cacheRequest(int port, String body, int expected) throws Exception {
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                new java.net.URL("http://127.0.0.1:" + port + "/api/system/cache").openConnection();
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(30000);
        try {
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                try (java.io.OutputStream out = conn.getOutputStream()) { out.write(body.getBytes("UTF-8")); }
            }
            check(conn.getResponseCode() == expected, "Unexpected HTTP " + conn.getResponseCode());
            if (expected != 200) return null;
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                return new org.json.JSONObject(reader.readLine());
            }
        } finally { conn.disconnect(); }
    }

    private void systemCache() throws Exception {
        Context app = getTargetContext();
        check("xiao.bu.tv.cacheprobe".equals(app.getPackageName()), "Use an isolated cacheprobe APK");
        app.getSharedPreferences(MainActivity.PREFERENCES,0).edit().putBoolean("epg_enabled",false)
                .putBoolean("epg_show_logos",false).commit();
        activity = (MainActivity)startActivitySync(new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            long deadline = SystemClock.elapsedRealtime() + 12000;
            LocalControlServer server;
            do {
                SystemClock.sleep(100);
                server = (LocalControlServer)get(activity, "controlServer");
            } while ((server == null || server.getPort() <= 0) && SystemClock.elapsedRealtime() < deadline);
            check(server != null && server.getPort() > 0, "Local control unavailable");
            int port = server.getPort();
            File cache = app.getCacheDir(), files = app.getFilesDir();
            EpgManager guide = (EpgManager)get(activity, "epgManager");
            java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
            guide.rebuild(new String[0], false, ready::countDown);
            check(ready.await(5, java.util.concurrent.TimeUnit.SECONDS), "EPG write stalled");
            File png = fixture(cache, ChannelLogoCache.DIRECTORY + "/fixture.png", 4000);
            File xml = fixture(files, "epg-guide-cache.xml", 2000);
            File script = fixture(cache, "ku9-scripts/fixture.js", 3000);
            File web = fixture(cache, "browser/fixture.bin", 6000);
            File buffer = fixture(cache, "bl-vod.buffer", 8000);
            File keep = fixture(files, "channel-jars/protected.jar", 1500);
            File playlist = fixture(files, "online-playlist-fixture.txt", 500);
            File media = fixture(cache, "quick-media-123.mp4", 2000);
            File unknown = fixture(cache, "user.bin", 5000);
            try (java.io.RandomAccessFile lease = new java.io.RandomAccessFile(new File(cache, "bl-vod.lock"),"rw")) {
                java.nio.channels.FileLock lock = lease.getChannel().lock();
                org.json.JSONObject size = cacheRequest(port, null, 200);
                check(size.getLong("images") >= 4000 && size.getLong("epg") > 2000 && size.getLong("web") >= 6000
                        && size.getLong("other") == 3000, "Wrong category sizes " + size);
                cacheRequest(port, "{}", 400);
                check(png.exists() && web.exists(), "Unconfirmed request cleared cache");
                org.json.JSONObject cleared = cacheRequest(port, "{\"confirm\":true}", 200);
                check(cleared.getLong("clearedBytes") >= 15000 && cleared.getString("warning").isEmpty(), "Clear failed " + cleared);
                check(!png.exists() && !xml.exists() && !script.exists() && !web.exists()
                        && !app.getDatabasePath(EpgManager.DATABASE_NAME).exists(), "Expected cache retained");
                check(buffer.exists() && keep.exists() && playlist.exists() && media.exists() && unknown.exists(), "Protected data lost");
                lock.release();
                check(buffer.setLastModified(NtvApplication.STARTED_AT - 60000), "Cannot model an abandoned buffer");
                check(cacheRequest(port, null, 200).getLong("other") == 8000, "Abandoned buffer not detected");
                org.json.JSONObject again = cacheRequest(port, "{\"confirm\":true}", 200);
                check(!buffer.exists() && again.getLong("other") == 0, "Abandoned buffer retained");
                pass("System cache: GET " + size + " clear " + cleared + " retry " + again);
            }
            java.util.concurrent.CountDownLatch reopened = new java.util.concurrent.CountDownLatch(1);
            guide.rebuild(new String[0], false, reopened::countDown);
            check(reopened.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    && app.getDatabasePath(EpgManager.DATABASE_NAME).isFile(), "EPG database failed to reopen");
        } finally { runOnMainSync(activity::finish); }
    }

    private void epg() throws Exception {
        long day=EpgManager.dayStart(System.currentTimeMillis());
        SimpleDateFormat format=new SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US);
        String start=format.format(new Date(day)), stop=format.format(new Date(day+3600000L));
        String xml="<tv><channel id='test'><display-name>Test</display-name><icon src='../logos/test.png'/></channel>"
                +"<channel id='orphan'><display-name>Logo only</display-name><icon src='https://images.example.test/icon.png'/></channel>"
                +"<channel id='invalid'><icon src='file:///test.png'/></channel>"
                +"<programme channel='test' start='"+start+"' stop='"+stop+"'><title>Midnight</title>"
                +"<icon src='https://images.example.test/program-poster.png'/></programme></tv>";
        Method parse=EpgManager.class.getDeclaredMethod("parse", byte[].class); parse.setAccessible(true);
        EpgManager manager=new EpgManager(getTargetContext());
        Object guide=parse.invoke(null,(Object)xml.getBytes("UTF-8"));
        Method resolve=EpgManager.class.getDeclaredMethod("resolveLogos",guide.getClass(),String.class);
        resolve.setAccessible(true);
        resolve.invoke(null,guide,"https://epg.example.test/feed/daily.xml");
        Method publish=EpgManager.class.getDeclaredMethod("publish",guide.getClass(),List.class,String.class);
        publish.setAccessible(true);
        publish.invoke(manager,guide,java.util.Collections.singletonList("https://epg.example.test/feed/daily.xml"),"test");
        Channel named=new Channel("1","Test","test","http://test",null,null);
        check("https://epg.example.test/logos/test.png".equals(manager.logoFor(named)),"Relative EPG logo/name match failed");
        Channel identified=new Channel("1","Different name","test","http://test",null,null,null,"test");
        check(manager.logoFor(named).equals(manager.logoFor(identified)),"EPG ID match failed");
        check("https://images.example.test/icon.png".equals(manager.logoFor(
                new Channel("2","Logo only","orphan","http://test",null,null))),"Logo requires programme data");
        check("https://playlist.example.test/logo.png".equals(manager.logoFor(named.withLogo(
                "https://playlist.example.test/logo.png"))),"Explicit playlist logo lost priority");
        check(manager.logoFor(new Channel("3","invalid","invalid","http://test",null,null)).isEmpty(),"Non-HTTP logo accepted");
        check(manager.logoFor(new Channel("4","Missing","missing","http://test",null,null)).isEmpty(),"Missing logo not hidden");
        pass("EPG channel icons: ID/name matching, relative URLs, no programme required, missing/invalid hidden; programme posters ignored");
        List<EpgManager.Program> programs=manager.programsFor(new Channel("1","Test","test","http://test",null,null));
        check(programs.size()==1,"Midnight programme was dropped");
        java.util.ArrayList<EpgManager.Program> list=new java.util.ArrayList<EpgManager.Program>(programs);
        list.add(programs.get(0));
        list.add(new EpgManager.Program(day-7200000L,day-3600000L,"Yesterday"));
        list.add(new EpgManager.Program(day+172800000L,day+176400000L,"Future"));
        check(new EpgDisplayCache().programsFor(list).size()==1,"Today filter/dedup failed");
        final File file=new File(getTargetContext().getCacheDir(),"epg-day-regression.tmp");
        Context wrapper=new ContextWrapper(getTargetContext()) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getFileStreamPath(String name) { return file; }
        };
        try {
            new FileOutputStream(file).close();
            EpgManager cached=new EpgManager(wrapper);
            Method fresh=EpgManager.class.getDeclaredMethod("isCacheFresh",File.class); fresh.setAccessible(true);
            check((Boolean)fresh.invoke(cached,file),"Today's cache not reused");
            check(file.setLastModified(day-1),"Cannot set fixture timestamp");
            check(!(Boolean)fresh.invoke(cached,file),"Yesterday's cache treated as today");
        } finally { file.delete(); }
        pass("EPG retains midnight, filters today, deduplicates, checks calendar-day cache");
        final EpgManager rowGuide = new EpgManager(getTargetContext());
        String rowXml = "<tv><channel id='row'><display-name>菜单测试</display-name></channel>"
                + "<programme channel='row' start='" + format.format(new Date(System.currentTimeMillis()-60000L))
                + "' stop='" + format.format(new Date(System.currentTimeMillis()+60000L))
                + "'><title>正在播出的节目</title></programme></tv>";
        publish.invoke(rowGuide, parse.invoke(null, (Object)rowXml.getBytes("UTF-8")), java.util.Collections.singletonList("https://example.test/epg.xml"), "test");
        main(new Check() { public void run() {
            ChannelListAdapter adapter = new ChannelListAdapter(getTargetContext(), new UiScaleHelper());
            try {
                adapter.setEpgManager(rowGuide);
                adapter.showChannels(0, new Channel[]{
                    new Channel("1", "菜单测试", "row", "http://test", null, null),
                    new Channel("2", "没有节目数据", "missing", "http://test", null, null)}, 0, 0, 0);
                android.widget.FrameLayout parent = new android.widget.FrameLayout(getTargetContext());
                View row = adapter.getView(0, null, parent);
                android.widget.TextView title = (android.widget.TextView)row.findViewById(R.id.channel_item_program);
                check(title.getVisibility() == View.VISIBLE && "正在播出的节目".equals(title.getText().toString()), "Current programme missing from row");
                check(row.findViewById(R.id.channel_group_count).getVisibility() == View.GONE, "Single source count is redundant");
                row = adapter.getView(1, row, parent);
                check(title.getVisibility() == View.VISIBLE && "暂无当前节目".contentEquals(title.getText()), "Recycled row lacks empty schedule placeholder");
                check(row.findViewById(R.id.channel_item_logo).getVisibility() == View.GONE, "Disabled logo remains visible");
            } finally { /* Adapter owns no logo requests or background resources. */ }
        }});
        pass("Channel rows show current EPG; recycled rows clear absent programme/logo; single source badge hidden");
    }

    @Override public void onStart() {
        Bundle result=new Bundle();
        try {
            uiScalePolicy();
            if (cacheOnly) {
                systemCache(); result.putString("stream", "SYSTEM CACHE CHECKS PASSED\n"); finish(-1,result); return;
            }
            if (logoOnly) {
                logoCache(); result.putString("stream", "LOGO CACHE CHECKS PASSED\n"); finish(-1,result); return;
            }
            epg();
            if (epgOnly) {
                result.putString("stream","EPG CHECKS PASSED\n"); finish(-1,result); return;
            }
            setInTouchMode(false);
            activity=(MainActivity)startActivitySync(new Intent(getTargetContext(),MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            SystemClock.sleep(3500);
            final int originalGroup=(Integer)get(activity,"currentGroupIndex");
            final int originalIndex=(Integer)get(activity,"currentChannelIndex");
            final boolean reverse=(Boolean)get(activity,"reverseUpDown");
            try {
                main(new Check() { public void run() throws Exception {
                    call(activity,"closeManagementPanel"); call(activity,"closeChannelList");
                    View root = (View)get(activity,"root");
                    long now = SystemClock.uptimeMillis();
                    int captureGeneration = (Integer)get(activity,"channelSwipeCaptureGeneration");
                    Method begin = MainActivity.class.getDeclaredMethod("beginPlaybackGesture", android.view.MotionEvent.class);
                    begin.setAccessible(true);
                    android.view.MotionEvent down = android.view.MotionEvent.obtain(now, now,
                            android.view.MotionEvent.ACTION_DOWN, root.getWidth() * .75f, root.getHeight() * .5f, 0);
                    begin.invoke(activity, down); down.recycle();
                    check((Integer)get(activity,"channelSwipeCaptureGeneration") == captureGeneration,
                            "Right-side tap started an unnecessary frame capture");
                    call(activity,"resetPlaybackGesture");
                    check((Integer)get(activity,"channelSwipeCaptureGeneration") == captureGeneration,
                            "Tap reset touched swipe visuals");
                    check(((View)get(activity,"channelSwitchBlackout")).getVisibility() != View.VISIBLE,
                            "Tap left black overlay visible");

                    int group=originalGroup;
                    for(int i=0;i<ChannelCatalog.GROUPS.length;i++) if(ChannelCatalog.GROUPS[i].channels.length>12) {group=i;break;}
                    check(ChannelCatalog.GROUPS[group].channels.length>4,"Need at least five channels");
                    set(activity,"currentGroupIndex",group);
                    set(activity,"currentChannelIndex",ChannelCatalog.GROUPS[group].channels.length/2);
                    int index=(Integer)get(activity,"currentChannelIndex");
                    for(boolean flipped:new boolean[]{false,true}) {
                        set(activity,"reverseUpDown",flipped);
                        for(int key:new int[]{KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_DOWN,
                                KeyEvent.KEYCODE_CHANNEL_UP,KeyEvent.KEYCODE_CHANNEL_DOWN}) {
                            call(activity,"cancelPendingRelativeSwitch");
                            key(key);
                            int step=(key==KeyEvent.KEYCODE_DPAD_UP||key==KeyEvent.KEYCODE_CHANNEL_UP)?-1:1;
                            if(flipped)step=-step;
                            check((Integer)get(activity,"pendingRelativeChannelIndex")==index+step,"Key reversal failed: "+key+" reverse="+flipped);
                            call(activity,"cancelPendingRelativeSwitch");
                        }
                    }
                    call(activity,"clearNumericChannelInput"); key(KeyEvent.KEYCODE_1);
                }});
                pass("DPAD and channel +/- keys, both reverse settings");
                SystemClock.sleep(1800);
                main(new Check() { public void run() throws Exception {
                    check("1".equals(get(activity,"numericChannelInput")),"Digit committed before older user entered next digit");
                    key(KeyEvent.KEYCODE_8);
                    check("18".equals(get(activity,"numericChannelInput")),"Second digit lost");
                    call(activity,"clearNumericChannelInput");
                    call(activity,"openChannelList");
                }});
                pass("1 then 8 after 1.8 seconds stays channel 18 input");
                SystemClock.sleep(350);
                main(new Check() { public void run() throws Exception {
                    View epg=(View)get(activity,"epgColumn");
                    check(epg.getVisibility()==View.GONE,"EPG expanded by default");
                    ListView list=(ListView)get(activity,"channelList");
                    check(!list.isVerticalScrollBarEnabled()
                            && !((ListView)get(activity,"groupList")).isVerticalScrollBarEnabled()
                            && !((ListView)get(activity,"epgList")).isVerticalScrollBarEnabled(), "Menu scrollbars remain visible");
                    View toggle=(View)get(activity,"epgToggle");
                    check(toggle.getLeft() >= list.getRight(), "EPG handle is not beside channel column");
                    check(list.getHeight() > ((View)get(activity,"channelListPanel")).getHeight() * 0.94f,
                            "Top/bottom chrome wastes menu height");
                    View selected=list.getSelectedView();
                    check(selected!=null,"No selected row");
                    check(selected.findViewById(R.id.channel_item_program)!=null, "Channel details missing");
                    int center=selected.getTop()+selected.getHeight()/2;
                    check(Math.abs(center-list.getHeight()/2)<=selected.getHeight(),"Selected channel not centered: "+center+" / "+list.getHeight()
                            +" padding="+list.getPaddingTop()+","+list.getPaddingBottom()+" first="+list.getFirstVisiblePosition()+" selected="+list.getSelectedItemPosition());
                    // Test row -> favorite -> EPG, independent of remembered menu focus.
                    set(activity,"favoriteActionFocused",false); call(activity,"updateFavoriteButton");
                    list.requestFocus();
                    key(KeyEvent.KEYCODE_DPAD_RIGHT);
                    check((Boolean)get(activity,"favoriteActionFocused"),"Channel favorite action not reachable");
                    key(KeyEvent.KEYCODE_DPAD_RIGHT);
                    check(epg.getVisibility()==View.VISIBLE,"Right did not expand EPG");
                    key(KeyEvent.KEYCODE_DPAD_LEFT);
                    if(epg.getVisibility()==View.VISIBLE) key(KeyEvent.KEYCODE_DPAD_LEFT);
                    check(epg.getVisibility()==View.GONE,"Left did not collapse EPG");
                }});
                pass("Menu defaults collapsed, selected channel centered, favorite header reachable");
                for(final boolean last:new boolean[]{false,true}) {
                    main(new Check() { public void run() throws Exception {
                        int group=(Integer)get(activity,"currentGroupIndex");
                        set(activity,"currentChannelIndex",last ? ChannelCatalog.GROUPS[group].channels.length-1 : 0);
                        call(activity,"openChannelList");
                    }});
                    SystemClock.sleep(250);
                    main(new Check() { public void run() throws Exception {
                        ListView list=(ListView)get(activity,"channelList");
                        View selected=list.getSelectedView();
                        check(selected!=null,"No boundary selection");
                        check(selected.getTop() >= 0 && selected.getBottom() <= list.getHeight(),
                                "Boundary channel is not visible, last="+last);
                        check(list.getPaddingTop() < selected.getHeight() && list.getPaddingBottom() < selected.getHeight(),
                                "Artificial boundary padding remains");
                        if (!last) check(list.getFirstVisiblePosition() == 0
                                        && selected.getTop() <= list.getListPaddingTop() + 2,
                                "First channel pushed down");
                    }});
                }
                pass("Boundary channels remain visible without artificial whitespace");
            } finally {
                failure=null;
                main(new Check() { public void run() throws Exception {
                    call(activity,"cancelPendingRelativeSwitch"); call(activity,"clearNumericChannelInput");
                    set(activity,"currentGroupIndex",originalGroup);set(activity,"currentChannelIndex",originalIndex);
                    set(activity,"reverseUpDown",reverse); activity.finish();
                }});
            }
            result.putString("stream","ALL CHECKS PASSED\n"); finish(-1,result);
        } catch(Throwable error) {
            result.putString("stream",android.util.Log.getStackTraceString(error));finish(0,result);
        }
    }
}
