# 文件浏览频道插件

原生独立 JAR 插件，支持 Android 4.0 / API 14 及以上，适配目标包括 Android 4.0.4 / API 15。入口 `FileBrowserPlugin.create()` 返回单个 View，不注册 Activity、Service 或 WebView。

## 使用

- **本机 / 外接存储**：浏览本机存储及系统已挂载、应用可读的 U 盘和移动硬盘。插拔设备后点击“刷新”。目录排在前面，随后显示图片、音乐和视频。
- **打开文件**：调用系统文件选择器直接打开图片、音乐或视频。设备需要可用的系统文件选择器。
- **选择目录**：Android 5.0 以上显示，使用系统目录授权，可访问系统文档提供器支持的 USB 存储。Android 4.0.4 直接浏览挂载目录，不调用新系统接口。
- **SMB** 支持 SMB 2.0.2 至 3.1.1 和 SMB 3 AES-CMAC 签名。选择设备会直接打开免密共享或复用已保存的账号。连接失败只显示提示。选择“手动连接”可以指定路径和端口，例如 `smb://192.168.1.10:1445/共享名/`。不支持 SMB 1 或强制传输加密的共享。
- 遥控器方向键选择，确定打开，返回回到原位置。看图时左右键切换同目录图片。播放音乐或视频时，确定键暂停或继续，左右键跳转 10 秒，也可拖动进度条。

SMB 音乐和视频经仅监听 `127.0.0.1`、带随机令牌的 HTTP 代理边读边播。代理支持 HEAD 和单段 Range，每连接使用 64 KiB 缓冲，最多四条传输连接。返回或退出时关闭代理。切到后台会暂停播放，回来时恢复。

播放器复用“网页电视”的原生 `VideoControlsOverlay` 控制层，支持进度拖动、亮度/音量手势与遥控器。底层解码使用 API 14 已有的系统 `VideoView` / `MediaPlayer`，视频容器和编码支持取决于设备系统解码器；插件不会把扩展名识别当作解码能力保证。Android 4.x 的 USB 文件系统支持及挂载权限取决于电视/盒子 ROM；应用不能访问系统未挂载或未授权的设备。新系统可改用“选择目录”授权。

“手动连接”默认只显示地址。需要账号时主动展开“账号设置”，勾选“记住密码”并成功连接后才保存。密码按主机和端口分别加密保存在应用私有数据中。Android 4.3 及以上使用系统密钥库保护密钥，旧系统使用应用私有存储。取消勾选可清除已保存的账号。

网络共享优先显示最近成功访问的 8 个服务器和端口。仅在当前网络为 Wi-Fi 时自动扫描。先检测最近连接，再检查最近发现过的服务（上限 32 个，未连接也会记住），最后扫描其余地址。仅发现过的服务需再次探测成功才显示。页面停留期间每轮完成 15 秒后只复查最近连接。离线记录保留，可直接重试。长按最近连接并确认，可移除该条记录及对应的已保存账号。跨网段地址和域名由用户点按检查。在线只表示端口可达，实际权限以读取目录为准。

自动发现只检查当前 Wi-Fi IPv4 子网的 TCP 445 和 1445，较大网段限制在本机所在的 /24。切到移动网络、有线网络或断网时停止扫描，仍可手动输入地址。用户选择未指定端口的私网 IP 时，如果 445 无法提供免密共享，会再尝试 1445。指定端口或使用账号时只连接指定服务。

## 玻璃界面与旧系统性能

深蓝渐变背景和通透侧栏，左上角使用独立的文件夹标识。卡片统一使用 16:9 预览框，类型图标在框内等比居中。预览、标题和说明共用左边线。

- 256×144 静态背景只生成一次并作为不透明纹理复用，不做实时模糊或背景采样。
- 文件夹、存储设备、SMB、图片、音乐和视频使用原生矢量图标。卡片支持带圆角的实拍缩略图，高度随预览和文字调整。
- 卡片复用视图，文本裁切与图标布局在绑定/尺寸变化时计算；不在 `onDraw` 中新建材质、文字或位图。
- 仅为当前可见的图片和视频在后台生成最多 320 像素的缩略图，缩略图缓存上限 5 MiB。
- Android 6.0 以上可随机读取 SMB 视频索引以抽帧。更旧系统只为 3 MiB 以内的 SMB 视频暂存文件以抽帧，完成后删除临时文件。无法抽帧时保留视频图标，仍可打开播放。
- 控制层隐藏或后台时停止刷新；4.0.4 加载转圈按约 32ms 间隔，仅在加载界面可见时运行。
- 原生控制层来源与原文件 SHA-256 在 `shared-controls.json` 中记录；独立插件携带同源代码，不要求更新宿主 APK。

