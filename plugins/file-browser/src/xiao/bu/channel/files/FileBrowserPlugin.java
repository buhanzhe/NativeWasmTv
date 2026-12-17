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
import android.text.TextWatcher;
import android.text.Editable;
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
    private Runnable refreshRecent;
    private BroadcastReceiver wifiChanges;
    private void pauseDiscovery() {
        if (wifiChanges != null) {
            context.unregisterReceiver(wifiChanges);
            wifiChanges = null;
        }
        if (scanner != null) { scanner.close(); scanner = null; }
        if (refreshRecent != null) main.removeCallbacks(refreshRecent);
    }

    private void discover() {
        thumbnails.cancel();
        closeDiscovery();
        SharedPreferences prefs = context.getSharedPreferences("file-browser", 0);
        SmbLogins logins = new SmbLogins(context, prefs);
        List<String> recent = logins.recent();
        ArrayList<String> addresses = new ArrayList<>(recent);
        Set<String> remembered = new HashSet<>();
        for (String saved : recent) remembered.add(SmbHistory.endpoint(saved));
        Set<String> online = new HashSet<>();
        Set<String> offline = new HashSet<>();
        Set<String> manualOnly = new HashSet<>();
        discovery = column(); final LinearLayout page = discovery;
        // Match the card's 8 dp content inset, leaving room for its focus outline.
        page.setPadding(dp(8), 0, 0, 0);
        TextView title = label("网络共享", 25);
        title.setPadding(dp(8), dp(3), 0, 0);
        page.addView(title);
        TextView progress = label("正在检查 Wi-Fi 连接…", 11);
        progress.setTag("scan-status");
        progress.setPadding(dp(8), dp(2), 0, dp(7));
        page.addView(progress);
        LinearLayout actions = new LinearLayout(context);
        actions.setPadding(dp(8), 0, 0, 0);
        Button manual = button(actions, "手动连接", () -> { closeDiscovery(); connectForm(); });
        button(actions, "重新扫描", this::discover);
        button(actions, "返回", this::closeDiscovery); page.addView(actions);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(context, android.R.layout.simple_list_item_1, addresses) {
            public View getView(int position, View convert, ViewGroup parent) {
                FileUi.Card view=convert instanceof FileUi.Card?(FileUi.Card)convert:new FileUi.Card(context);
                String endpoint = SmbHistory.endpoint(getItem(position));
                String detail = offline.contains(endpoint) ? "离线 · 点按重试" :
                        position >= recent.size() ? "SMB 共享" :
                        online.contains(endpoint) ? "最近连接 · 在线" :
                        manualOnly.contains(endpoint) ? "最近连接 · 点按检查" : "最近连接 · 检测中";
                view.bind(endpoint, detail, 2);
                view.setLayoutParams(new AbsListView.LayoutParams(-1,-2));
                return view;
            }
        };
        GridView devices = grid();
        boolean compact = context.getResources().getDisplayMetrics().heightPixels < dp(345);
        devices.setColumnWidth(dp(compact ? 128 : 160));
        devices.setStretchMode(GridView.NO_STRETCH);
        devices.setHorizontalSpacing(0);
        devices.setVerticalSpacing(dp(2));
        devices.setTag("scan-devices");
        devices.setAdapter(adapter);
        devices.setOnItemClickListener((parent, view, position, id) -> {
            pauseDiscovery();
            String address = addresses.get(position);
            String endpoint = SmbHistory.endpoint(address);
            connectSmb(address, "", "", "", true, false, page, progress, failure -> {
                if (SmbConnection.offline(failure)) {
                    online.remove(endpoint); offline.add(endpoint);
                    adapter.notifyDataSetChanged();
                }
                if (refreshRecent != null && !recent.isEmpty() && foreground) main.postDelayed(refreshRecent, 15000);
            });
        });
        final GridView cards = devices;
        TextView tip = label(recent.isEmpty() ? "选择设备直接连接  ·  手动连接可指定路径或账号" :
                "选择设备直接连接  ·  长按可移除最近连接", 11);
        tip.setPadding(dp(8), dp(3), 0, dp(3));
        devices.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position >= recent.size()) return false;
            pauseDiscovery();
            generation++;
            if (pending != null) pending.cancel(true);
            String address = recent.get(position);
            progress.setText("移除 " + SmbHistory.endpoint(address) + " 的最近连接和已保存账号？");
            LinearLayout confirm = new LinearLayout(context);
            confirm.setPadding(dp(8), 0, 0, 0);
            Button cancel = button(confirm, "取消", this::discover);
            button(confirm, "移除记录", () -> {
                logins.forgetLocation(address);
                discover();
            });
            actions.setVisibility(View.GONE);
            cards.setVisibility(View.GONE);
            tip.setVisibility(View.GONE);
            page.addView(confirm);
            cancel.requestFocus();
            return true;
        });
        page.addView(devices, new LinearLayout.LayoutParams(-1, 0, 1));
        page.addView(tip);
        FileUi.Surface surface=new FileUi.Surface(context);discoveryShell=surface;surface.addView(withSidebar(page,2,false));
        browserShell.setVisibility(View.GONE);root.addView(surface,new FrameLayout.LayoutParams(-1,-1));
        if (recent.isEmpty()) manual.requestFocus();
        else { devices.requestFocus(); devices.setSelection(0); }
        refreshRecent = new Runnable() {
            boolean fullScanComplete;
            WifiLan wifi;

            public void run() {
                if (disposed || discovery != page || !foreground || cards.getVisibility() != View.VISIBLE) return;
                if (wifiChanges == null) {
                    Runnable refresh = this;
                    wifiChanges = new BroadcastReceiver() {
                        @Override public void onReceive(Context owner, Intent intent) {
                            if (wifiChanges != this || refreshRecent != refresh) return;
                            WifiLan current = WifiLan.active(context);
                            if (wifi == null ? current != null : !wifi.sameRoute(current)) refresh.run();
                        }
                    };
                    context.registerReceiver(wifiChanges, new IntentFilter(android.net.ConnectivityManager.CONNECTIVITY_ACTION));
                }
                main.removeCallbacks(this);
                if (scanner != null) { scanner.close(); scanner = null; }
                WifiLan current = WifiLan.active(context);
                if (wifi == null || !wifi.sameRoute(current)) {
                    fullScanComplete = false;
                    online.clear();
                    offline.clear();
                    manualOnly.clear();
                    if (current == null) manualOnly.addAll(remembered);
                    addresses.subList(recent.size(), addresses.size()).clear();
                    adapter.notifyDataSetChanged();
                }
                wifi = current;
                if (wifi == null) {
                    progress.setText("连接 Wi-Fi 后自动扫描，也可手动连接");
                    return;
                }
                final boolean recentOnly = fullScanComplete;
                if (!recentOnly) progress.setText("正在扫描当前 Wi-Fi…");
                if (recentOnly && recent.isEmpty()) return;
                final LanScanner scan = new LanScanner(recentOnly ? 3 : Build.VERSION.SDK_INT<=15 ? 8 : 16);
                scanner = scan;
                Runnable schedule = this;
                scan.start(wifi, recent, prefs.getString(SmbHistory.DISCOVERED, ""), recentOnly, new LanScanner.Listener() {
                    private boolean active() { return !disposed && discovery == page && scanner == scan; }
                    public void networkChanged() { main.post(() -> {
                        if (active()) schedule.run();
                    }); }
                    public void found(String endpoint) { main.post(() -> {
                        if (!active()) return;
                        if (!recentOnly) {
                            String before = prefs.getString(SmbHistory.DISCOVERED, "");
                            String after = SmbHistory.discovered(endpoint, before);
                            if (!after.equals(before)) prefs.edit().putString(SmbHistory.DISCOVERED, after).apply();
                        }
                        offline.remove(endpoint);
                        if (!online.add(endpoint)) return;
                        // Never move cards while the remote is focused on the grid.
                        String address = "smb://" + endpoint + "/";
                        if (!remembered.contains(endpoint) && !addresses.contains(address)) addresses.add(address);
                        adapter.notifyDataSetChanged();
                    }); }
                    public void skipped(String endpoint) { main.post(() -> {
                        if (!active()) return;
                        online.remove(endpoint);
                        offline.remove(endpoint);
                        manualOnly.add(endpoint);
                        adapter.notifyDataSetChanged();
                    }); }
                    public void unavailable(String endpoint) {
                        // Avoid posting hundreds of negative discovery results to the UI thread.
                        if (remembered.contains(endpoint)) {
                            main.post(() -> {
                                if (!active()) return;
                                online.remove(endpoint);
                                if (offline.add(endpoint)) adapter.notifyDataSetChanged();
                            });
                        }
                    }
                    public void progress(int completed, int total) {
                        if (!recentOnly && (completed % 12 == 0 || completed == total)) main.post(() -> {
                            if (active()) progress.setText("正在扫描 " + completed + "/" + total + " · 已发现 " + online.size() + " 个服务");
                        });
                    }
                    public void finished(boolean limited) { main.post(() -> {
                        if (!active()) return;
                        fullScanComplete = true;
                        progress.setText((addresses.isEmpty() ? "未发现设备，可重新扫描或手动连接" : "扫描完成 · 发现 " + online.size() + " 个服务")
                                + (limited ? "（仅扫描本机附近地址）" : ""));
                        if (!recent.isEmpty()) main.postDelayed(schedule, 15000);
                    }); }
                });
            }
        };
        refreshRecent.run();
    }

    private void closeDiscovery() {
        pauseDiscovery(); refreshRecent = null;
        if (discovery != null) {
            generation++;
            if (pending != null) pending.cancel(true);
            root.removeView(discoveryShell); discoveryShell=null; discovery=null;
            browserShell.setVisibility(View.VISIBLE); focusLibrary();
        }
    }

    // Only "手动连接" opens this editor. A server tap never creates a password field.
    private void connectForm() {
        thumbnails.cancel();
        if (form != null) return;
        // Measure against the available window (including split-screen and IME resize).
        form = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
                int width = Math.min(w * 9 / 10, Math.min(dp(520), Math.max(dp(360), w * 3 / 5)));
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h * 84 / 100, MeasureSpec.AT_MOST));
            }
        };
        final boolean compact = root.getHeight() > 0 && root.getHeight() < dp(350);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16),dp(compact ? 7 : 10),dp(16),dp(compact ? 8 : 12));
        form.setBackgroundDrawable(FileUi.plate(0xff2c496c,0xff192e4b,dp(16),0x779dc8ef));
        final LinearLayout page = form;
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(label("连接服务器",18),new LinearLayout.LayoutParams(0,-2,1));
        form.addView(header);
        ScrollView scroll = new ScrollView(context);
        LinearLayout fields = column();
        scroll.addView(fields);
        form.addView(scroll, new LinearLayout.LayoutParams(-1,-2,1));
        SharedPreferences prefs = context.getSharedPreferences("file-browser", Context.MODE_PRIVATE);
        SmbLogins logins = new SmbLogins(context, prefs);
        EditText address = field(fields, "smb://192.168.1.10/视频/", prefs.getString("address", ""), false);
        address.setTag("smb-address");
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        address.setSelectAllOnFocus(true);
        LinearLayout account = column();
        account.setVisibility(View.GONE);
        EditText user = field(account, "用户名", "", false);
        user.setTag("smb-user");
        EditText password = field(account, "密码", "", true);
        password.setTag("smb-password");
        password.setSaveEnabled(false);
        LinearLayout options = new LinearLayout(context);
        EditText domain = field(options, "域（可留空）", "", false);
        domain.setTag("smb-domain");
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0,dp(compact ? 34 : 38),1);
        left.rightMargin=dp(8);
        domain.setLayoutParams(left);
        CheckBox remember = new CheckBox(context);
        remember.setText("记住密码"); remember.setFocusable(true);
        FileUi.button(remember, false); remember.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        // Before API 17 CheckBox does not include the indicator in compound padding.
        if (Build.VERSION.SDK_INT < 17) remember.setPadding(dp(32),0,dp(10),0);
        options.addView(remember,new LinearLayout.LayoutParams(-2,dp(compact ? 34 : 38)));
        account.addView(options);
        String hint = "支持 IP、端口和共享路径";
        TextView progress = label(hint, 11);
        progress.setMaxLines(2);
        progress.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Runnable fillAccount = () -> {
            SmbLogins.Login login = logins.find(smbUrl(address));
            password.setText("");
            user.setText(login == null ? "" : login.user);
            domain.setText(login == null ? "" : login.domain);
            remember.setChecked(login != null);
            password.setHint(login == null ? "密码" : "已保存密码，留空即可使用");
        };
        Button toggle = new Button(context);
        FileUi.button(toggle, false);
        toggle.setText("账号设置");
        LinearLayout.LayoutParams toggleSize = new LinearLayout.LayoutParams(-2,dp(32));
        toggleSize.bottomMargin = dp(compact ? 4 : 6);
        header.addView(toggle, toggleSize);
        toggle.setOnClickListener(v -> {
            boolean expand = account.getVisibility() != View.VISIBLE;
            if (expand) fillAccount.run();
            else password.setText("");
            account.setVisibility(expand ? View.VISIBLE : View.GONE);
            toggle.setText(expand ? "收起账号" : "账号设置");
            (expand ? user : address).requestFocus();
        });
        fields.addView(account);
        TextWatcher accountChanged = new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                SmbLogins.Login saved = logins.find(smbUrl(address));
                boolean match = saved != null && saved.matches(user.getText().toString().trim(), domain.getText().toString().trim());
                if (saved != null) remember.setChecked(match);
                password.setHint(match ? "已保存密码，留空即可使用" : "密码");
            }
            public void afterTextChanged(Editable s) {}
        };
        user.addTextChangedListener(accountChanged);
        domain.addTextChangedListener(accountChanged);
        address.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (account.getVisibility() == View.VISIBLE) fillAccount.run();
            }
            public void afterTextChanged(Editable s) {}
        });
        remember.setOnClickListener(view -> {
            generation++;
            SmbLogins.Login login = logins.find(smbUrl(address));
            if (!remember.isChecked() && login != null && login.matches(user.getText().toString().trim(), domain.getText().toString().trim())) {
                logins.forget(login); password.setHint("密码");
            }
        });
        TextWatcher invalidateAttempt = new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                generation++;
                if (pending != null) pending.cancel(true);
                progress.setText(hint);
            }
            public void afterTextChanged(Editable s) {}
        };
        for (EditText input : new EditText[]{address,user,password,domain}) input.addTextChangedListener(invalidateAttempt);
        progress.setPadding(0,dp(2),0,dp(4));
        form.addView(progress);
        LinearLayout actions = new LinearLayout(context);
        Button cancel = button(actions, "取消", this::closeForm);
        Button connect = button(actions, "连接", () -> {
            boolean explicit = account.getVisibility() == View.VISIBLE;
            String secret = explicit ? password.getText().toString() : "";
            String username = explicit ? user.getText().toString().trim() : "";
            String realm = explicit ? domain.getText().toString().trim() : "";
            if (username.isEmpty() && !secret.isEmpty()) { progress.setText("请填写用户名"); return; }
            connectSmb(smbUrl(address), username, realm, secret, !explicit,
                    explicit && remember.isChecked(), page, progress, null);
        });
        LinearLayout.LayoutParams cancelSize = new LinearLayout.LayoutParams(0,dp(36),1);
        cancelSize.rightMargin = dp(8);
        cancel.setLayoutParams(cancelSize);
        connect.setLayoutParams(new LinearLayout.LayoutParams(0,dp(36),1));
        FileUi.button(connect, true);
        form.addView(actions);
        FrameLayout overlay = new FrameLayout(context);
        overlay.setTag("connection");
        overlay.setClickable(true);
        overlay.setBackgroundColor(0x88051428);
        overlay.addView(form, new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        browserShell.setVisibility(View.GONE);
        root.addView(overlay, new FrameLayout.LayoutParams(-1,-1));
        address.requestFocus();
    }

    private static String smbUrl(EditText field) {
        String value = field.getText().toString().trim();
        return value.isEmpty() || value.contains("://") ? value : "smb://" + value;
    }

    private interface ConnectionFailure { void handle(Throwable failure); }
    private void connectSmb(String url, String user, String domain, String secret, boolean automatic,
            boolean remember, LinearLayout page, TextView progress, ConnectionFailure onFailure) {
        if (disposed || (page != form && page != discovery)) return;
        SharedPreferences prefs = context.getSharedPreferences("file-browser", Context.MODE_PRIVATE);
        SmbLogins logins = new SmbLogins(context, prefs);
        SmbLogins.Login login = logins.find(url);
        boolean reuse = login != null && (automatic || remember && secret.isEmpty() && login.matches(user, domain));
        String username = reuse ? login.user : user;
        String realm = reuse ? login.domain : domain;
        int token = ++generation;
        if (pending != null) pending.cancel(true);
        worker.purge();
        progress.setText("正在连接 " + SmbHistory.endpoint(url) + "…");
        pending = worker.submit(() -> {
            try {
                String password = reuse ? logins.password(login) : secret;
                SmbConnection next = SmbConnection.open(url, realm, username, password);
                SmbLogins.Login prepared = remember && !secret.isEmpty()
                        ? prepareSmbLogin(logins, url, username, realm, secret) : null;
                main.post(() -> {
                    if (disposed || token != generation || (page != form && page != discovery)) {
                        cleanup(next.session); return;
                    }
                    SmbSession previous = smb;
                    smb = next.session;
                    thumbnails.cancel();
                    thumbnails.clear();
                    if (previous != null) cleanup(previous);
                    SharedPreferences.Editor edit = prefs.edit();
                    logins.rememberLocation(edit, next.address);
                    if (prepared != null) logins.save(edit, prepared);
                    else if (remember && !secret.isEmpty()) Toast.makeText(context, "已连接，无法保存密码", Toast.LENGTH_LONG).show();
                    edit.apply();
                    if (page == discovery) closeDiscovery(); else closeForm();
                    stack.clear();
                    current = new BrowserEntry("SMB", smb.root, true, 2);
                    path.setText(smb.root);
                    entries.clear(); entries.addAll(next.entries); changed(); list.setSelection(0); focusLibrary();
                    status.setText(next.entries.isEmpty() ? "此目录没有媒体或子文件夹" : next.entries.size() + " 项 · 确定打开，返回上一级");
                });
            } catch (Exception | LinkageError error) {
                String message = SmbConnection.offline(error) ? "设备离线或端口无法访问，点按可重试" : SmbConnection.authDenied(error)
                        ? (reuse ? "已保存的账号无法访问，请在手动连接中更新账号" : "共享需要授权，请在手动连接中设置账号")
                        : (error instanceof IllegalArgumentException || error instanceof java.net.URISyntaxException
                            ? "请输入有效的 SMB 地址" : "无法连接，请检查地址、端口和共享权限");
                main.post(() -> {
                    if (!disposed && token == generation && (page == form || page == discovery)) {
                        progress.setText(message); status.setText("SMB 连接失败 · " + message);
                        if (onFailure != null) onFailure.handle(error);
                    }
                });
            }
        });
    }

    private SmbLogins.Login prepareSmbLogin(SmbLogins logins, String url, String user, String domain, String password) {
        try { return logins.prepare(url, user, domain, password); }
        catch (Exception | LinkageError unavailable) { return null; }
    }
    private EditText field(LinearLayout parent, String hint, String value, boolean password) {
        EditText input = new EditText(context); input.setSingleLine(true); input.setTextColor(Color.WHITE);
        input.setTextColor(FileUi.INK);input.setTextSize(14);input.setHintTextColor(FileUi.MUTED); input.setHint(hint); input.setText(value);
        input.setBackgroundDrawable(FileUi.plate(0x9912223b,0x99415e7e,dp(8),0x777ba2ca));input.setPadding(dp(12),0,dp(12),0); input.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        input.setInputType(InputType.TYPE_CLASS_TEXT | (password ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        boolean compact = root.getHeight() > 0 && root.getHeight() < dp(350);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,dp(compact ? 34 : 38));
        params.bottomMargin=dp(compact ? 4 : 6);
        parent.addView(input,params);
        return input;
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
        boolean resumeDiscovery = active && !foreground && refreshRecent != null;
        foreground=active;
        if (!active) pauseDiscovery();
        else if (resumeDiscovery) refreshRecent.run();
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
