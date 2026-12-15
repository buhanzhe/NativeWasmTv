package xiao.bu.channel.files;

import android.content.*;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import org.json.JSONObject;
import xiao.bu.tv.jar.ChannelPlugin;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** One native View with a media library, picture gallery and player. */
public final class FileBrowserPlugin implements ChannelPlugin, ChannelPlugin.NativePage {
    private Context context;
    private DirectoryHost host;
    private FrameLayout root, playback;
    private LinearLayout browser, form;
    private ViewGroup browserShell, discoveryShell;
    private LinearLayout discovery;
    private LanScanner scanner;
    private TextView status, path;
    private GridView list;
    private int storageTab;
    private Button[] browserTabs;
    private Button mediaPicker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable previewVisible = this::loadVisiblePreviews;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<Runnable>(2));
    private Future<?> pending;
    private Future<?> pickedFile;
    private final ArrayList<BrowserEntry> entries = new ArrayList<>();
    private final ArrayDeque<BrowserEntry> stack = new ArrayDeque<>();
    private FileThumbnails thumbnails;
    private BrowserEntry current;
    private SmbSession smb;
    private MediaProxy proxy;
    private VideoView video;
    private FileVideoTexture videoTexture;
    private MediaPlayer media;
    private VideoControlsOverlay controller;
    private View playbackOrigin;
    private ImageView picture;
    private TextView pictureTitle;
    private List<BrowserEntry> gallery = Collections.emptyList();
    private int pictureIndex, pictureRequest;
    private Future<?> pictureLoad;
    private BrowserEntry.Type playbackType;
    private boolean mediaReady,foreground=true;
    private String playbackTitle="视频";
    private int generation;
    private boolean disposed, resume;
    private interface Task { List<BrowserEntry> run() throws Exception; }

    public View create(Context context, ClassLoader resources, JSONObject config, Host host) {
        if (!(host instanceof DirectoryHost)) throw new IllegalArgumentException("请更新 nTv 宿主");
        this.context = context; this.host = (DirectoryHost)host;
        thumbnails = new FileThumbnails(context);
        root = new FileUi.Surface(context) {
            public boolean dispatchKeyEvent(KeyEvent event) {
                if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                    if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) return onBack();
                    return current != null || form != null || discovery != null || playback != null;
                }
                if (playback != null && playbackKey(event)) return true;
                if (form != null && event.getAction() == KeyEvent.ACTION_DOWN
                        && (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP || event.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN)
                        && moveFocus(event.getKeyCode())) return true;
                if (super.dispatchKeyEvent(event)) return true;
                return event.getAction() == KeyEvent.ACTION_DOWN && moveFocus(event.getKeyCode());
            }
        };
        browser = column();browser.setPadding(dp(12),0,0,0);
        browserShell = withSidebar(browser,0,true);root.addView(browserShell);
        LinearLayout heading = new LinearLayout(context); heading.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = column(); titles.addView(label("媒体库",25));
        heading.addView(titles,new LinearLayout.LayoutParams(dp(76),-2,1));
        LinearLayout actions = new LinearLayout(context);
        mediaPicker = button(actions, "打开文件", this::chooseMedia);
        if (Build.VERSION.SDK_INT >= 21) button(actions, "选择目录", () -> this.host.chooseDirectory(files -> {
            if (!disposed && files != null && files.length > 0) {
                stack.clear(); navigate(new BrowserEntry("授权目录", files[0].toString(), true, 1), null);
            } else if (!disposed) status.setText("未选择目录，或设备没有系统文件选择器；可使用本机 / USB 入口");
        }));
        button(actions, "上一级", () -> onBack());
        HorizontalScrollView actionScroll = new HorizontalScrollView(context); actionScroll.setHorizontalScrollBarEnabled(false); actionScroll.addView(actions);
        heading.addView(actionScroll,new LinearLayout.LayoutParams(-2,-2));browser.addView(heading);
        path = label("", 11);path.setSingleLine(true);path.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);browser.addView(path);
        list = grid();
        list.setOnKeyListener((view,key,event)->{
            if(key!=KeyEvent.KEYCODE_DPAD_UP||event.getAction()!=KeyEvent.ACTION_DOWN)return false;
            int position=list.getSelectedItemPosition();
            return position>=0&&position<list.getNumColumns()&&mediaPicker.requestFocus(View.FOCUS_UP);
        });
        mediaPicker.setOnKeyListener((view,key,event)->{
            if(key!=KeyEvent.KEYCODE_DPAD_DOWN||event.getAction()!=KeyEvent.ACTION_DOWN||list.getCount()==0)return false;
            int position=list.getSelectedItemPosition();
            if(!list.requestFocus(View.FOCUS_DOWN))return false;
            if(position>=0)list.setSelection(position);
            return true;
        });
        list.setAdapter(new ArrayAdapter<BrowserEntry>(context, android.R.layout.simple_list_item_1, entries) {
            public View getView(int position, View convert, ViewGroup parent) {
                BrowserEntry entry=getItem(position);FileUi.Card view=convert instanceof FileUi.Card?(FileUi.Card)convert:new FileUi.Card(context);
                int kind=entry.directory&&current==null&&(storageTab==1||"本机存储".equals(entry.name))?1:entry.type.icon;
                String detail=entry.directory&&current==null?"存储空间":entry.type.label;
                view.bind(entry,detail,kind);
                thumbnails.show(view,entry,smb,false);
                view.setLayoutParams(new AbsListView.LayoutParams(-1,-2));return view;
            }
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (disposed || !browserShell.isShown() || position < 0 || position >= entries.size()) return;
            BrowserEntry entry = entries.get(position);
            if (view instanceof FileUi.Card && !((FileUi.Card) view).isBoundTo(entry)) return;
            if (entry.directory) {
                if (current != null) stack.push(current);
                navigate(entry, null);
            }
            else openEntry(entry, browserShell.findFocus());
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView view,int state){queueVisiblePreviews();}
            public void onScroll(AbsListView view,int first,int visible,int total){queueVisiblePreviews();}
        });
        browser.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        status = label("", 11); browser.addView(status);
        home(null); return root;
    }
    private boolean moveFocus(int key) {
        int direction;
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT: direction = View.FOCUS_LEFT; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: direction = View.FOCUS_RIGHT; break;
            case KeyEvent.KEYCODE_DPAD_UP: direction = View.FOCUS_UP; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: direction = View.FOCUS_DOWN; break;
            default: return false;
        }
        // nTv dispatches straight to the plugin View, bypassing window focus search.
        ViewGroup scope = playback != null ? playback : form != null ? form : discoveryShell != null ? discoveryShell : browserShell;
        View focused = scope.findFocus();
        if (scope == browserShell) {
            Button tab = browserTabs[storageTab];
            if (direction == View.FOCUS_LEFT && focused == list) return tab.requestFocus();
            if (direction == View.FOCUS_RIGHT && focused != null && focused.getParent() == tab.getParent()
                    && list.getCount() > 0 && list.requestFocus()) return true;
        }
        View next = FocusFinder.getInstance().findNextFocus(scope, focused, direction);
        return next != null && next.requestFocus(direction);
    }
    private void focusLibrary() {
        if (form != null || discoveryShell != null || playback != null || disposed) return;
        if (list.getCount() == 0 || !list.requestFocus()) browserTabs[storageTab].requestFocus();
        queueVisiblePreviews();
    }
    private void queueVisiblePreviews(){
        main.removeCallbacks(previewVisible);
        if(foreground&&!disposed&&playback==null&&form==null&&discovery==null)main.postDelayed(previewVisible,65);
    }
    private void loadVisiblePreviews(){
        if(!foreground||disposed||playback!=null||form!=null||discovery!=null)return;
        int first=list.getFirstVisiblePosition(), count=list.getChildCount();
        int end=Math.min(first+count,entries.size());
        if(first<0||first>=end)return;
        thumbnails.retain(entries.subList(first,end));
        for(int i=first;i<end;i++){
            View child=list.getChildAt(i-first);
            if(child instanceof FileUi.Card)thumbnails.show((FileUi.Card)child,entries.get(i),smb,true);
        }
    }
    private void home(BrowserEntry selected) {
        stack.clear(); current = null; path.setText(storageTab==0?"资料库  /  本机存储":"设备  /  U 盘与移动硬盘");
        final int selectedTab=storageTab;
        load(() -> {
            LinkedHashSet<String> roots = new LinkedHashSet<>();
            File primary=Environment.getExternalStorageDirectory();
            if(selectedTab==0){
                List<BrowserEntry> local=new ArrayList<>();local.add(new BrowserEntry("本机存储",primary.getAbsolutePath(),true,0));
                for(String[] shortcut:new String[][]{{"Movies","影片"},{"Pictures","图片"},{"Music","音乐"},{"Download","下载"}}){
                    File dir=new File(primary,shortcut[0]);
                    if(dir.isDirectory())local.add(new BrowserEntry(shortcut[1],dir.getAbsolutePath(),true,0));
                }
                return local;
            }
            File[] external = Build.VERSION.SDK_INT >= 19 ? ModernStorage.externalDirs(context) : new File[]{context.getExternalFilesDir(null)};
            if (external != null) for (File file : external) if (file != null) {
                String value = file.getAbsolutePath(); int split = value.indexOf("/Android/");
                if (split > 0) roots.add(value.substring(0, split));
            }
            for (String parent : new String[]{"/storage", "/mnt", "/mnt/usb_storage", "/mnt/media_rw"}) {
                File[] mounts = new File(parent).listFiles();
                if (mounts != null) for (File mount : mounts) if (mount.isDirectory() && mount.canRead()
                        && !Arrays.asList("emulated","self","asec","obb","secure","shell","media_rw","runtime","user","mnt").contains(mount.getName())) roots.add(mount.getAbsolutePath());
            }
            List<BrowserEntry> result = new ArrayList<>();
            LinkedHashSet<String> seen=new LinkedHashSet<>();
            String primaryPath=primary.getCanonicalPath();
            boolean primaryEmulated=Environment.isExternalStorageEmulated();
            for (String value : roots) {
                File mount=new File(value);
                String canonical=mount.getCanonicalPath();
                if(canonical.equals(primaryPath)||!seen.add(canonical)||!mount.canRead())continue;
                // Some KitKat ROMs expose primary emulated storage at several paths.
                if(primaryEmulated&&(primaryAlias(value)||primaryAlias(canonical)))continue;
                File[] children=mount.listFiles();if(children==null||children.length==0)continue;
                result.add(new BrowserEntry("外接存储 · " + mount.getName(),value,true,0));
            }
            return result;
        }, selected);
    }
    private static boolean primaryAlias(String path){
        return path.equals("/sdcard")||path.equals("/mnt/sdcard")||path.equals("/storage/sdcard0")
                ||path.equals("/storage/self/primary")||path.startsWith("/storage/emulated/")
                ||path.startsWith("/mnt/shell/emulated/");
    }
    private void navigate(BrowserEntry folder, BrowserEntry selected) {
        current = folder; path.setText("资料库  /  "+folder.name+"  ·  "+folder.location);
        final SmbSession session = smb;
        load(() -> {
            if (folder.kind == 2) return session.list(folder.location);
            if (folder.kind == 1 && Build.VERSION.SDK_INT >= 21) return ModernStorage.documents(context, Uri.parse(folder.location));
            File[] files = new File(folder.location).listFiles();
            if (files == null) throw new IOException("目录不可读");
            List<BrowserEntry> result = new ArrayList<>();
            for (File file : files) if (file.isDirectory() || BrowserEntry.classify(file.getName(), null) != BrowserEntry.Type.UNKNOWN)
                result.add(new BrowserEntry(file.getName(), file.getAbsolutePath(), file.isDirectory(), 0));
            return result;
        }, selected);
    }
    private void load(Task task, BrowserEntry selected) {
        thumbnails.cancel();
        thumbnails.clear();
        int token = ++generation;final boolean preserveOrder=current==null&&storageTab==0; entries.clear(); changed(); status.setText("正在读取…");
        if (pickedFile != null) pickedFile.cancel(true);
        if (pending != null) pending.cancel(true); worker.purge();
        pending = worker.submit(() -> {
            try {
                List<BrowserEntry> result = task.run(); if(!preserveOrder)Collections.sort(result);
                main.post(() -> { if (!disposed && token == generation) {
                    entries.addAll(result); changed(); status.setText(result.isEmpty() ? (current==null&&storageTab==1?"尚未发现外接存储 · 插入设备后点击刷新":"此目录没有可打开的媒体或子文件夹") : result.size() + " 项 · 方向键选择，确定打开");
                    int position = 0;
                    if (selected != null) for (int i = 0; i < result.size(); i++) {
                        BrowserEntry entry = result.get(i);
                        if (entry.kind == selected.kind && entry.location.equals(selected.location)) {
                            position = i;
                            break;
                        }
                    }
                    list.setSelection(position); focusLibrary();
                }});
            } catch (Exception | LinkageError error) { main.post(() -> { if (!disposed && token == generation) {
                status.setText("读取失败：请检查设备连接、共享名、账号和访问权限；本机目录可用“选择目录”授权后重试");
                focusLibrary();
            }}); }
        });
    }
    private void changed() { ((ArrayAdapter<?>)list.getAdapter()).notifyDataSetChanged(); }
    private void discover() {
        thumbnails.cancel();
        closeDiscovery();
        discovery = column(); final LinearLayout page = discovery;
        page.setPadding(dp(12),0,0,0);page.addView(label("网络共享",25));
        TextView progress = label("正在扫描当前局域网…", 11);progress.setTag("scan-status"); page.addView(progress);
        LinearLayout actions = new LinearLayout(context);
        Button manual = button(actions, "手动连接", () -> { closeDiscovery(); connectForm(null, false); });
        button(actions, "重新扫描", () -> discover());
        button(actions, "返回", () -> closeDiscovery()); page.addView(actions);
        ArrayList<String> hosts = new ArrayList<>();
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(context, android.R.layout.simple_list_item_1, hosts) {
            public View getView(int position, View convert, ViewGroup parent) {
                FileUi.Card view=convert instanceof FileUi.Card?(FileUi.Card)convert:new FileUi.Card(context);
                view.bind(getItem(position),"SMB 共享 · 免密优先",2);view.setLayoutParams(new AbsListView.LayoutParams(-1,-2));return view;
            }
        };
        GridView devices = grid();devices.setTag("scan-devices"); devices.setAdapter(adapter);
        devices.setOnItemClickListener((parent, view, position, id) -> {
            String address = "smb://" + hosts.get(position) + "/";
            closeDiscovery(); connectForm(address, true);
        });
        page.addView(devices, new LinearLayout.LayoutParams(-1, 0, 1));
        page.addView(label("选择设备即可尝试免密访问  ·  也支持手动连接", 11));
        FileUi.Surface surface=new FileUi.Surface(context);discoveryShell=surface;surface.addView(withSidebar(page,2,false));
        browserShell.setVisibility(View.INVISIBLE);
        root.addView(surface,new FrameLayout.LayoutParams(-1,-1));manual.requestFocus();
        scanner = new LanScanner(Build.VERSION.SDK_INT<=15?8:16); scanner.start(new LanScanner.Listener() {
            public void found(String address) { main.post(() -> {
                if (disposed || discovery != page || hosts.contains(address)) return;
                hosts.add(address); Collections.sort(hosts); adapter.notifyDataSetChanged();
            }); }
            public void progress(int completed, int total) { if (completed % 12 == 0 || completed == total) main.post(() -> {
                if (!disposed && discovery == page) progress.setText("正在扫描 " + completed + "/" + total + " · 已发现 " + hosts.size() + " 台");
            }); }
            public void finished(boolean limited) { main.post(() -> {
                if (!disposed && discovery == page) progress.setText((hosts.isEmpty() ? "未发现设备，可重新扫描或手动连接" : "扫描完成 · 发现 " + hosts.size() + " 台")
                        + (limited ? "（较大网络仅扫描本机附近 254 个地址）" : ""));
            }); }
        });
    }
    private void closeDiscovery() {
        if (scanner != null) { scanner.close(); scanner = null; }
        if (discovery != null) {
            root.removeView(discoveryShell);discoveryShell=null; discovery = null;
            browserShell.setVisibility(View.VISIBLE);focusLibrary();
        }
    }
    private void connectForm(String initialAddress, boolean automatic) {
        if (form != null) return;
        form = column(); form.setPadding(dp(20), dp(16), dp(20), dp(16));form.setBackgroundDrawable(FileUi.plate(0xee35547b,0xee152944,dp(16),0x669dc8ef));
        form.addView(label("共享资料库",10));form.addView(label("连接服务器",24));
        SharedPreferences prefs = context.getSharedPreferences("file-browser", 0);
        EditText address = field("smb://192.168.1.10/视频/", initialAddress == null ? prefs.getString("address", "") : initialAddress, false);
        EditText user = field("用户名（免密共享可留空）", automatic ? "" : prefs.getString("user", ""), false);
        EditText password = field("密码（仅本次会话）", "", true);
        EditText domain = field("域（可留空）", automatic ? "" : prefs.getString("domain", ""), false);
        TextView connectionStatus = label(automatic ? "正在尝试免密访问…" : "免密共享只需填写地址，账号和密码留空", 11); form.addView(connectionStatus);
        button(form, "连接", () -> {
            final String url = address.getText().toString().trim(), username = user.getText().toString().trim(),
                    secret = password.getText().toString(), realm = domain.getText().toString().trim();
            // BaseContext can resolve local/NetBIOS addresses during initialization.
            final int token = ++generation;
            if (pending != null) pending.cancel(true); worker.purge();
            status.setText("正在连接 SMB…");
            connectionStatus.setText("正在连接 SMB…");
            pending = worker.submit(() -> {
                SmbSession candidate = null;
                try {
                    candidate = new SmbSession(url, realm, username, secret);
                    final SmbSession next = candidate;
                    final List<BrowserEntry> result = next.list(next.root); Collections.sort(result);
                    main.post(() -> {
                        if (disposed || token != generation || form == null) { cleanup(next); return; }
                        thumbnails.cancel();
                        SmbSession previous = smb; smb = next;
                        if (previous != null) cleanup(previous);
                        prefs.edit().putString("address", url).putString("user", username).putString("domain", realm).apply();
                        password.setText(""); closeForm(); stack.clear();
                        current = new BrowserEntry("SMB", next.root, true, 2); path.setText(next.root);
                        entries.clear(); entries.addAll(result); changed(); list.setSelection(0); focusLibrary();
                        status.setText(result.isEmpty() ? "此目录没有可打开的媒体或子文件夹" : result.size() + " 项 · 确定打开，返回上一级");
                    });
                } catch (Exception | LinkageError error) {
                    if (candidate != null) candidate.close();
                    main.post(() -> { if (!disposed && token == generation) {
                        status.setText("SMB 连接失败，请检查地址、账号和共享权限");
                        connectionStatus.setText("免密访问不可用或连接失败；请填写共享路径或账号密码后重试");
                        Toast.makeText(context, "SMB 连接失败，请检查地址、账号和共享权限", Toast.LENGTH_LONG).show();
                    }});
                }
            });
        });
        button(form, "取消", () -> closeForm());
        ScrollView scroll = new ScrollView(context);scroll.setFillViewport(false);scroll.setPadding(dp(28),dp(14),dp(28),dp(14));scroll.setBackgroundColor(0xcc0c1c34); scroll.setTag("connection"); scroll.addView(form);
        browserShell.setVisibility(View.INVISIBLE);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1)); address.requestFocus();
        if (automatic) { Button connect = null; for (int i = 0; i < form.getChildCount(); i++) {
            View child = form.getChildAt(i); if (child instanceof Button && "连接".contentEquals(((Button)child).getText())) connect = (Button)child;
        } if (connect != null) connect.performClick(); }
    }
    private EditText field(String hint, String value, boolean password) {
        EditText input = new EditText(context); input.setSingleLine(true); input.setTextColor(Color.WHITE);
        input.setTextColor(FileUi.INK);input.setTextSize(14);input.setHintTextColor(FileUi.MUTED); input.setHint(hint); input.setText(value);
        input.setBackgroundDrawable(FileUi.plate(0x9912223b,0x99415e7e,dp(8),0x777ba2ca));input.setPadding(dp(12),dp(9),dp(12),dp(9));
        input.setInputType(InputType.TYPE_CLASS_TEXT | (password ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,dp(40));params.bottomMargin=dp(9);form.addView(input,params); return input;
    }
    private void closeForm() {
        generation++;
        if (pending != null) pending.cancel(true);
        View modal = root.findViewWithTag("connection");
        if (modal != null) root.removeView(modal);
        form = null; browserShell.setVisibility(View.VISIBLE); focusLibrary();
    }
    private void chooseMedia() {
        host.chooseFiles(files -> {
            if (disposed) return;
            // Touch selection in the system picker can clear the remote's focused button.
            mediaPicker.requestFocusFromTouch();
            if (files != null && files.length > 0) openPicked(files[0]);
        }, "*/*", false);
    }

    private void openPicked(Uri uri) {
        if (uri == null) return;
        int token = generation;
        if (pickedFile != null) pickedFile.cancel(true);
        worker.purge();
        pickedFile = worker.submit(() -> {
            String name = uri.getLastPathSegment(), mime = null;
            if ("content".equals(uri.getScheme())) {
                try {
                    mime = context.getContentResolver().getType(uri);
                    Cursor cursor = context.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null);
                    try {
                        if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) name = cursor.getString(0);
                    } finally { if (cursor != null) cursor.close(); }
                } catch (RuntimeException unavailable) { /* The provider may expose only the URI. */ }
            }
            boolean file = "file".equals(uri.getScheme());
            BrowserEntry entry = new BrowserEntry(name == null ? "媒体文件" : name,
                    file ? uri.getPath() : uri.toString(), false, file ? 0 : 1, mime);
            if (!Thread.currentThread().isInterrupted())
                main.post(() -> { if (!disposed && token == generation) openEntry(entry, mediaPicker); });
        });
    }

    private void openEntry(BrowserEntry entry, View origin) {
        if (entry.type == BrowserEntry.Type.UNKNOWN) {
            status.setText("请选择图片、音乐或视频文件");
            return;
        }
        closePlayback();
        playbackTitle = entry.name;
        playbackType = entry.type;
        if (entry.type == BrowserEntry.Type.IMAGE) { openPicture(entry, origin); return; }
        try {
            Uri uri;
            if (entry.kind == 2) {
                proxy = new MediaProxy(smb.source(entry.location));
                uri = Uri.parse(proxy.url());
            } else {
                uri = entry.kind == 0 ? Uri.fromFile(new File(entry.location)) : Uri.parse(entry.location);
            }
            openPlayback(origin);
            if (entry.type == BrowserEntry.Type.MUSIC) startAudio(uri); else startVideo(uri);
        } catch (IOException | RuntimeException error) {
            playbackFailed(entry.type);
        }
    }

    private void openPlayback(View origin) {
        thumbnails.cancel();
        playbackOrigin = origin;
        browserShell.setVisibility(View.INVISIBLE);
        playback = new FrameLayout(context); playback.setBackgroundColor(Color.BLACK);
        root.addView(playback, new FrameLayout.LayoutParams(-1, -1));
        mediaReady = false;
    }

    private void openPicture(BrowserEntry entry, View origin) {
        ArrayList<BrowserEntry> photos = new ArrayList<>();
        for (BrowserEntry item : entries) if (item.type == BrowserEntry.Type.IMAGE) photos.add(item);
        int index = photos.indexOf(entry);
        gallery = index >= 0 ? photos : Collections.singletonList(entry);
        openPlayback(origin);
        picture = new ImageView(context);
        picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams imageLayout = new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER);
        imageLayout.topMargin = dp(48);
        playback.addView(picture,imageLayout);
        LinearLayout bar = new LinearLayout(context);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16),0,dp(8),0);
        bar.setBackgroundColor(0xd51b2a41);
        pictureTitle = label("",16);
        pictureTitle.setSingleLine(true);
        pictureTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(pictureTitle,new LinearLayout.LayoutParams(0,-2,1));
        if (gallery.size() > 1) {
            button(bar,"上一张",() -> showPicture(pictureIndex-1));
            button(bar,"下一张",() -> showPicture(pictureIndex+1));
        }
        Button back = button(bar,"关闭",this::closePlayback);
        playback.addView(bar,new FrameLayout.LayoutParams(-1,dp(48),Gravity.TOP));
        back.requestFocus();
        showPicture(Math.max(0,index));
    }

    private void showPicture(int index) {
        if (index < 0 || index >= gallery.size()) return;
        pictureIndex = index;
        int token = ++pictureRequest;
        if (pictureLoad != null) pictureLoad.cancel(true);
        worker.purge();
        BrowserEntry entry = gallery.get(index);
        SmbSession session = smb;
        String title = entry.name + "   " + (index + 1) + "/" + gallery.size();
        pictureTitle.setText(title);
        picture.setContentDescription(entry.name);
        picture.setImageBitmap(thumbnails.cached(entry));
        pictureLoad = worker.submit(() -> {
            Bitmap decoded;
            try { decoded = MediaPreview.picture(context,entry,session,1920); }
            catch (Exception | LinkageError | OutOfMemoryError unavailable) { decoded = null; }
            Bitmap result = decoded;
            main.post(() -> {
                if (disposed || token != pictureRequest || picture == null) return;
                if (result != null) picture.setImageBitmap(result);
                else pictureTitle.setText(title + " · 图片读取失败");
            });
        });
    }

    private void startVideo(Uri uri) throws IOException {
        if (FileVideoTexture.preferred(root)) {
            MediaPlayer opened = openNativePlayer(uri);
            FileVideoTexture texture = new FileVideoTexture(context, opened, () -> {
                if (media == opened) playbackFailed(BrowserEntry.Type.VIDEO);
            });
            videoTexture = texture;
            opened.setOnVideoSizeChangedListener((player, width, height) -> texture.setVideoSize(width, height));
            playback.addView(texture, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            addControls();
            showControlsOnTouch(texture);
            return;
        }
        video = new VideoView(context); FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
        playback.addView(video, params);
        addControls();
        VideoView opened = video;
        showControlsOnTouch(opened);
        opened.setOnPreparedListener(player -> { if (video == opened) prepared(); });
        opened.setOnErrorListener((player,what,extra) -> { if (video == opened) playbackFailed(BrowserEntry.Type.VIDEO); return true; });
        opened.setOnCompletionListener(player -> { if (video == opened) closePlayback(); });
        opened.setVideoURI(uri);
    }

    private void showControlsOnTouch(View view) {
        view.setFocusableInTouchMode(true);
        view.requestFocus();
        view.setOnTouchListener((content, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_UP && controller != null) controller.show();
            return true;
        });
    }

    private void startAudio(Uri uri) throws IOException {
        playback.setBackgroundDrawable(FileUi.plate(0xff26354f,0xff101a2b,0,0xff26354f));
        LinearLayout center = column();
        center.setGravity(Gravity.CENTER);
        ImageView art = new ImageView(context);
        art.setImageDrawable(FileIcons.icon(BrowserEntry.Type.MUSIC.icon));
        art.setScaleType(ImageView.ScaleType.FIT_CENTER);
        center.addView(art,new LinearLayout.LayoutParams(dp(160),dp(140)));
        TextView title = label(playbackTitle,22);
        title.setGravity(Gravity.CENTER);
        center.addView(title,new LinearLayout.LayoutParams(-1,-2));
        playback.addView(center,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        addControls();
        center.setOnClickListener(v -> { togglePlayback(); controller.show(); });
        center.setFocusable(true);
        center.requestFocus();
        openNativePlayer(uri).prepareAsync();
    }

    private MediaPlayer openNativePlayer(Uri uri) throws IOException {
        MediaPlayer opened = new MediaPlayer();
        media = opened;
        opened.setAudioStreamType(AudioManager.STREAM_MUSIC);
        opened.setOnPreparedListener(player -> { if (media == player) prepared(); });
        opened.setOnErrorListener((player,what,extra) -> { if (media == player) playbackFailed(playbackType); return true; });
        opened.setOnCompletionListener(player -> { if (media == player) closePlayback(); });
        opened.setDataSource(context,uri);
        return opened;
    }

    private void addControls() {
        controller=new VideoControlsOverlay((android.app.Activity)context,new VideoControlsOverlay.Playback(){
            public boolean playing(){return isPlaying();}
            public boolean completed(){return false;}
            public String status(){return mediaReady?"":"正在加载"+playbackType.label;}
            public boolean loading(){return !mediaReady;}
            public long duration(){return mediaReady?(video!=null?video.getDuration():media.getDuration()):0;}
            public long position(){return mediaReady?(video!=null?video.getCurrentPosition():media.getCurrentPosition()):0;}
            public void toggle(){togglePlayback();}
            public void seek(long position){
                if (!mediaReady) return;
                int at=(int)Math.max(0,Math.min(duration()-1,position));
                if(video!=null)video.seekTo(at);else media.seekTo(at);
            }
            public String title(){return playbackType==BrowserEntry.Type.MUSIC?"":playbackTitle;}
            public boolean speedSupported(){return false;}
            public float speed(){return 1f;}
            public void speed(float value){}
            public boolean catchup(){return false;}
            public void live(){}
        },context.getPackageManager().hasSystemFeature("android.hardware.type.television"));
        playback.addView(controller,new FrameLayout.LayoutParams(-1,-1));controller.show();
    }

    private boolean isPlaying() { return mediaReady && (video != null ? video.isPlaying() : media.isPlaying()); }
    private void startPrepared() { if (video != null) video.start(); else media.start(); }
    private void pausePrepared() { if (video != null) video.pause(); else media.pause(); }
    private void togglePlayback() {
        if (mediaReady) { if (isPlaying()) pausePrepared(); else startPrepared(); }
    }
    private void prepared() {
        mediaReady = true;
        if (foreground) { startPrepared(); controller.show(); }
        else { resume = true; controller.hide(); }
    }
    private void playbackFailed(BrowserEntry.Type type) {
        closePlayback();
        status.setText(type.label + "播放失败，请检查访问权限、连接和设备支持的格式");
    }
    private void closePlayback() {
        resume = false;mediaReady=false;
        if (picture != null) {
            pictureRequest++;
            if (pictureLoad != null) pictureLoad.cancel(true);
            pictureLoad = null;
            picture = null;pictureTitle = null;
            gallery = Collections.emptyList();
        }
        if (controller != null) { controller.hide(); controller = null; }
        if (video != null) { VideoView previous = video;video = null;previous.stopPlayback(); }
        if (media != null) { MediaPlayer previous = media;media = null;previous.release(); }
        if (videoTexture != null) { videoTexture.releaseOutput(); videoTexture = null; }
        if (playback != null) {
            root.removeView(playback); playback = null;
            browserShell.setVisibility(View.VISIBLE);
            if (!disposed && (playbackOrigin == null || !playbackOrigin.requestFocusFromTouch())) focusLibrary();
            else queueVisiblePreviews();
            playbackOrigin = null;
        }
        if (proxy != null) { proxy.close(); proxy = null; }
    }
    private boolean playbackKey(KeyEvent event) {
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (picture != null) {
            if (key != KeyEvent.KEYCODE_DPAD_LEFT && key != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (down) showPicture(pictureIndex+(key==KeyEvent.KEYCODE_DPAD_LEFT?-1:1));
            return true;
        }
        switch (key) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (down && event.getRepeatCount() == 0) {
                    togglePlayback();
                    controller.show();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) {
                    if (mediaReady) controller.step(key == KeyEvent.KEYCODE_DPAD_LEFT ? -10000 : 10000);
                    controller.show();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down && event.getRepeatCount() == 0) controller.show();
                return true;
            default: return false;
        }
    }
    public boolean onBack() {
        if (playback != null) { closePlayback(); return true; }
        if (discovery != null) { closeDiscovery(); return true; }
        if (form != null) { closeForm(); return true; }
        if (!stack.isEmpty()) { navigate(stack.pop(), current); return true; }
        if (current != null) { home(current); return true; }
        return false;
    }
    public void setActive(boolean active) {
        foreground=active;
        if (!active) thumbnails.cancel();
        else queueVisiblePreviews();
        if (controller != null) {
            if (!active) {
                if (mediaReady && isPlaying()) { resume = true; pausePrepared(); }
                controller.hide();
            } else if (mediaReady && resume) { startPrepared(); resume = false; }
        }
    }
    public void update(long positionMs, boolean playing) {}
    private void cleanup(SmbSession session) { new Thread(() -> session.close(), "files-smb-close").start(); }
    public void dispose() {
        disposed = true; generation++; closeDiscovery(); closePlayback(); thumbnails.close(); worker.shutdownNow(); main.removeCallbacksAndMessages(null);
        if (smb != null) { cleanup(smb); smb = null; }
    }
    private int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
    private LinearLayout column() { LinearLayout view = new LinearLayout(context); view.setOrientation(LinearLayout.VERTICAL); return view; }
    private TextView label(String text, int size) { TextView view = new TextView(context); view.setText(text); view.setTextSize(size);view.setTextColor(size<=11?FileUi.MUTED:FileUi.INK);view.setTypeface(android.graphics.Typeface.create("sans-serif",size>=22?android.graphics.Typeface.BOLD:android.graphics.Typeface.NORMAL)); view.setPadding(0, dp(3), 0, dp(3)); return view; }
    private Button button(LinearLayout parent, String title, Runnable action) { Button button = new Button(context); button.setText(title);FileUi.button(button,false); button.setOnClickListener(v -> action.run());LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(parent.getOrientation()==LinearLayout.VERTICAL?-1:-2,dp(32));params.rightMargin=dp(6);params.bottomMargin=dp(5);parent.addView(button,params); return button; }
    private GridView grid(){GridView grid=new GridView(context);grid.setNumColumns(GridView.AUTO_FIT);grid.setColumnWidth(dp(120));grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);grid.setHorizontalSpacing(dp(8));grid.setVerticalSpacing(dp(6));grid.setPadding(0,dp(2),0,dp(2));grid.setClipToPadding(false);grid.setCacheColorHint(Color.TRANSPARENT);grid.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        grid.setOnFocusChangeListener((v,focused)->{for(int i=0;i<grid.getChildCount();i++)grid.getChildAt(i).invalidate();});return grid;}
    private View tabs(int active,boolean remember){
        LinearLayout strip=column();strip.setPadding(dp(9),dp(12),dp(9),dp(10));strip.setBackgroundDrawable(FileUi.plate(0x885575a2,0x553f597e,dp(18),0x8891b8e8));
        TextView name=label("文件",17);
        name.setSingleLine(true);
        name.setGravity(Gravity.CENTER_VERTICAL|Gravity.LEFT);
        name.setPadding(dp(10),0,dp(6),0);
        sidebarIcon(name,FileIcons.brand());
        LinearLayout.LayoutParams header=new LinearLayout.LayoutParams(-1,dp(34));
        header.bottomMargin=dp(8);
        strip.addView(name,header);
        Button[] choices=new Button[3];String[] titles={"本机","外接存储","SMB"};
        for(int i=0;i<3;i++){
            final int target=i;
            Button tab=new Button(context);
            tab.setText(titles[i]);
            sidebarIcon(tab,FileIcons.icon(i==2?2:1));
            FileUi.button(tab,i==active);
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,dp(35));
            params.bottomMargin=dp(5);
            strip.addView(tab,params);
            choices[i]=tab;
            tab.setOnClickListener(v->{
                if(form!=null)closeForm();
                if(target==2){discover();return;}
                closeDiscovery();storageTab=target;
                for(int j=0;j<3;j++)FileUi.button(browserTabs[j],j==target);
                home(null);
            });
        }
        strip.addView(new View(context),new LinearLayout.LayoutParams(1,0,1));
        Button refresh=new Button(context);
        refresh.setText("刷新");
        sidebarIcon(refresh,FileIcons.refresh());
        FileUi.button(refresh,false);
        refresh.setOnClickListener(v->{
            if(discovery!=null){discover();return;}
            BrowserEntry selected=(BrowserEntry)list.getSelectedItem();
            if(current==null)home(selected);else navigate(current,selected);
        });
        strip.addView(refresh,new LinearLayout.LayoutParams(-1,dp(34)));
        if(remember)browserTabs=choices;
        return strip;
    }
    private void sidebarIcon(TextView view,android.graphics.drawable.Drawable icon){
        icon.setBounds(0,0,dp(21),dp(20));
        view.setCompoundDrawables(icon,null,null,null);
        view.setCompoundDrawablePadding(dp(6));
    }
    private ViewGroup withSidebar(LinearLayout content,int active,boolean remember){LinearLayout shell=new LinearLayout(context);shell.setPadding(dp(12),dp(12),dp(12),dp(10));int width=Math.min(dp(166),Math.max(dp(112),context.getResources().getDisplayMetrics().widthPixels/5));shell.addView(tabs(active,remember),new LinearLayout.LayoutParams(width,-1));shell.addView(content,new LinearLayout.LayoutParams(0,-1,1));return shell;}
}