## 构建与导入

```powershell
python plugins/file-browser/build.py --sdk D:/android/sdk --java-home C:/path/to/jdk8
```

需要 Python 3.9+、JDK 8+ 和 Android SDK android-30 / build-tools 30.0.3。自动下载并校验 Android API 14 平台及固定 SHA-256 的依赖。基础入口另外使用 API 14 存根编译，现代存储方法保留在受版本判断保护的单独类中，R8 `--min-api 14` 生成 DEX。

`backport.py` 在构建时将 jcifs-ng 中旧系统缺少的 `Objects`、`StandardCharsets` 改为插件内兼容实现，将 `AutoCloseable` 接口改为旧系统已有的 `Closeable`。这些修改及第三方许可见 NOTICE。下载的原始依赖保留不变。另将旧系统不提供的 Cp850 默认 OEM 探测替换为 US-ASCII；SMB1 禁用，SMB2 路径继续使用 Unicode。

输出：`dist/file-browser.jar`、`dist/file-browser.sha256`、`dist/example.m3u`。将 JAR 上传至自己的 HTTPS 地址，用该实际地址替换 example.m3u 的 `https://example.com/file-browser.jar`，保留构建生成的 SHA-256，再在 nTv 导入该 M3U。示例域名是部署占位符，目前没有发布在线订阅。

## 验证

```powershell
python plugins/file-browser/tests/run.py
# 额外的真实 SMB2 回环服务器验收，在隔离 Python 环境中安装：
pip install -r plugins/file-browser/tests/requirements.txt
python plugins/file-browser/tests/run.py --smb
# 免密码共享：
python plugins/file-browser/tests/run.py --smb --guest
python plugins/file-browser/tests/verify_artifact.py
```

测试实际 HTTP 套接字、Range/HEAD、非法范围、令牌、请求方法、只读取请求字节及关闭端口和文件句柄；SMB 测试使用账号认证，读取含中文和空格的文件名，核对远端随机读取的字节。固定 Impacket 0.12.0；较新版本的回环服务在本测试中出现会话签名互通失败，生产插件保留签名校验。

v1 已在三星 SM-G3608（Android 4.4.4 / API 19）使用独立测试 APK 加载当时的 JAR，验证本机目录/过滤、640×360 H.264/AAC 实际解码、时钟推进、遥控器暂停继续/跳转、前后台恢复，以及经局域网 SMB2 账号认证后读取中文文件名、实际播放和关闭端口。限速 SMB 服务在出现播放画面时仅传输约 1.90 MB，文件总大小约 11.80 MB，确认无需完整下载才开始播放。详见 [真机验证记录](VALIDATION.md)。

真机测试后将 SMB 初始化移入后台，修复 Dalvik EnumSet 依赖的枚举反射方法被裁剪，以及 Android 系统 BC 包同名且缺少 MD4 的问题。加密依赖迁入插件私有包，以私有 Provider 提供 NTLM MD4，不修改系统的加密 Provider。

测试入口（先使用 FFmpeg 生成 `.codex-tmp/file-browser/fixture/sample.mp4`，至少 40 秒 H.264 Baseline/AAC）：

```powershell
python plugins/file-browser/tests/build_device_probe.py
adb -s 设备序列号 install -r .codex-tmp/file-browser/device/probe.apk
python plugins/file-browser/tests/run_device.py --serial 设备序列号 --host 电脑局域网IP
# 使用免密测试共享：追加 --guest
# 4.0.4 的 600 项目录与绘制/主线程响应观测：追加 --perf
```

设备需能访问电脑 TCP 39628，且电脑 TCP 445 服务可用于扫描验证；测试输出在 `output/file-browser/`，包含结果、画面和实际 SMB 读取字节统计。探针测试本机选择时提供固定测试文件，不将其算作系统文件选择器验收。

尚未完成实体 USB 插拔、Windows/NAS SMB3 服务器、系统文件选择器及 nTv 完整宿主集成验收；独立插件测试不代替这些项目。

Android 4.0.4（GT-N7005 / API 15）已完成本机、免密 SMB2 实际播放与性能观测，详见 [验证记录](VALIDATION.md)。软件绘制耗时及主线程排队间隔是测试观测，不是显示帧率或无卡顿承诺。
