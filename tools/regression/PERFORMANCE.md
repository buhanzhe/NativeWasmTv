# nTv 播放性能对照

`performance_ab.py` 用同一套探针比较 `v1.8.2` 和当前工作区。默认用
[标准真机清单](standard_devices.json) 的三台 ARM 设备并行跑，逐台交替先跑基线和先跑候选。
每轮轮换来源顺序，两个版本用相同顺序、视频和音频。每版 10 轮，每次首帧出现后观察
10 秒。默认 3 台 × 7 个来源 × 2 版 × 10 轮，共 420 次播放，不含预热和对照视频。

## 准备

在仓库根目录使用 Python 3.11+、Pillow、Git、JDK 17、Android SDK/NDK、ADB 和带
libx264/AAC 的 FFmpeg。准备干净的基线工作树，已有则复用：

```powershell
git worktree add --detach .codex-tmp/perf-182 v1.8.2
```

基线必须是 `955fb9fc90c1d6e19c2d46b681c5b6e1e5c28465`，脚本会校验提交、工作树和 APK
版本。旧版 settings.gradle 要求它的 `browser-core/` 下已有可构建的 litecore 和 litebrowser，
需按该版本的构建说明配好；两个工作树都要能找到 SDK。候选版直接编译当前目录，包括未提交源码。
本机如已有之前使用的 `.codex-tmp/playback-ab-20261207/v182`，可将下文的路径换成它。

## 运行

电脑和真机连接同一局域网，填入设备可以访问的**电脑 IPv4**，默认使用 TCP 18766。
确认设备序列号和 SDK 与清单相符，保持解锁并允许安装测试 APK。
`run` 会构建并安装两个独立应用 `xiao.bu.tv.perf182`、`xiao.bu.tv.perfcurrent` 及各自的
`.test`，只启动、配置、停止这些测试包，不清除正式版数据。测试包和缓存会保留，
下次运行会比对已安装 APK 的 SHA-256，完全相同时直接复用，否则覆盖安装。运行期间不要操作设备。与标准回归共用设备锁，不能同时操作同一台设备。

```powershell
# 一键构建、生成媒体和脚本站、安装、交替测速、输出报告
python tools/regression/performance_ab.py run --baseline-tree .codex-tmp/perf-182 --fixture-host 192.0.2.10 --clang D:/android/sdk/ndk/27.2.12479018/toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe

# 单台诊断，指定来源后替换默认清单；未选 CJS 时不需要 clang
python tools/regression/performance_ab.py run --baseline-tree .codex-tmp/perf-182 --fixture-host 192.0.2.10 --device android-4.4 --case dash --case web-hls --rounds 2

# 真机没有 Wi-Fi 时，两版都通过 USB 使用电脑上的同一份样本
python tools/regression/performance_ab.py run --baseline-tree .codex-tmp/perf-182 --usb --device android-4.4 --case http-mp4 --case ku9-hls --rounds 1

# 仅编译、打包和记录 SHA-256，不调用 ADB
python tools/regression/performance_ab.py build --baseline-tree .codex-tmp/perf-182
```

`--usb` 和 `--fixture-host` 二选一。USB 模式仅监听电脑回环地址，借助测试包内的
`UsbLoopbackBridge` 和临时 ADB 转发，兼容没有 `adb reverse` 的 Android 4.x。两版应使用
相同传输方式对比，USB 结果不能代表公网下载速度。

`--device` 和 `--case` 均可重复指定。未选设备时，不在线的设备也列为缺测。

| 范围 | 来源 |
|---|---|
| 默认 | `hls-vod`、`http-ts-live`、`http-mp4`、`ku9-hls`、`ku9-flv`、`cjs-hls`、`cjs-flv` |
| 另外可选 | `hls-live`、`http-flv`、`dash`、`web-mp4`、`web-hls` |

视频为本地生成的 640×360 25fps H.264/AAC。CJS 在计时前安装带校验值的本地站点和匹配
ABI 的空模块，切台时运行真实脚本；Ku9JS 经 HTTP 加载，再交给宿主执行。两种脚本都解析到
同一组 HLS/FLV，测的是已配置频道的实际切台开销，不含安装插件、在线内容站响应或用户操作。
WebView 用系统内核。独立调试包与经混淆的正式包可能有差异，完整上线流程另见 [STANDARD_FLOW.md](STANDARD_FLOW.md)。

## 指标与判定

- 首帧从调用切台开始，每 80 ms 采样一次。要求播放请求已更新，目标视频已准备好且有宽高。
  Android 4.0.4 系统播放器和直接在网页播放的场景用播放时钟辅助推断；CSV 的 `readiness` 会标出方法。
- 稳定要求在观察期间播放时钟累计推进至少 72%，最大停滞低于 2.5 秒，连续缓冲低于
  2.2 秒，没有报错且仍在原播放请求。记录 IJK 在第 2 秒后的平均输出帧率供诊断。
  这不是对屏幕逐帧视频、声音或主观流畅度的验证。
- P50 和 P90 只计算同设备、同来源、同轮都出帧的样本。P50 取中位数，P90 取向上取整的第
  90 百分位，Δ 为候选 P50 减基线 P50。任一耗时增加超过 `max(80 ms, 基线 × 5%)` 或候选未全部稳定即失败。
  可传 `--margin-ms 0 --margin-percent 0` 做严格对照。
- 退出码 `0 PASS` 只代表选定范围达标；`1 FAIL` 表示有回退或播放失败；`2 INCOMPLETE`
  表示设备缺失、构建或探针错误、重复样本、观察不足或无法配对。缺测时优先返回 2，
  报告仍保留其余失败。不把 `build` 成功视为实测通过。

## 查看与复算

默认目录 `output/performance-ab/<时间-随机号>/`，也可用 `--output` 指定尚不存在的新目录。
保留各版 Git 提交、工作区是否有改动、独立 APK 及 SHA-256、分设备原始日志和 CSV，
总表 `samples.csv`、按设备及来源汇总的 `report.md` 和 `report.json`。每轮先后播放预热、
收尾对照视频，任一失败该批标为缺测，可从对应设备的原始日志排查。

```powershell
# 只复算本轮，不使用设备。复算时带上采样时选择的设备、来源、轮数和观察时长
python tools/regression/performance_ab.py report --input output/performance-ab/某轮/samples.csv

# 旧对照的 core 阶段前九轮只观察约 1.25 秒。按原条件复算，不等于通过 10 秒门槛
python tools/regression/performance_ab.py report --input output/20261210-v182-device-matrix/samples.csv --phase core --hold-ms 1250

# 离线自测
python tools/regression/test_performance_ab.py
python tools/regression/test_standard_regression.py
```
