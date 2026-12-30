# 兼容性

本文说明支持范围、随 Android 版本变化的实现差异、四种连接方式的能力边界，以及目前**尚未在真机验证**的部分。相关文档：[ARCHITECTURE](ARCHITECTURE.md)（组件与信任边界）、[CODE_MAP](CODE_MAP.md)（代码落点）、[PRD](PRD.md)（功能范围与约束）。

## 1. 支持范围

| 项 | 值 |
|---|---|
| 最低系统 | Android 11（API 30） |
| 目标系统 | Android 16（API 36） |
| 主验证环境 | Android 17（API 37，如 OnePlus PKG110 / ColorOS）按 `targetSdk 36` 行为运行 |
| 编译 | `compileSdk = 37`（minor 2，build-tools `37.0.0`）、`targetSdk = 36`，JDK 17；AGP `9.5.3`、Gradle `9.9.4`、Kotlin `2.5.0`（AGP 内置 Kotlin） |
| 机型 | 64 位 ARM（`arm64-v8a`） |
| 语言 | 中文、英文 |

`compileSdk` 领先 `targetSdk` 一个版本是为使用最新 AndroidX（Compose 1.13.1 等要求至少 37.1）；运行时行为仍按 Android 16（API 36）选择加入，升级到 Android 17 行为前需单独评估与真机走查。

应用只打包 `arm64-v8a` 原生库：普通 x86_64 真机或模拟器不能安装。若 x86_64 模拟器自带 ARM 转译（`ro.product.cpu.abilist` 含 `arm64-v8a`，如 MuMu 模拟器 6.8.21 / Android 15），可以安装并运行；2026-12-22 已在 MuMu 模拟器上验证安装、网络调试探针与四条应用管理异常路径。第 7 节的模拟器走查使用 ARM 镜像（软件模拟或 ARM 转译）。

更新包会校验目标系统的 `minSdk`：系统版本低于安装包要求时不提供更新。

## 2. 随系统版本的变化

| 能力 | 差异 | Android 版本 |
|---|---|---|
| AppOps 逐条历史 | 11 的历史表不可用：改用带 `--include-discrete` 的读取，系统不支持该选项时只读最新值；12 起走标准历史 | 11 / 12+ |
| AppOps 分时段计数 | 11 上系统不提供历史计数，返回空；12 起可读 | 11 / 12+ |
| 归属来源（attribution） | shell 身份读取调用时需要归属来源，否则部分操作看不到发起方 | 12+ |
| 无线调试配对加密 | 平台未提供 keying material 导出时使用 Conscrypt 实现；12 起优先平台接口 | 11 / 12+ |
| 通知 | 13 起需要运行时通知权限，没有权限时监测通知不显示 | 13+ |
| mDNS 发现 | 所有版本的常规搜索都监听原始 mDNS 应答；只有解析服务的方式不同：14 起用系统的 NSD 回调（`registerServiceInfoCallback`），更早版本或系统拒绝该回调时用 `resolveService` | 11–13 / 14+ |
| 前台服务类型 | 14 起需声明 `specialUse` | 14+ |
| 按连接统计流量 | 需要系统支持（packets 来源）；不支持时字节数为空 | 14+ |
| 强制全面屏（edge-to-edge） | 16 起对 `targetSdk 36` 强制生效；`MainActivity` 已显式 `enableEdgeToEdge()`，各页用 `WindowInsets.safeDrawing` / Scaffold 内边距避让系统栏 | 16+ |
| 预测性返回 | 16 起对 `targetSdk 36` 默认启用；页面栈通过 Compose `BackHandler` 处理返回，无自建 `onBackPressed` 拦截 | 16+ |
| 大屏方向与尺寸限制 | 16 起忽略 `screenOrientation`/可调整大小限制（最小宽度 < 600dp 除外）；本应用清单未锁定方向，需在平板/折叠屏真机确认排版 | 16+ |
| 16 KB 页大小 | 16 起部分设备使用 16 KB 内存页；发布 APK 内 `libadb.so`、`libmingji_shell.so` 等 `.so` 的 LOAD 段均为 `0x4000`（16 KB）对齐（NDK r28.2 默认） | 16+ |
| 调试开关读取 | Android 17（API 37）起系统可能把调试开关抹成 0，此时按“未知”处理，不当作关闭 | 37+ |

## 3. 四种连接方式

| 方式 | 需要 | 手机重启后 | 身份 | 限制 |
|---|---|---|---|---|
| 无线调试（推荐） | Wi-Fi；开发者选项与无线调试；一次配对码 | 配对保留，需重新开启无线调试 | shell | 断开 Wi-Fi 可能让系统结束调试服务；建议同时开启 USB 调试 |
| 网络调试 | 手机已开放本机 ADB 端口 | 需重新开放端口 | shell | 探针不会替你开放端口；同网其他设备也可能访问该端口 |
| Shizuku | Shizuku 正在运行并授权明迹 | 需 Shizuku 运行 | shell（Shizuku 以 root 启动时为 root） | Shizuku 停止即失去连接 |
| Root | Root 管理器授权 | 授权有效即可 | shell（应用管理以 root 执行） | 需自行承担 root 带来的风险 |

四种方式都运行同一个 shell 探针；只有 Root（或以 Root 启动的 Shizuku）会改变**应用管理操作**的执行身份。

## 4. 厂商与系统定制

- **自启动**：DNS 记录在重启或更新后需要恢复 VPN 授权，部分系统（如 ColorOS）需先在“自启动”里允许明迹。
- **厂商操作名**：应用管理相关的操作名、受保护组件、系统统计中的厂商操作名都在规则文件里（`assets/rules/manage.json`、`app_ops.json`），以数据表达，不按厂商写分支。
- **定制限制**：部分系统会清理 AppOps 历史、限制后台读取，或对连接表字段有裁剪。遇到这类情况，界面表现为记录缺项或“来自系统记录”为空，而不是报错。
- **ColorOS 权限限制**：Shizuku 授权前需关闭开发者选项的“权限监控”；ColorOS V17.0.0 中文界面隐藏了该项，需让系统设置以英文显示后在开发者选项底部打开 “Disable system optimization”（可只临时切换 Settings 应用语言：`adb shell cmd locale set-app-locales com.android.settings --locales en-US`，测后设为空字符串还原，无需改系统语言；开启时有耗电与功能异常警告，测后应关闭）。以 shell 身份对系统预装应用执行「仅为当前用户卸载」会被系统拒绝（`only root can delete system app for a particular user`），需 root 或其他允许该操作的厂商机型。详见第 9 节。

## 5. 尚未在真机验证

以下路径代码与单测已覆盖，但没有在足够多的真机上验证过，发布说明中不应把它们当作已验收。验证后把 `[ ]` 改为 `[x]`，并在该行“已知情况”之后补充机型、系统版本、日期与连接方式（没有结果就不要勾选）。

| 状态 | 待验证项 | 已知情况 |
|---|---|---|
| [ ] | 无线调试配对 Android 11（Conscrypt 路径）握手 | 12+（平台 keying material 路径）已在 Android 17 真机上走通成功、取消与未找到服务三条路径 |
| [ ] | Android 16（API 36）真机走查：edge-to-edge 避让、预测性返回、大屏/分屏排版、前台服务与通知 | 代码与单测已覆盖，尚无 Android 16 真机结果 |
| [ ] | 卸载／移除（`pm uninstall` 与 `pm uninstall -k`）后，各厂商系统上 `pm list packages --user N` 的输出差异 | 2026-12-20 在这台 ColorOS Android 17 上验了无线调试、网络调试、Shizuku 三种方式各一次卸载与恢复；预装应用仅当前用户卸载被厂商要求 root，其他厂商未验，见第 9 节 |
| [ ] | 网络调试端口在厂商系统上的查找与复用 | 不支持时字节数为空；2026-12-20 在 ColorOS Android 17 上 `adb tcpip 5555` 开后自动识别「端口 5555」并完成连接与卸载/恢复，见第 9 节 |
| [ ] | 14+ 的按连接流量统计在不同厂商内核上的可用性 | 不支持时字节数为空；2026-12-30 复核 OnePlus PKG110（Android 17）`perfetto --query` 仍无 `android.network_packets`，详细档记 `packet trace off` |
| [ ] | 分时段系统计数在清空历史、切换用户后的刷新行为 | 见第 6 节 |
| [ ] | 工作日与休息日各一段连续监测 | 与上几项一同走查 |
| [x] | 0.17.5 性能与资源占用评审改动（0.17.5 评审）：Perfetto 按启动时刻排期与 `trace gap` 标注、trace 缓冲跨段复用、通知摘要与提醒 `summaryOnly`、运行中卡片报告 60 秒缓存、覆盖单次查询与更早趋势缓存、lookups/connections 流式读取、`EventSpool.forEachLine` 分块、`ProcNet.parse` 先取状态 | 2026-12-24 单测覆盖（`PerfettoScheduleTest`、`TraceBufferTest`、`NoticeReportParityTest`、`MonitorFlowTest`、`MonitorCoverageSliceTest`、`EarlierTrendCacheTest`、`DomainNamesTest`、`EventSpoolTest`、`BinderCallsTest`、`NetworkPacketsTest` 等）；同晚在 OnePlus PKG110（ColorOS Android 17，无线 adb，未充电）用提交 `2672852` 本地 release 签名包（versionCode 47，覆盖安装保留数据）验证：详细档运行 16 分钟，其中 700 秒含 26 段完整 trace 会话，`ran` 30048–30110 ms、`exit` 48–110 ms、`parse` 305–589 ms、`overlap` 2048–2110 ms，无 `trace gap`；监测页「本次」显示「本次会话无中断，监测运行中」，常驻通知正常，`logcat -b crash` 无记录；停止监测后探针与 perfetto 退出并恢复省电档。详见 `PERF-NOTES.md`。仍未真机验证的两项（流式查询 30 天耗时、探针分配热点/完整 hprof）见下一行。同晚 23:14–23:23 第二轮：详细档 17 段 trace 会话（448 秒）`ran` 30050–30093 ms、`parse` 75–462 ms、`overlap` 2048–2092 ms，无 `trace gap`；「今天」范围下运行中卡片显示会话开始时的缓存值约 60 秒，随后与总计一起刷新；`dumpsys meminfo` 分解 34 点显示探针 PSS 92.3–140.1 MB 的波动与 Java Heap、Native Heap 同步（r=0.97），属分配驱动，完整堆分析未做（见下一行）。同晚 23:50–23:53 第三轮（省电档，设备端脚本点击 + `uiautomator dump`）：60 秒内跨「本次／今天／7天」切换五次采样，运行中卡片保持「应用 5 个 · 访问 5 次 · 内存 95 MB」而「总计」随范围在 5／7,013／41,723 间变化；超过 60 秒后再次打开系统设置产生新访问，回到明迹时「7天」总计已由 41,723 变为 41,724 而卡片仍为 5 次（缓存命中），约 72 秒后再采样卡片更新为 6 次（过期重建）。同晚 23:57–00:12 第四轮（详细档，熄屏）：`mWakefulness=Dozing` 的 12.5 分钟内 17 段完整 trace 会话，`ran` 30036–30457 ms、`exit` 36–457 ms、`parse` 38–1353 ms、`overlap` 1927–2319 ms（最小值比 2000 ms 短 73 ms，仍在 100 ms 容差内），无 `trace gap`，停止后探针正常退出（`monitor exit code=0 reason=shutdown requested`）；`am dumpheap` 与 `am dumpheap -n` 对 shell 上下文的 `mingji_probe` 均返回 `Unknown process`，无法做 hprof 堆分析。同晚 00:16–00:51 第五轮（省电档为主）：打开「显示监测摘要」与「需关注提醒」后，常驻通知先显示「访问 0 次 · 后台 0 次」，前台刷新后与「本次」一致；但在后台（亮屏，详细档约 3 分钟、省电档两次 2–3 分钟）通知数字均未变化（78、112、121），回到前台后跳至 105、113、132，尚无法区分后台更新未生效与后台按设计只读 spool 而新增访问来自系统历史；提醒通知未触发；开关与设置已恢复。同晚 01:02–01:12 第六轮（临时 `MingjiNotice` 日志追踪，已撤销，设备已装回干净包）：前台 tick 每 60 秒准点、摘要 6 次/后台 1 次并成功发通知；后台 3 分钟内 0 次 tick 而 spool 持续增长，进程被系统冻结（`/sys/fs/cgroup/apps/uid_10465/pid_<pid>/cgroup.freeze=1`、`frozen 1`，离开屏幕约 10 秒后触发，系统日志 `NativeFreezeManager: freezeForAppSwitchScene`，厂商服务 `oplus_freeze`；`deviceidle whitelist` 不能避免）；切回前台解冻瞬间在 `visible=false` 下补跑 tick：`changed=true due=true`、`sessionReport(summaryOnly=true)` 106–137 ms、通知成功更新为 19 次/后台 2 次。结论：后台链路本身正常，后台数字不变是系统冻结进程所致，记录不丢、恢复运行时即补齐（决定不加闹钟/JobScheduler 唤醒，作为系统行为记录，设置页「通知」说明中英文已补充冻结时顺延到回到明迹后补齐）；同晚 01:47–02:28 第七轮（设备已拔电、干净 `c8e0c95` 包、详细档）：熄屏 40 分钟不触达 adb 后 `mState=IDLE`（约 37 分钟处于 deep-idle），期间 49 段完整 trace 会话 `ran` 30037–30565 ms、`exit` 37–565 ms、`parse` 40–804 ms、`overlap` 1773–2360 ms，相邻间隔 36–58 秒，无 `trace gap`，深度 Doze 排期通过；02:34–02:39 第八轮（同机同包，详细档，仅开「需要关注提醒」）：复制测试文本后循环 12 次启动拼多多，切回明迹后收到提醒通知（`id=2003`、`tag=frequent`、`channel=attention`，标题「短时间内反复读取」、正文「微信输入法」），监测页「需要关注」出现「短时间内反复读取 1 个应用」（`postAlert` 真机触发通过）。验证机型系统与连接方式：OnePlus PKG110 / ColorOS Android 17（PKG110_17.0.0.105(CN01)），无线 adb，2026-12-24 至 2026-12-25 |
| [x] | 0.17.5 评审剩余：流式查询在 30 天大数据量下的耗时、探针分配热点/完整 hprof 分析 | 2026-12-29 桌面 JVM 30 天合成基准量到流式读（`forEachAccess` 24,000 行 82.5 ms / 8.6 MB，`forEachCall` 275 行 2.5 ms，`forEachConnection` 960 行 3.1 ms），真机 30 天 SQLite 流式耗时并入 0.17.6 真机复测清单；2026-12-30 在 OnePlus PKG110（Android 17）用独立包名隔离 debug 测试包（未改动真实明迹与数据，埋点仅在临时 worktree）完成探针分析：`am dumpheap` 仍 `Unknown process`，`perfetto` 的 `android.java_hprof` 明确报 shell UID 2000 `not profileable`（heapprofd 无样本）；改用临时 `Debug.dumpHprofData` + GC，11 个详细档 30 秒会话解析分配 42.0–64.6 MB（均值 56.0 MB），定位 `hostNames` 对 null 未命中反复读 `/proc/<pid>/cmdline`（每段 582–1168 次 vs 14–44 个 pid）并修复为缓存空串，修复后同配置 24.7 MB（-56%）、cmdline 读取 15 次=15 个 pid；GC 后 hprof 两次均稳定在堆 9.14 MB / 38.05 MB dump（`[B` 11.82 MB 等主要为框架与 6.25 MB trace 缓冲），无探针常驻泄漏；详见 `PERF-NOTES.md` |
| [ ] | 应用管理异常路径：丢失应答回读、未确认解冻抑制自动重冻、自动重冻失败审计、重装失败语义 | 2026-12-22 单测覆盖（`ManageAnswersTest`、`FreezeWatchTest`、`ReinstallVerdictTest`）；同日在 MuMu 模拟器 6.8.21（Android 15，x86_64 + ARM 转译，网络调试 shell）用带测试故障注入的 debug 包复现四条路径通过：丢失应答回读判 `UNVERIFIED`、未确认解冻抑制自动重冻、自动重冻失败写 `auto=1 / NOT_APPLIED` 审计、重装冲突明确失败判 `NOT_APPLIED`；真机仅验证正常冻结/启用回读、自动重冻成功与审计，四条异常路径真机未构造 |
| [ ] | 0.17.2 性能与资源占用评审改动（0.17.1 评审）：采集档位（详细／标准／省电）切档对运行中探针生效与未采集标注、屏幕状态显示回调与兜底轮询、后台通知不读系统访问历史且无新事件不重建、前台重建 15 秒 / 19 倍节流、跟踪丢事件 note、域名记录 TCP 定时器按需运行 | 2026-12-23 单测覆盖（`ScreenStateWatchTest`、`CollectionProfileTest`、`CollectionGaps`、`FtraceStatsTest`、`MonitorRefreshRulesTest`、`MonitorNoticeRulesTest`、`MingjiSyncTest`、`DnsTcpTest` 等）；`ftrace_stats` 字段号用一台 Android 17 真机的 `.pftrace` 核对（该样本 0 丢事件）；同晚用 0.17.1（versionCode 43，release 签名）在 OnePlus PKG110 / ColorOS Android 17 无线 adb 补测四态息屏各约 30 分钟（详见 `PERF-NOTES.md`）：三档切档对运行中探针生效（探针日志连接表轮询 5000/10000/30000 ms，省电档关闭调用跟踪后 perfetto 退出），停止监测后探针与 perfetto 退出；该机 `perfetto --query` 无 `android.network_packets`，详细档也记 `packet trace off`，逐包字节待支持该数据源的机型再验；2026-12-23 晚首轮补测已确认：息屏后约 2 秒内事件即标 `screen:false`，早于 30 秒兜底轮询，回调送达；亮屏退到后台约 78 秒内探针无 `dumpsys` 子进程；亮屏前台「总计」相邻变化间隔约 29.3 秒（未按 3 秒重建）；2026-12-23 22:08 覆盖安装含最新 `main`（`2f2b22e`）的 release 包后补测域名记录开启场景：向 `10.215.173.2:53` 发送 TCP DNS 查询收到正常响应，空闲 TCP 连接约 29 秒后被 `DnsTcp` 按需定时器回收，说明 TCP tick 在连接存在时运行、清空后停止。2026-12-28 用临时埋点包（未合入 main）在同机直接读出：显示回调被接受但漏报时，30 秒慢轮询发现 screen 变化并补记（record=true），随即注销失效监听降到 1 秒轮询，亮/灭屏约 1 秒内被记录；域名记录开启时复查间隔亮屏 5000 ms、息屏（Dozing）后下一次触发改排 30000 ms、再亮屏回到 5000 ms（每次运行后按当时 isInteractive 重新选择），详见 PERF-NOTES.md。跟踪丢事件 note 已于 2026-12-30 用隔离 debug 测试包在 OnePlus PKG110（Android 17）真实触发：`buffer_size_kb: 64` + `drain_period_ms: 60000` 使内核 ftrace overrun 1,356,383，探针写 `state=trace reason=trace lost`（无 `until`）monitor note，保留的 `.pftrace` 独立解析 overrun 合计一致，未污染真实记录；仍未上机验证仅剩逐包字节可用机型（2026-12-30 复核当前 PKG110 `perfetto --query` 仍无 `android.network_packets`，本机仅 android-30 模拟器镜像）。另同晚补测 R1 开始监测首屏：点击后 0.77/1.25 秒仍在「启动中…」，1.76 秒显示「监测中 0:00:00」并直接呈现当前会话报告（总计 0 次、22:28–现在），无需等待系统历史读完，首屏等待体感可接受；同晚干扰对照：「设置」冷启动 3 次中位 308 ms（停止）/262 ms（详细档），滑动 gfxinfo 掉帧 0.55%/0.74%，差异在单组噪声内 |
| [x] | 域名记录与 Android「私人 DNS」的切换矩阵（关闭／自动未启用、自动已启用、严格模式可用／不可用、运行中切换、暂停期间停止、解除后自动恢复） | 2026-12-20 在 ColorOS Android 17（OnePlus PKG110，Wi‑Fi + 5G，USB）用 `bf77d03` release 签名包验了关闭、自动未启用、严格可用（`dns.alidns.com`）、严格不可用（`nonexistent.invalid`）、运行中切换与暂停时退出；2026-12-21 凌晨用 `460020c` 复测暂停标题与 `refresh()` 重读（回到应用保持暂停、解除后恢复、白名单变更重建隧道），并在展开的通知栏实际点按「停止记录」通过；2026-12-21 晚又用 `d2f1709` release 签名包在 ColorOS Android 17（OnePlus PKG110）复测：严格模式冷启动暂停通知从首次采样起无运行文案闪现、无 `tun0`；自动模式 Wi‑Fi DoT 加密 + 移动网络明文混合场景下按系统默认网络暂停/恢复，后台连续开关 Wi‑Fi 10 轮无卡停，并修复了后台网络回调滞后导致偶发停在暂停态的问题，见第 10 节 |
| [x] | 真机 DNS 抓包确认 Private DNS 暂停／切换后没有明迹发出的 UDP/TCP 53 明文载荷 | 2026-12-21 在 ColorOS Android 17（OnePlus PKG110，Wi‑Fi + 5G，USB）用 `460020c` release 包完成两轮抓包。第一轮以电脑临时作为 DNS/DoT 端点：Off 下受控域名出现在 UDP 53；Automatic 已启用与 Strict 暂停期间 `tun0` 撤下，受控测试域名在 UDP/TCP 53 均为 0，系统解析分别经端点 DoT 与严格加密正常工作。第二轮用 PC 移动热点 + Windows `pktmon` 在本机网卡侧原始抓包（68,313 帧、184.9 秒，tshark 分析）：Off 捕获 `capoff3` 的 UDP 53 查询；Strict 与 Automatic 激活后受控测试域名在 UDP/TCP 53 均为 0，并直接观察到手机到 853 的 DoT/TLS 流量；策略生效后明迹未再转发明文。切换后约 0.7 秒过渡期内可见 Android 系统解析器自身的 bootstrap／旧 VPN DNS 残留重试明文（Strict 仅 `dns.alidns.com`，Automatic 为 3 个普通域名的直连查询，包从手机 Wi‑Fi 直接发出、不是明迹转发副本），已单独记录，详见第 10 节 |

| [x] | 阶段 C 缺口区间（协议 42）：探针缺口通知带 `until` 并合并区间、数据库 v16→v18 迁移（原有 v16 库升级时 `daily_agg` 加列并回填、建 `day_coverage`、`monitor_event.until_t`、`day_coverage.calls_gap_ms`）、带起止缺口的模型/导出/文案 | 2026-12-25 OnePlus PKG110（Android 17 / ColorOS）真机走查：官方 0.17.5（v16 库）上先跑一次监测（16:45–16:47，8 次访问），覆盖安装阶段 C 签名包（versionCode 47，证书 SHA-256 `45e78766…d25a8`）后无崩溃、旧会话与 8 次访问保留；在省电档监测约 3 分钟后切到详细档（调用追踪运行 2 段正常会话），期间 kill 探针的 logcat 子进程，探针 30 秒后重建 logcat，首页本次会话提示「部分进程启动记录中断，监测时长不受影响」；停止后强停重开触发每小时覆盖汇总并导出全部记录：`raw/monitor_events.csv` 表头为 `time,time_ms,until,until_ms,state,reason`，`proc` 缺口一行为 `t=16:48:28`、`until=16:48:58`、`reason=event log ended`（合并成一条）；`raw/day_coverage.csv` 表头含 `calls_gap_ms`，当天 `covered_ms=435513`、`calls_ms=bytes_ms=164196`（详细档 16:51:04–16:53:48）、`calls_gap_ms=0`、`proc_gaps=1`；`summary.md` 标题与“off or broke off”文案、README 新列说明均生效；恢复官方 0.17.5 后弹出「旧记录已保留（mingji.db.kept-v18）」并能正常打开新记录。按未触发项：kill perfetto 子进程后下一段跟踪仍按排期接上，未产生 `trace` 缺口行（无 `until` 的 `trace` 行与 `calls_gap_ms>0` 只有单测覆盖）；v16 直接升 v18 已真机验证，v17→v18 单步由 `MingjiStoreTest` 覆盖；桌面端 `LogExportShareTest` 发现 `summary.md` 对带 `until` 行的说明把 `trace lost` 之外的 `trace write`/`trace kill`/`trace drain` 也写成带 `until`，已改为“带 `until` 的才表示一段中断结束，不带的只标时刻” |

| [x] | 阶段 D 小时摘要与数据层 v19→v20 收尾（R1/R2/R4）：官方 0.17.5（v16）→ v19 中间包 → v20 当前包覆盖迁移、首页/按应用/按类型/关注详情/应用页摘要/时间线/记录详情按需明细、导出 `raw/day_coverage.csv` 的 `rule_version` 与整机覆盖说明 | 2026-12-25 OnePlus PKG110（ColorOS Android 17，无线调试监测）真机走查：官方 0.17.5（v16 库）上 `adb install -r` 覆盖安装同签名 v19 中间包（提交 `77d5abc`，versionCode 47），旧记录保留、启动无崩溃；在 v19 上开始监测约 1 分钟（9 次访问，探针 `mingji_probe` 与 `perfetto` 运行），停止后强停重开触发每小时覆盖汇总，完整归档导出 `raw/day_coverage.csv` 为 9 列，`2026-12-25` 行 `covered_ms=66649`、`calls_ms=bytes_ms=66649`、`calls_gap_ms=0`、缺口与丢失均为 0；随后覆盖安装同签名 v20 当前包（提交 `0575770`，versionCode 47，数据库 v20），强停后启动无崩溃，旧会话与 46 次访问保留。v20 导出 `raw/day_coverage.csv` 表头为 `day,covered_ms,calls_ms,bytes_ms,calls_gap_ms,trace_gaps,proc_gaps,lost_events,computed_at,rule_version`，同日行 `rule_version=2`、`computed_at=19:28:23`（v20 启动重算当日行，旧行默认 1 由 `MingjiStoreTest` 的 v17→v20 迁移用例覆盖）；README/summary 含 `rule_version` 说明及“单应用导出时此表仍为整机覆盖”。v20 首页更早趋势 5 个历史日显示「未监测」并更新 note（有覆盖显示「覆盖时长」由单测覆盖，设备上未构造历史覆盖行）；监测页按应用/按类型、关注详情、应用页摘要、时间线/记录详情（`setDetailWanted` 按需明细）逐页打开无崩溃；再次开始/停止监测正常，探针与 perfetto 均退出；单应用导出仍含整机 `day_coverage.csv` 且 README/summary 说明生效。测后删除设备导出 ZIP 与界面转储，恢复官方 0.17.5 包（SHA-256 `477d686cfeaba3fe7643ac88bd445c41623b76f2625fcba7201294e727d23f91`）：按既有降级保护提示「旧记录已保留（文件名 mingji.db.kept-v20）」并新建记录正常打开，`kept-v17` 未触碰 |

| [x] | 0.17.6 小时摘要复核修复：数据库 v20→v21（`access_span` 部分索引）、长会话跨小时上下文与整点后迟到记录使摘要与完整报告一致、需要明细时只建一次完整报告 | 2026-12-26 单测覆盖（`HourSummaryTest` 新增整点后迟到记录、跨两小时 active 会话关闭、窗口前开始的长会话、计算期间写入保持脏标记、重复调用不标脏、`uids` 只看窗口、回看查询执行计划、v20→v21 迁移；`MonitorReportFlowTest` 断言 `detailWanted` 时只读一次 lookups 且通知数字与完整报告一致；`NoticeReportParityTest` 断言通知摘要跳过 `lookups`、同域名多地址时 `destinations` 按原始地址计数而通知数字与提醒不变；`HourSummaryTest` 补充事件串单次扫描编解码容错、批量脏标记提交/丢弃与未变脏小时的解码缓存失效（替换/标脏/重置/清理））。2026-12-26 23:51–12-27 00:06 真机量测：OnePlus PKG110 / ColorOS Android 17（API 37，USB），官方 0.17.6 `0053bb3`（v20）覆盖安装同证书 `main` `de8a8f4`（v21）测量包，保留 25→26 小时会话（25,994→26,322 次访问 / 74–75 应用）、`adb install -r` 无崩溃且 v21 迁移完成；设备 SQLite 3.50.6 执行计划确认 `access-span` 走 `access_span` 部分索引（`USE TEMP B-TREE FOR ORDER BY`），`access-window` 仍走 `access_uid`；首次整批建缓存 349→241 ms（25→26 小时），`REPORT windowRows` 67,921→4,356，逐小时合计 64,155→3,958 行；稳态摘要 10 次 114–166 ms（基线 8 次 54–95 ms 中位数约 89 ms），缓存命中 25–26/26 小时、`hour_summary` 每次读 630→0–36 行；每小时重建事务 4–18 ms（最大 18 ms），`pullEvents` 同步 8–20 ms/2–19 条无阻塞；PSS 59,745 KB（无 Activity）。2026-12-28 用临时分段埋点包（基于 `main` `e9e2130`，同证书覆盖安装、未合入 main）补测：通知专用 `summaryOnly=true, overview=false` 独立计时 6 个样本 166.3–221.0 ms（`pLookup=0`，跳过 lookups；总计与同数据 `overview=true` 摘要及全量报告逐项一致）；用相机预览构造 16:58–17:01 跨整点 active 会话，关闭后「今天」摘要与全量报告总计一致（83 应用 / 7,514 访问 / 3,995 vs 3,993 调用，差 2 次为晚 13 秒新增）；稳态耗时定位到 `forEachConnection`／流量／`opCounts`／`sumApps` 等既有分段（小时摘要与缓存仅约 0.5–2 ms），同 build 波动 233–345 ms，跨时段对比不作回归信号；基线 PSS/缓存占用未采（v21→v20 降级会隔离当前库，不降级安装），当前 main 干净包 PSS 无 Activity 67,187 KB、热前台 76,579 KB。测后恢复为干净 main 包，v21 数据保留且探针恢复运行，设置已还原（常驻通知开、摘要关、提醒关）。详见 `PERF-NOTES.md` |

验证时优先覆盖：配对成功／取消／超时、三种连接方式各做一次卸载与恢复、分时段计数在历史被清空后的概览、工作日与休息日各一段连续监测。

配对的三条路径已在 Android 17（OnePlus PKG110）上验过：配对码经通知输入成功；同一流程在系统弹窗未打开时输入配对码，20 秒后报“未发现配对服务”，状态回到等待新码；在等待期间点“取消”回到未配对页。已配对后把系统「无线调试」关掉再打开，监测未中断，记录继续增长。2026-12-14 又走通一次完整配对（系统弹窗 + 通知内输码）：配对后连接可用——停止监测能完成并闭合旧会话，重新开始监测能拉起新的探针进程；配对后连接这一段因此在 Android 17 上算验过，Android 11 的 Conscrypt 路径仍未验。

2026-12-20 在 Android 17（API 37，OnePlus PKG110 / ColorOS，无线调试连接）上对 `de43c1a` 的本地 release 签名包（targetSdk 36，与线上同证书同 versionCode，`adb install -r` 覆盖安装、数据保留）做了走查：edge-to-edge 避让在监测、应用、应用详情、设置、连接、通知、关于各页正常（状态栏透明、内容不压状态栏，底部导航悬浮于手势条上方）；应用详情用边缘返回手势回到应用列表正常，ColorOS 显示系统侧返回提示，未观察到崩溃；`wm size 1080x1200` 半高窗口下页面可滚动、底部导航不遮挡可滚动内容、无崩溃；打开常驻通知后 `MonitorNotificationService` 以 `isForeground=true`（`FOREGROUND_SERVICE_TYPE_SPECIAL_USE`）运行，通知通道 `monitoring`，标志 `ONGOING|NO_CLEAR|FOREGROUND_SERVICE`，标题“正在监测”；「检查更新」经镜像返回“已是最新版本”；卸载提示新文案（含安装包备份）显示正常。重装两次后旧会话保留（3 天 11 小时），探针自动恢复，界面如实标注“本次会话部分调用记录中断，监测时长不受影响”。该机页大小为 4 KB，16 KB 页、真正分屏/平板或折叠屏、Android 16 本机仍未验；测试后已用 `adb install -r` 恢复官方 `mingji-0.16.2.apk`（数据保留）。

2026-12-21 在 Android 17（API 37，OnePlus PKG110 / ColorOS，USB，发布签名包 0.16.2 / versionCode 41，提交 `1151ea9`）上验证了协议 39 探针握手：正常握手约 2 秒内进入“监测中”；`oneway attach` 实际下发事务码 2、`flags=17`；在线真探针期间 shell 投递假 Binder（立即返回与阻塞两种）均未被采用，原探针不被顶替；杀掉真探针后阻塞型假 Binder 在 3.001 秒被拒绝且主线程无 ANR；非 shell 测试 App 回调 `TOKEN_HELLO` 在 3.000 秒被拒；杀 App 重开、杀探针重启、后台息屏握手、旧协议 38 拒绝均通过；App 内通知输入无线调试配对码后恢复无线连接，点击“停止监测”再点“开始监测”均能拉起协议 39 的 shell 探针并回到“监测中”。

2026-12-22 在 Android 17（API 37，OnePlus PKG110 / ColorOS，无线调试）上对正式发布签名包 0.17.0 / versionCode 42（提交 `4914bb6`，同证书，`mingji-0.17.0.apk` 6,401,518 字节，SHA-256 `6e7a9b5e0b646e8a069f74843bc2f8ccb6070857bcea14086c702d938e65b08b`）做了覆盖升级验收：设备原已安装官方 0.16.2 / versionCode 41 且正在监测（旧探针 pid 24262）；`adb install -r` 覆盖安装成功并保留数据（`lastUpdateTime` 01:04:59）。启动新版本后，旧探针记录 `monitor exit code=0 reason=APK changed or removed`，supervisor 随后以 `ProbeMain com.libai4hao.mingji 39` 拉起协议 39 探针（pid 343）；`com.libai4hao.mingji` 进程存活，`MonitorNotificationService` 保持前台（`isForeground=true`，通知通道 `monitoring`，id 2001），Perfetto 调用追踪进程存在（`calls-2.pftrace`），无需重新配对。

2026-12-22 晚在 Android 17（API 37，OnePlus PKG110 / ColorOS，无线调试）上用本地签名的 `ad5fdfa` / `e18ab76` release 构建（版本 0.17.0 / versionCode 42，同证书，`adb install -r` 保留数据）复验了探针与应用管理修复：对 `com.kwai.kling` 的停用/启用回读与审计记录正常；临时开启「重新启用时自动停用」后 `pm enable` 该应用，触发 5 分钟节流的自动重冻并新增一条审计行，测后已恢复应用为启用、设置恢复关闭；监测已连接时写 `reoffer` 文件，`probe.log` 出现 `asked to offer again; offering anew` 且监测不掉线；8,388,651 字节的 `events-898794.jsonl` 分段被 App 完整读取并删除；杀掉 logcat 子进程后写入 `"state":"proc","reason":"event log ended"` 并约 30 秒后重启新 logcat，首页显示“本次会话部分进程启动记录中断，监测时长不受影响”，60 秒内二次杀 logcat 被节流未新增 note；再次同包覆盖安装仅见 `monitor exit code=0 reason=APK changed or removed`，不再误写 `proc` 缺口。丢失应答回读、未确认解冻抑制自动重冻、自动重冻失败审计与重装失败语义仅单测覆盖，真机未构造。测试完成后已恢复官方 `0.17.0` 正式包并重新开始监测。

## 6. 清空 AppOps 历史后的表现（已知限制）

系统没有给应用层“清空历史”的命令：`cmd appops` 只有查询与写入，没有删除历史子命令。清理只能靠重启设备或 root 后直接删库，普通连接方式下都做不到。

因此**应用内不提供“清空历史”入口**，这一项也无法在没有 root 或重启的前提下验收。可以确定的边界：

- 界面不会因为外部清库而立即变化：只有下一次同步真的拿到新数据时才重建（前台每隔几秒拉一次，后台不常驻拉取），否则保持上一次读数；重新打开应用会重建一次；
- 计数在有无逐条历史时都按“完整 / 仅按时段”区分标注，不会因为历史消失就把计数标成完整；
- 逐条历史被清空后，时间线只显示会话与系统动作两类记录，不会补出“没有访问”的假记录。

清空后计数与标注的具体表现，等有 root 或可重启的窗口时再补测。

## 7. 发行版本记录：0.15.4 的启动崩溃

`0.15.4` 在部分设备上启动即崩溃（`NullPointerException`，读到一个尚未建立的会话簿）：采集器写在构造期的 `init` 里，早于 `sessionBook` 等属性初始化，同一句话里"慢一点"就会先跑到。复现与修复的边界：

- 可复现：API 30 模拟器（`-accel off` 的软件模拟）、Android 15 模拟器，首次启动十余秒内；release 包栈被 R8 抹掉符号，debug 包给出可读栈。
- 未复现：Android 17 真机（OnePlus PKG110 / ColorOS），时序够快。
- 已在 `0.15.5` 修复（`813d558`）：采集器改为类末尾所有属性就绪后启动，其余行为不变。
- 仍停在 `0.15.4` 且启动即崩的设备，应用内更新也走不到，需要手动下载 `0.15.5` 安装包覆盖安装；数据库按惯例保留。

## 8. 「对所有用户卸载」预装应用（0.15.6 起的路径，尚未真机验收）

与既有的「仅为当前用户卸载」（`pm uninstall [-k] --user N`，出厂安装包仍在、可从「已卸载」恢复）是两条不同的路径：

| 项 | 行为 | 取证方式 |
|---|---|---|
| 卸载范围 | 走框架 `IPackageInstaller.uninstall`，带 `DELETE_SYSTEM_APP(4)`，可加 `DELETE_KEEP_DATA(1)`；共享 APK 被删除，其他用户与工作资料一并失去 | 结束后用当前用户的包状态复核；仍在则报「未生效」 |
| 先移除更新 | 同一接口先以 `VersionedPackage(pkg, 当前版本)`、flags=0 卸载，回退出厂版（**清除所有用户数据**），复读确认版本已回退，再执行上一条 | 版本未回退则报原失败；回退成功而应用仍在则报 `RESET_ONLY` |
| 厂商拒绝 | 只在 ColorOS 的 `OplusForbidUninstallAppManager` 原文命中 system_server 的 pid 与时间窗时，才显示「厂商阻止」并附原文；否则报通用失败 | 与 0.15.4 的取证一致，没有证据就不猜 |
| 不可恢复 | 本机备份只覆盖当前用户，且恢复依赖出厂安装包存在——此路径把它删掉了，因此确认文案写死「只有系统更新或恢复出厂设置能恢复」 | 卸载后在应用详情页不再提供「恢复」 |

随系统版本的差异：

- API 33 起 `IPackageManager.getPackageInfo` 的 flags 参数为 `long`，更早为 `int`；两种签名都在运行时解析，解析不到时不发起任何卸载请求。
- 部分 ROM 会以 `STATUS_PENDING_USER_ACTION` 让安装器弹确认框，自动化下无人可点，30 秒后按「无法确认」返回，不重试。
- 该路径依赖反射访问 `IPackageInstaller`，厂商改动该接口时会在解析阶段失败并回落到 shell 的 `pm` 命令；回落只发生在没有要求移除更新时。
- **回落改变范围，也照实说**：回落走的是 `pm uninstall [-k] --user N`，只移除当前用户——共享 APK 仍在，工作资料与其他用户仍保留该应用，出厂包也还在、可从「已卸载」恢复。因此探针在结果里写 `"scope":"user"`，应用把这次更改按「仅当前用户移除」记账（「我改过的」与「已卸载」栏据此一致），界面改说"只对当前用户执行，其他用户与工作资料仍保留，可恢复"，不再显示"整机已移除、只能靠系统更新或恢复出厂"。只有走通框架安装器的那一次才按整机记账、才隐藏「恢复」。

尚未验收：以上路径在 ColorOS / HyperOS / 三星上各做一次「有更新的预装应用」与「无更新的预装应用」，并核对「已卸载」栏与恢复入口。当前仅有 API 30 模拟器与 Android 15 模拟器上的行为记录。验证后把 `[ ]` 改为 `[x]`，并在“结果”列写明机型、系统版本、日期与连接方式：

| 状态 | 待验证项 | 结果 |
|---|---|---|
| [ ] | ColorOS：有更新的预装应用整机卸载 |  |
| [ ] | ColorOS：无更新的预装应用整机卸载 |  |
| [ ] | HyperOS：有更新的预装应用整机卸载 |  |
| [ ] | HyperOS：无更新的预装应用整机卸载 |  |
| [ ] | 三星：有更新的预装应用整机卸载 |  |
| [ ] | 三星：无更新的预装应用整机卸载 |  |
| [ ] | 每次卸载后核对「已卸载」栏、恢复入口与“仅当前用户/整机”记账口径一致 |  |

## 9. 卸载／恢复真机验收（2026-12-20）

2026-12-20 在 Android 17（API 37，OnePlus PKG110 / ColorOS V17.0.0，构建 `PKG110_17.0.0.105(CN01)`，4 KB 页，中文系统）上对当前 main `6d00960` 的本地 release 签名包（targetSdk 36，同证书、versionCode 41，`adb install -r` 覆盖安装并保留数据）执行卸载/恢复验收；结束后已恢复安装官方 `mingji-0.16.2.apk`（数据保留）并切回无线调试，临时开启的 TCP 5555 端口、Shizuku 服务与「允许卸载预装应用」均已关闭/恢复。同日补充轮完成 Shizuku 方式验收（见 9.2）。

### 9.1 已完成：自行安装应用（`com.trianguloy.urlchecker`，URLCheck 3.5 / versionCode 47，单 APK）

- **无线调试**（已配对，探针 shell）：卸载成功；`pm list packages --user 0` 与 `-u --user 0` 均不再包含该包；备份目录 `Android/data/com.libai4hao.mingji/files/backups/com.trianguloy.urlchecker/` 生成 `base.apk`（SHA-256 `ddcb…` 与卸载前一致）、`icon.png`、`meta.json`（versionCode 47、签名者 `93d7…`）；「应用 › 已卸载」条目显示备份 1.2 MB。恢复成功：包重新出现，versionCode 47、签名 `820d0759`、pkgFlags 与卸载前一致，`installerPackageName` 仍为 `com.android.packageinstaller`，`firstInstallTime` 更新；打开进入首次引导页（应用数据已清空，符合预期）；备份目录与「已卸载」条目已清除。
- **网络调试**（`adb tcpip 5555` 开放本机端口，连接页自动识别「端口 5555」，探针 shell）：同一应用重复卸载/恢复，同样成功；备份内容与哈希一致，恢复后版本/签名一致、可打开、备份已清除。
- 两轮的系统包清单原始输出留存在临时验收目录；两轮管理操作日志均记录卸载 `成功 / Success`、恢复 `成功 / Success`，身份 `shell`、范围仅当前用户。
- **ColorOS 安装引导**：恢复走 shell 安装会话时会先被系统 `com.oplus.appdetail/.model.guide.ui.InstallGuideActivity`「安装增强防护」接管（提示来自未知来源 / 未验证应用，展示深度扫描或「未验证应用提醒」），约 30–50 秒后完成安装并回到应用详情；期间出现过应用安装器更新提示，已点取消，未更新系统应用。

### 9.2 已完成：Shizuku（2026-12-20 补充轮）

第一轮在明迹请求授权时被 Shizuku 的「adb 权限受限」拦截；同日补充轮在用户确认后临时开启 ColorOS 的开发者选项开关，完成 URLCheck 卸载与恢复：

- **前置开关**：ColorOS V17.0.0 中文界面隐藏该开关。无需改系统语言，只把 Settings 应用临时设为英文（`adb shell cmd locale set-app-locales com.android.settings --locales en-US`，重启 Settings），开发者选项底部即出现 “Disable system optimization”；打开时系统弹 “Proceed with caution”，选 “Turn on anyway”。授权完成后在英文界面把它关回 Off，再把 Settings 应用语言清空（`--locales ''`），界面恢复中文。
- **连接**：用 Shizuku 13.6.0.r1086 自带 ADB 命令（`<codePath>/lib/arm64/libshizuku.so`）启动，`shizuku_server` 以 shell 身份运行；明迹「设置 › 连接」选 Shizuku → 授权弹窗点「始终允许」→ 连接页显示「Shizuku 已就绪」，探针以 shell 运行。
- **卸载与恢复**：URLCheck 3.5 / versionCode 47 卸载成功，生成 1.2 MB 备份（`base.apk` SHA-256 `ddcb…` 与卸载前一致，`meta.json` versionCode 47、签名者 `93d7…`）；管理操作日志 16:52 记录「成功 / 仅当前用户 · shell · 清除数据」。恢复时 ColorOS 安装引导需手动点右上角「更多 → 开始深度扫描」，扫描完成后自动安装；16:55 包恢复为 3.5 / 47、签名 `820d0759`、可打开，备份目录清空；日志 16:53 记录「成功 / 仅当前用户 · shell」（时间为动作发起时刻）。
- **收尾**：停 Shizuku 服务与进程；明迹切回无线调试并重新开始监测；恢复官方 0.16.2（`firstInstallTime` 保持 2026-12-17 02:38:51）；系统语言始终为 `zh-Hans-CN`，默认输入法仍为 WeType，`adb_wifi_enabled=1`、`service.adb.tcp.port=0`。

### 9.3 预装应用仅当前用户卸载（`com.heytap.cloud`，OPPO 云服务 11.5.9 / versionCode 110509，有更新的系统预装）

- 开启「允许卸载预装应用」后点「仅为当前用户卸载」，结果 **权限被拒**，原始输出 `Failure [only root can delete system app for a particular user]`；包仍在，应用数据未变化（卸载前后打开云服务均显示 21 KB | 5 GB）。管理操作日志按 `权限被拒 / shell / 仅当前用户 / 保留数据` 记录。测后已关闭该开关。该厂商上此项非 root 不可执行，没有可恢复步骤可验。

### 9.4 本轮发现的问题（已修复，2026-12-20）

1. **卸载日志误标「保留数据」（已修复）**：原 `AppManagePanel.kt` 调用 `controller.manage(..., keepData = action != ManageAction.REMOVE_SYSTEM)`，自行安装应用卸载时传入 `keepData=true`，审计落库 `keep_data=1`，管理操作日志因此把成功的卸载显示成「仅当前用户 · shell · 保留数据」；而探针 `uninstall` 分支忽略 `keepData`（执行 `pm uninstall --user N`），确认框与详情页也写明清除数据。两轮均复现。现改为由 `Management.keepDataFor(action)` 统一推导（仅 `REMOVE` 为 true），`MonitorManageFlow` 的探针参数与审计行都取同一值；`ManageLogScreen` 也按动作推导显示，修复前的历史记录不再显示成「保留数据」。测试：`ManagementTest.onlyRemovingAPreinstalledAppForThisUserKeepsData`、`ManageFlowTest` 的 DISABLE / UNINSTALL / REMOVE 断言。
2. **仅为当前用户卸载的确认卡片与实际相反（已修复）**：原 `ImpactCard` 只在 `DISABLE` 时显示「保留应用数据」，`REMOVE` 时显示「清除该应用的数据」与「需重新安装；明迹的备份只含安装包，不含应用数据」，与同页说明「出厂安装包和应用数据都会保留，可在『应用 › 已卸载』恢复」矛盾。现由 `impactCopy(action)` 统一映射：`REMOVE` 显示「保留应用数据 / 可在『应用 › 已卸载』里恢复」（新串 `impact_recovery_restore`），`DISABLE`、`UNINSTALL`、`REMOVE_SYSTEM` 保持不变。测试：`AppManagePanelTest`。
3. **文档告知（已补）**：Shizuku 在 ColorOS V17.0.0 的授权前置条件与系统预装仅当前用户卸载的 root 限制已补入第 4 节，并在 9.2 / 9.3 记录实测。

### 9.5 修复后真机复验（2026-12-20）

用本次修复构建的 release 签名包（同证书、versionCode 41、targetSdk 36）覆盖安装官方 0.16.2，在 Android 17（OnePlus PKG110 / ColorOS V17.0.0，无线调试、shell）复验：

- **仅为当前用户卸载的确认框**：开启「允许卸载预装应用」后对云服务点「卸载」并取消，确认框影响卡片显示「仅当前用户 / 保留应用数据 / 可在「应用 › 已卸载」里恢复」，与正文一致；随后关闭该开关。
- **卸载与审计日志**：URLCheck 卸载确认框的影响卡片仍为「清除该应用的数据 / 需重新安装…」；卸载成功并生成 1.2 MB 备份，管理操作日志新记录显示「成功 · 仅当前用户 · shell · 清除数据」；历史 15:42 与 15:51 两条卸载记录也按动作显示「清除数据」，15:48 云服务「权限被拒」记录仍为「保留数据」。
- **恢复**：从「已卸载」点恢复，ColorOS 安装引导约 30 秒后自动完成；恢复后的记录显示「成功 · 仅当前用户 · shell」，包为 URLCheck 3.5 / 47、签名 `820d0759`、可打开，备份目录已清空。
- **收尾**：已恢复官方 0.16.2（`firstInstallTime` 保持 2026-12-17 02:38:51），默认输入法 WeType、KDE 输入法已禁用，`adb_wifi_enabled=1`、`service.adb.tcp.port=0`，Shizuku 未运行，首页无线调试「监测中」正常。

## 10. 私人 DNS 策略（域名记录，ADR 0007）

域名记录不得削弱 Android 的 DNS 隐私策略。上游 DNS 与策略检查以 Android 当前默认网络（`ConnectivityManager.activeNetwork`）为准，并监听默认网络切换、能力与 `LinkProperties` 变化；系统给不出默认网络时才在可用候选中按 validated → Wi‑Fi → 系统顺序兜底，多个可用候选的隐私状态不一致（有的要求加密、有的允许明文）时视为无法确认，暂停记录。对所选网络同时检查 `LinkProperties.isPrivateDnsActive()` 与 `LinkProperties.privateDnsServerName`：

- `isPrivateDnsActive() == true` 表示私人 DNS 正在使用，包含自动（opportunistic）模式已启用；此时撤下 DNS-only VPN，由 Android 系统解析。
- `privateDnsServerName != null` 表示配置了严格模式服务商；即使当前网络报告私人 DNS 尚未生效，也暂停记录，不能降级到 UDP/TCP 53。
- 两项均不成立时，才允许按原逻辑向所选网络 DNS 服务器转发明文查询。
- 先确定网络（默认网络优先；无默认网络时才按兜底顺序，且候选隐私状态冲突时直接暂停），再检查该网络的 DNS 策略；不能因默认网络要求加密而改用隐私要求较低的备用网络。默认网络没有给出 DNS 服务器时显示等待网络。
- 前台服务在暂停时保持运行，撤下的是 DNS VPN 隧道；策略解除后自动重新建立隧道。通知栏和设置页显示暂停或等待网络状态。
- 应用内部 DoH 等加密 DNS 仍不可见。

纯 JVM 测试覆盖默认网络优先、无默认网络时的兜底顺序、候选隐私状态冲突暂停与策略判定（`DomainUpstreamTest`）、自动恢复判定（`DomainResumeTest`）、通知文案状态（`DomainNoticeStateTest`）与设置页说明优先级（`DomainRecordingNoteTest`）。

> 提交号说明：2026-12-21 仓库历史重写后，下方真机记录中的旧提交号对应现 `main`：`bf77d03` → `57f57d1`，`460020c` → `d812495`；旧号已不在 `main` 上。2026-12-21 本轮把上游选择改为默认网络优先、冲突暂停后，下面关于「首选 Wi‑Fi / 混合网络」的记录针对旧规则，新规则的真机矩阵见第 10 节末尾待验证项。

2026-12-20 在 Android 17（OnePlus PKG110 / ColorOS V17.0.0，USB shell，Wi‑Fi + 5G 移动网络）用 `bf77d03` 构建的 release 签名包（同证书、versionCode 41、targetSdk 36）覆盖安装官方 0.16.2 走查，结果如下；测后已恢复官方 0.16.2 与原来的 `private_dns_mode`（未设置）并关闭域名记录。
2026-12-21 凌晨又以同证书的 `460020c` release 包覆盖安装补测暂停标题、`refresh()` 重读与通知按钮；测后已恢复官方 0.16.2（`base.apk` 6,015,033 字节，SHA-256 与备份一致）与未设置的私人 DNS（`private_dns_mode`/`specifier` 均为 `null`），确认无 `tun0`、无明迹服务与通知后把应用进程停止并回到桌面。
同日随后再次临时安装 `460020c`，把当前 Wi‑Fi 的 IP 设置临时改为静态（保持本机 IP 与网关，DNS 指向公共 DoT 服务器 `223.5.5.5`），构造出自动模式机会式 DoT 已启用状态，验证了自动已启用与混合网络不回退；测后已把 Wi‑Fi 改回 DHCP（`DnsAddresses` 恢复为网关与原 DNS）、恢复私人 DNS 未设置与官方 0.16.2（`base.apk` SHA-256 与备份一致），并确认无 `tun0`、无明迹服务与通知、进程已停止并回到桌面。

2026-12-21 凌晨用 `460020c` release 包完成真机 DNS 抓包：电脑临时作为手机 Wi‑Fi 的 DNS 服务器（UDP/TCP 53 转发并记录查询）与 TCP 853 原始 TLS 透传端点，手机当前 Wi‑Fi 的静态 DNS 指向电脑。控制变量结果：

- **Private DNS 关闭（对照组）**：`tun0` 存在，`ping capoff2-*.example.com` 触发的受控查询出现在 UDP 53 抓包日志；`www.aliyun.com` 正常解析。抓包前一轮 Off 路径同样捕获了受控域名 `capoff-005951.example.com`。
- **Automatic 已启用**：链路 `UsePrivateDns=true`、`ValidatedPrivateDnsAddresses` 指向电脑、无 `PrivateDnsServerName`；`tun0` 撤下、通知为「域名记录已暂停」。测试 `capauto2-011707.example.com` 与 `www.aliyun.com` 时，UDP/TCP 53 日志中没有该受控域名（测试窗口内无任何 53 查询），电脑 853 端点收到系统 DoT 连接并转发成功（连接关闭时 `client_to_upstream=909`、`upstream_to_client=3098` 字节），`www.aliyun.com` 正常解析。
- **Strict（`dns.alidns.com`）**：从 Off 运行中切到严格后 4 秒内 `tun0` 撤下、通知切为「域名记录已暂停」，链路 `ValidatedPrivateDnsAddresses` 为阿里 DNS。切换瞬间抓包只出现 3 条系统解析 `dns.alidns.com` 的 bootstrap 查询（qtype 28/28/1），随后 `capstrict-011630.example.com` 与 `www.aliyun.com` 的测试窗口内 UDP/TCP 53 记录为 0，系统严格解析正常。
- **策略解除**：切回 Off 后 `tun0` 重建、通知恢复「正在记录域名」，受控域名 `capoff2-011645.example.com` 再次出现在 UDP 53 日志，证明暂停切换并非抓包漏记或路径失效。

说明：电脑端点只能看到发往该端的明文查询与 DoT 连接；系统切换时的 bootstrap/验证查询属于 Android 自身解析行为，已单独列出，不计为明迹发送。完整抓包原始记录（含受控域名与其他应用查询）只保存在本地验收归档，不随公开仓库发布。

同日 01:35—01:38 又用 PC 移动热点 + Windows `pktmon` 在 PC 网卡侧做本机原始抓包复核（Wireshark 4.0.8 的 tshark 分析，802.11 帧转换为 Ethernet 后 68,313 帧、184.9 秒；原始 pcap 只保存在本地验收归档，不随公开仓库发布）：

- **Off 对照**：`capoff3-013617.example.com` 于 `01:36:17.660` 出现在手机到 `180.76.76.76:53` 与 `223.5.5.5:53` 的 UDP 53 查询中，并收到响应；该窗口手机无 TCP 853。
- **Strict**：`capstrict3-013637.example.com` 全抓包 0 帧；测试窗口内手机 UDP/TCP 53 查询为 0；手机到 `223.5.5.5:853`、`223.6.6.6:853` 出现 TCP/TLS 流量。切换后 `01:36:29.399`—`29.658` 的 8 个 `dns.alidns.com` 明文帧属于 Android 系统 bootstrap（发往旧 VPN DNS `10.215.173.2` 的帧出现在 Wi‑Fi 上，表明 `tun0` 已撤下；`180.76.76.76` 的直连查询同属系统解析器），不是明迹转发的应用查询。
- **Automatic**：自动未激活阶段（约 `01:36:48`—`01:38:10`）仍按 Off 记录，出现多应用明文查询；约 `01:38:10` 静态 DNS 生效后 `01:38:10.691` 起出现到 `223.5.5.5:853` 的 TLS。验证完成前过渡至 `01:38:11.402` 的最后几条明文查询含 `traffic-monitor-cn.allawntech.com`、`mtalk.google.com`、`dns.weixin.qq.com.cn`（发往已撤下 TUN 的旧 VPN DNS 或直连网络 DNS）；`01:38:11.402`—`01:38:39.228` 手机 UDP/TCP 53 查询为 0，`capauto3-013830.example.com` 全抓包 0 帧，`www.aliyun.com` 经系统 DoT 正常解析。此约 0.7 秒过渡期明文属于 Android 系统解析器在机会式 DoT 验证完成前的兜底/残留重试，并非明迹转发副本；公开文档保留此说明，完整时间线与包样本见本地归档。

- [x] **Private DNS 关闭**：开关打开并同意 VPN 授权后出现 `tun0`，`DomainVpnService` 前台通知文案为「开启期间持续记录 DNS 查询…」，`www.baidu.com` 经 VPN DNS 正常解析（说明查询经明迹 DNS VPN 转发）。
- [x] **Private DNS 自动且未启用加密**：这台 Wi‑Fi 上自动模式未激活加密（链路未报告加密解析），`tun0` 保持、通知保持记录中，符合「按系统回退策略允许明文」。
- [x] **Private DNS 自动且已启用加密**：2026-12-21 用 `460020c` 构造验证：在当前 Wi‑Fi 把 IP 设置临时改为静态（DNS `223.5.5.5`），自动模式机会式 DoT 生效，链路报告 `UsePrivateDns=true`、`ValidatedPrivateDnsAddresses=[223.5.5.5]`、`PrivateDnsServerName` 为空，系统解析正常；打开域名记录后前台服务 2004 保留、通知与设置卡片显示暂停、`tun0` 始终不存在。关闭 Wi‑Fi 只留移动网络（自动模式在该网络未激活加密）后自动恢复记录（`tun0` 出现、通知恢复「正在记录域名」）；重新启用 Wi‑Fi 后约 2 秒内再次暂停并撤下 `tun0`。改回 DHCP 后链路不再报告 `UsePrivateDns`；在设置页停留约 5 秒仍保持暂停，切回明迹后由 `refresh()` 重读系统状态并恢复记录（`tun0` 重建、通知恢复运行文案）。
- [x] **Private DNS 严格模式且服务商可用**（`dns.alidns.com`）：约 2 秒内撤下 `tun0`，`DomainVpnService` 仍为前台服务、通知与设置卡片显示暂停文案；链路 `ValidatedPrivateDnsAddresses` 为阿里 DNS，系统解析正常，Mingji 未回退明文。
- [x] **Private DNS 严格模式且服务商不可用**（`nonexistent.invalid`）：`tun0` 始终不存在、保持暂停；系统对新域名解析失败（`www.wikipedia.org`、`www.qq.com` 均 unknown host），Mingji 没有尝试降级；缓存的旧域名仍由 netd 缓存返回。
- [x] **运行中切换**：严格（`dns.alidns.com`）→ 关闭，未操作应用，约 2 秒内同一前台服务自动重建 `tun0`、通知恢复「开启期间持续记录 DNS 查询…」；关闭 → 严格时 `tun0` 与通知状态同样在约 2 秒内切换。
- [x] **Wi‑Fi／移动网络切换**（旧规则，按 validated/Wi‑Fi 优先级）：2026-12-21 用自动模式构造出混合网络：首选 Wi‑Fi 已验证且机会式 DoT 已启用（`UsePrivateDns=true`、`ValidatedPrivateDnsAddresses=[223.5.5.5]`），次选移动网络 `rmnet` 未启用加密（可明文解析）同时在线；明迹保持暂停且不建立 `tun0`，没有回退到移动网络的明文 DNS。关闭 Wi‑Fi 仅剩移动网络时恢复记录，重新启用 Wi‑Fi 后约 2 秒内暂停并撤下 `tun0`。严格模式仍为全局设置，两个网络都加密。
- [x] **暂停期间状态与退出**：暂停时通知与设置卡片均显示暂停原因；2026-12-20 在设置页关闭开关后 `DomainVpnService`、通知 2004 与 `tun0` 全部退出。2026-12-21 用 `460020c` 在展开的 ColorOS 通知栏实际点按「停止记录」：`DomainVpnService`、通知 2004 与 `tun0` 全部退出，设置页开关回到关闭。
- [x] **策略解除后自动恢复**：见运行中切换。2026-12-21 用 `460020c` 复测 `refresh()` 重读路径：暂停状态回到应用时向系统重读各网络的 capabilities 与 `LinkProperties`（不重启前台服务，标题保持「域名记录已暂停」，轮询期间无运行文案闪现）；解除严格模式后约 0.7 秒内自动重建 `tun0` 并恢复记录；记录期间把应用加入监测白名单后 VPN 网络由 171 重建为 172、`tun0` 保持、通知保持「正在记录域名」，移出后恢复。
- [x] **默认网络选择与冲突暂停（新规则，2026-12-21 起）**：2026-12-21 晚在 ColorOS Android 17（OnePlus PKG110，`d2f1709` 本地 release 签名包，同证书、versionCode 41）复验：（1）自动模式 + Wi‑Fi 静态 DNS `223.5.5.5` 使 `UsePrivateDns=true`（`ValidatedPrivateDnsAddresses=[223.5.5.5]`），移动网络 `rmnet_data2` 同时在线且无 `UsePrivateDns`；系统默认网络为加密 Wi‑Fi 时 `tun0` 不存在、通知保持「域名记录已暂停」，没有回落到移动网络明文 DNS。（2）后台（桌面）下 `cmd wifi set-wifi-enabled disabled` 把默认网络切到移动网络后，系统判定明文后约 1 秒内自动重建 `tun0` 并恢复「正在记录域名」；重新启用 Wi‑Fi，机会式 DoT 生效（约 0.3 秒后链路报告 `UsePrivateDns=true`）后约 0.3 秒内暂停并撤下 `tun0`；桌面后台连续 10 轮开关 Wi‑Fi 切换全部自动恢复/暂停，无卡在暂停态。真机测试发现后台 Wi‑Fi 关闭时偶发网络回调缺失/滞后（默认网络已切到明文移动网络，通知仍停在暂停，切回应用才恢复）；`d2f1709` 在已有网络回调之外每 1 秒重读当前非 VPN 网络并应用策略（`refreshNow` 改用 `refreshCurrentNetworksLocked`），修复后上述 10 轮全部通过。（3）默认 Wi‑Fi 加密时未建立 `tun0`，未向移动网络明文上游回退。反向「Wi‑Fi 明文 + 移动网络加密」无法用本机全局私人 DNS 设置构造；分别验证了严格模式（`dns.alidns.com`）下默认网络为 Wi‑Fi 或关 Wi‑Fi 切到移动网络时均暂停且无 `tun0`，以及自动模式混合网络场景；严格模式/自动模式切换的默认网络选择逻辑由 `DomainUpstreamTest`（18 例）覆盖。（4）网络切换与策略变化会经 `closeTunnel()` 关闭旧 TUN、清空在途 TCP 端点并递增转发代次，使旧上游快照不再写回，相关逻辑由现有单测覆盖；本轮未再抓包验证在途请求。私人 DNS 及无线调试设置测后已还原（`private_dns_mode=off`、`private_dns_specifier` 清空、`adb_wifi_enabled=0`），Wi‑Fi 静态 DNS 已恢复原值。
- [x] **最新提交冷启动暂停通知复测**：2026-12-21 晚在 ColorOS Android 17（OnePlus PKG110，`d2f1709` release 包）：设置严格模式 `dns.alidns.com` 后，在域名记录关闭状态下开启记录，并每约 0.16 秒采样 `dumpsys notification --noredact` 的明迹通知标题；服务出现前 2 次采样为空，从首次出现通知起的 58 次采样始终为「域名记录已暂停」，未出现运行文案，`tun0` 始终不存在（`inet` 0）。
- [x] **真机 DNS 抓包**：2026-12-21 用 `460020c` release 包、两轮抓包交叉确认。电脑 DNS/DoT 端点抓包：Off 下受控查询经 UDP 53 捕获；Automatic 已启用时系统经 853 DoT 透传且 53 无受控域名查询；Strict（`dns.alidns.com`）暂停窗口内 53 记录为 0；切回 Off 后受控查询再次出现在 UDP 53。PC 移动热点 + `pktmon` 原始网卡侧抓包：Off 捕获 `capoff3` UDP 53；Strict 与 Automatic 激活后受控测试域名 UDP/TCP 53 均为 0，并直接观察到手机到 853 的 DoT/TLS；策略生效后明迹没有发出 UDP/TCP 53 明文载荷。切换后约 0.7 秒过渡期内 Android 系统解析器自身的 bootstrap/旧 VPN DNS 残留重试明文（Strict 仅 `dns.alidns.com`，Automatic 3 个普通域名的直连查询）已在第 10 节单独列出并说明不是明迹转发。




## 11. 0.17.2 产品与架构评审改动真机走查（2026-12-24）

2026-12-24 在 Android 17（API 37，OnePlus PKG110 / ColorOS V17.0.0，无线调试 `192.168.18.240:43229`）上对本轮改动（基于 `e8016be` 未提交工作区，版本仍为 0.17.2 / versionCode 44，用与线上相同的 `jiumi` 发布证书本地签名 `app-release-signed.apk`）执行 `adb install -r` 覆盖安装，数据保留，走查结果如下。测后已停回「未在监测」，并用官方 `mingji-0.17.2.apk`（SHA-256 `c5503feba330b0048d4ede5d1bde103885937ddf304bd1ca08cfd14c64355268`）再执行 `adb install -r` 还原；官方包启动时按既有降级保护提示「旧记录已保留」，把测试构建写的 v16 数据库另存为 `mingji.db.kept-v16` 并新建记录，应用正常打开，未改动旧库。

同日又用同一测试包做了一次补测，补测后同样停止监测、删除测试导出文件，并重新安装官方 `mingji-0.17.2.apk`（同一 SHA-256）还原；结果并入下面各条与新增的升级路径一条。

- [x] **协议 39→41 升级路径（官方 0.17.2 监测中覆盖安装）**：先在官方 0.17.2（探针协议 39）上开始监测并确认运行（探针 pid 5288、首页「监测中」）；保持监测直接 `adb install -r` 本轮同签名测试包。安装后旧探针以 `monitor exit code=0 reason=APK changed or removed` 退出，supervisor 随即重启新探针 pid 7372；打开 App 仍显示「监测中 / 本次会话无中断，监测运行中」与新能力摘要「6 项正常 · 2 项未启用 · 1 项不可用」，随后导出摘要的 `diagnostics/monitor-summary.txt` 记录 `probe_protocol: 41`，无需手动停止再开始。测后检查该次 spool（`events-1002084.jsonl`）共 146 行 = 1 行段头 + 145 行 `enc` 密文 + 0 行明文 `kind`。

- [x] **数据库 v15→v16 迁移与 `daily_agg` 回填**：覆盖安装后启动，首页直接打开、未崩溃；未开始监测时出现「更早趋势（按天汇总）」卡片，列出 2026-12-23 访问 4,167 次、12-22 5,546 次、12-21 130 次、12-20 49 次、12-19 5 次，并注明另有 3 天未列出，说明 `onUpgrade` 建表与历史回填生效、`Report.earlier` 能读出本机日界聚合。
- [x] **数据库 v16→v17 迁移、`daily_agg` 系统历史列回填与更早趋势卡监测口径（2026-12-25）**：在官方 0.17.5（versionCode 47，v16 库）上用与线上相同的 `jiumi` 证书本地签名的测试包（提交 `770b891`，发布构建，签名证书 SHA-256 `45e78766…d25a8`）`adb install -r` 覆盖安装，数据保留；冷启动直接打开、未崩溃（logcat 无 `FATAL`/`AndroidRuntime`）。首页「更早趋势（按天汇总）」卡文案变为「按天汇总监测期间观测到的访问次数，来自明迹记录，不含系统历史补入的记录，也不是系统计数……」，列出 2026-12-24 访问 858 次、12-23 0 次、12-22 0 次、12-21 0 次、12-20 0 次，底部注明另有 2 天未列出；随后完整归档导出的 `raw/daily_counts.csv` 表头为 `day,uid,package,category,count,denied,background,last_time,system_count,system_background`，按天合计为 12-24 `count` 866 / `system_count` 8（差 858）、12-23 8/8（0）、12-22 3/3（0）、12-21 130/130（0）、12-20 49/49（`system_background` 5，差 0）、12-19 5/5（0）、12-18 12/12（0），与卡片逐日一致。说明 `onUpgrade` 的 `ALTER TABLE` 加列与从现存 `source='system'` 访问行回填生效，趋势卡改读 `count − system_count`。
- [x] **按天观测覆盖 `day_coverage` 与导出 `raw/day_coverage.csv`（2026-12-25）**：在同一测试包上点「开始监测」运行约 1 分 51 秒（探针 `mingji_probe` 在运行，首页「监测中 0:01:41」「应用 2 个 · 访问 2 次」，`raw/calls.csv` 104 KB 说明调用追踪档位在采样），停止后强制结束 App 进程再启动，让每小时的「先汇总、再裁剪」在既有会话（跨 12-24 深夜与 12-25 凌晨）上重跑；完整归档 ZIP 含 `raw/day_coverage.csv`（表头 `day,covered_ms,calls_ms,bytes_ms,trace_gaps,proc_gaps,lost_events,computed_at`），两行：`2026-12-25` `covered_ms` 6,500,059、`calls_ms` = `bytes_ms` 4,240,352、`trace_gaps` 0、`proc_gaps` 0、`lost_events` 0；`2026-12-24` `covered_ms` 2,074,008、`calls_ms` = `bytes_ms` 1,610,903、`lost_events` 2,239，`computed_at` 均为 `2026-12-25T03:13:34+08:00`。与同包 `sessions.csv` 和 `raw/monitor_events.csv` 核对：12-25 覆盖 = 当天 5 个会话（约 95.9 分钟）加 12-24 23:57:42 跨零点会话零点后的 12 分 29 秒，合计约 108.3 分钟，且包含重启前 03:11–03:13 的会话（`computedAt` 为重启后，说明 30 天边界之后的日期每次重算）；`calls_ms`/`bytes_ms` 等于各 `full` 档位时段之和（12-24：22:34:06–22:49:31、23:14:10–23:23:18、23:57:42–24:00:00，约 1,611 秒；12-25：零点至 00:12:29、00:20:13–00:32:31、01:47:11–02:28:41、02:34:52–02:39:16，约 4,241 秒），`saver` 时段不计；`lost_events` 2,239 = 会话 1、2 的 1,035 + 1,204。`diagnostics/monitor.txt` 无「daily coverage not summarised」；`summary.md` 与 `README.txt` 均含 `daily_counts`（`count − system_count` 为监测所见）与 `day_coverage`（缺口只有次数）两段说明。测后已停回「未在监测」，删除设备上的导出 ZIP 与界面转储，并 `adb install -r` 官方 `mingji-0.17.5.apk`（6,528,643 字节，SHA-256 `477d686cfeaba3fe7643ac88bd445c41623b76f2625fcba7201294e727d23f91`）还原：官方包按既有降级保护提示「此版本明迹无法直接读取较新版本留下的记录……文件名 mingji.db.kept-v17」，新建记录并正常打开。
- [x] **项 1 能力自检**：从「未在监测」点「开始监测」后弹出「本机能看见什么」面板：正常 6 项（访问记录（AppOps 通知）、使用中状态、系统历史访问记录、系统访问计数、网络连接记录、进程启动），未启用 2 项（系统调用跟踪、域名记录），不可用 1 项（逐连接流量 / 逐包数据源）；点「知道了」关闭后，首页监测卡摘要行显示「本机能看见什么：6 项正常 · 2 项未启用 · 1 项不可用」。该机 `perfetto --query` 无 `android.network_packets`，逐包数据源如实标为不可用；域名记录与调用跟踪当时为关闭状态，如实标为未启用。
- [x] **项 4 事件缓冲加密（协议 41，端到端）**：开始监测后探针以 shell 身份运行，`config.json` 含探针持有的 `spoolKey`；运行期间以 shell 读 `/data/local/tmp/com.libai4hao.mingji/events-1001806.jsonl` 共 58 行，其中 1 行段头 `{"spool":1,"key":"…"}`、57 行 `enc` 密文行、0 行含明文 `kind`。同期 App 侧正常解密入库：首页监测卡显示「应用 3 个 · 访问 3 次 · 内存 52 MB」，时间轴显示 01:48 起 3 次访问；`probe.log` 记录 `monitor started pid=18477 context=u:r:shell:s0` 与 `call tracing off, packet trace off`。
- [x] **项 5 可分享导出（入口与实际导出）**：设置 › 日志 › 导出日志页的「导出方式」列出「完整归档」（包含全部记录、域名、地址与诊断日志）与「可分享」（隐去域名、地址、配对日志、原始诊断日志与手机返回原文）两种选项及说明。补测实际选择「可分享」导出，经 ColorOS 文件选择器保存为 `mingji-<时间>-session-share.zip`（8,353 字节）；解包核对：顶层 `README.txt`、`summary.md`、`timeline.csv`、`sessions.csv`、`raw/*.csv`（含 `daily_counts.csv`、`dns.csv`、`connections.csv`、`user_actions.csv` 等）与 `diagnostics/{pairing-state,monitor-summary}.txt`；`README.txt` 首行写明「可分享版本：已隐去域名、地址、配对日志、原始诊断日志与手机返回原文」；`raw/dns.csv`、`raw/connections.csv` 只有表头没有数据行；诊断文件只有摘要字段（含 `probe_protocol: 41`），不含手机返回原文。2026-12-24 发布官方 0.17.3 后补做完整归档实际导出：在设置 › 日志 › 导出日志选择「全部记录」+「完整归档」，经 ColorOS 文件选择器保存 `mingji-20261224-0253-all.zip`（16,644 字节）到内部存储根目录；解包核对顶层 `README.txt`、`summary.md`、`timeline.csv`、`sessions.csv`、`raw/*.csv`（含 `daily_counts.csv`、`dns.csv`、`connections.csv`、`user_actions.csv` 等）与 `diagnostics/{monitor.txt,pairing.log}`；与可分享版相比保留完整 `diagnostics/pairing.log`（54,218 字节）和 `diagnostics/monitor.txt`（含 `Mingji 0.17.3 (45), monitor protocol 41`、OnePlus PKG110 / Android 17 等原始诊断与错误），`README.txt` 无「可分享版本」声明且文件名带 `-all`；当前记录在重装后未开启监测，故 `raw/dns.csv` 与 `raw/connections.csv` 只有表头，属无记录而非隐去。测后已删除该导出文件。
- [x] **官方 0.17.3 事件缓冲加密回归（0.17.4 已复验）**：2026-12-24 傍晚在官方 0.17.3（45，Android 17 / PKG110）上点「开始监测」后，`adb logcat` 持续出现 `MingjiSync: monitor event not read` → `Keystore operation failed` → `KeyStoreException: -78 (INCOMPATIBLE_MGF_DIGEST)`，首页「本次」一直为 0:00:01、停止后显示「上次 12月24日 17:56，实际监测 0 分钟」，新事件全部按丢失计，`处理之后` 一直「暂无监测覆盖」。原因：`SpoolCrypto` 的 OAEP 指定了 MGF1-SHA-256，而 Android Keystore 生成的密钥默认只授权 MGF1-SHA-1，Android 15+ 会直接以 `INCOMPATIBLE_MGF_DIGEST` 拒绝解密。已把包装/解包改回 MGF1-SHA-1（与 Keystore 默认一致，兼容 Android 11–17），并在 `SpoolCryptoTest` 增加按 MGF1-SHA-1 解包的回归用例。2026-12-24 晚用 `release.yml` 发布正式 `v0.17.4`（提交 `9497ce2`，versionName 0.17.4 / versionCode 46，APK SHA-256 `27661224d09cf28f5d341ea1c4de975f3f1ceb3d6e84db867e11748fb1434fad`），GitHub Release 资产 `release.json` 与 `release.json.sig` 用内置公钥验签通过，`publish-release.yml` 同步 `release-assets` 分支与 `docs/release.json` / `.sig`。在该机上 `adb install -r` 覆盖官方 0.17.3 成功（数据保留，版本 0.17.4）；开始监测后首页计时 0:00:04→0:00:36 正常增长，`logcat` 仅启动时出现一次旧 0.17.3 密文段的 `IllegalBlockSizeException` / `KeystoreOperation finish -1000`（旧段按丢失计），之后无 `INCOMPATIBLE_MGF_DIGEST` 或 `monitor event not read`；打开相机后首页显示「应用 1 个 · 访问 1 次」「总计 1 次」，停止后显示「总计 13 次」「实际监测 2 分钟」，新段正常解密入库；在「设置 › 关于 › 检查更新」显示「已是最新版本」。测后已停止监测。
- [x] **应用 tab 搜索框整栏点击聚焦与输入法唤起（0.17.5）**：2026-12-24 在 OnePlus PKG110（Android 17 / ColorOS）官方 0.17.4 上发现应用 tab 搜索框只有中间文字区域可聚焦，点击左侧放大镜图标或搜索栏边缘留白时 `EditText focused=false`、`mInputShown=false`，输入法不弹出；根因是共享 `SearchField` 只有 `BasicTextField` 接收点击，外围 `Surface` 与图标没有点击处理。修复提交 `6670cde` 给整个搜索栏加 `clickable`，点击时请求焦点并调用 `SoftwareKeyboardController.show()`，覆盖应用 tab、监测排除页与网络管理页的搜索框。修复前点击 `(110,480)` 不聚焦；本地同签名测试包与随后官方 `v0.17.5`（提交 `15e59a2`，versionCode 47）覆盖安装后，同坐标点击均 `EditText focused=true`、`mInputShown=true`；官方包输入 `edge` 可筛选出应用商店的 Edge，`设置 › 关于 › 检查更新` 显示「已是最新版本」。`release.yml` run `51583385600` success，APK `mingji-0.17.5.apk`（6,528,643 字节，SHA-256 `477d686cfeaba3fe7643ac88bd445c41623b76f2625fcba7201294e727d23f91`），`release.json` / `release.json.sig` 用内置公钥验签通过；`publish-release.yml` run `51586233501` success，`release-assets` 分支与 `docs/release.json` / `.sig` 同步（提交 `c3b59fa`）。全量单测、`detekt`、`lintRelease`（0 error / 59 warning / 3 hint）、`assembleDebug` / `assembleRelease` 与 `check_repository.py` 通过；`15e59a2` 的两次 CI（`51583344833`、`51583334364`）success，日志无 Node.js 20 警告。
- [ ] **项 2「处理之后」、项 3a「符合预期」、项 3b「更新后变化」UI**：2026-12-24 傍晚已在官方 0.17.3 真机走查 3a 完整路径：从「后台敏感行为」关注项列表（日历）和应用详情（相册）都能打开说明为「仍会照常记录，只是不再提醒」的「标记为符合预期」确认框；确认后该应用退出主列表，首页显示「另有 1 项已标记为符合预期，只降低提醒，记录照常保留」，关注数 21→20；列表底部出现「已标记为符合预期（1 项）」、取消标记按钮，取消确认后回到主列表且计数恢复 21；应用详情关注区显示「已标记为符合预期 / 取消标记」。2 的界面路径：在「我改过的」与夸克应用详情都看到「处理之后」区块；对天气、夸克执行「限制后台活动」，回读变为「待机分组：受限」，「我改过的」显示「待机分组已限制 / 恢复」，恢复天气后待机分组回到 30、条目消失（夸克测后用 adb 恢复为 40）；但因上面的事件解密故障，卡片只显示「处理之后暂无监测覆盖，暂不下结论」「处理前 0 次 · 处理之后 0 次」，无法验证覆盖足够后的结论。另在 ColorOS Android 17 上以 shell 身份执行权限/AppOps 关闭（天气通知、夸克剪贴板、我的一加通知）均回读失败并显示「关闭失败，仍允许访问」，adb 复现 `appops set` 被 `MANAGE_APP_OPS_MODES` 拒绝、`pm revoke` 被 `REVOKE_RUNTIME_PERMISSIONS` 拒绝，故真机上当前可成功的限制只有待机分组/强行停止这类系统命令；权限/AppOps 路径需 Shizuku/Root 或更宽松的 shell 权限。3b「更新后变化」尚未构造应用更新。0.17.4 已复验事件正常解密入库（见上条），但 2 的覆盖达标结论与 3b 仍待补测：需创建有非零基线记录的限制并保持监测 24 小时确认结论，再升级一个应用确认「更新后变化」条目与导出。
- [x] **项 6 带签名清单的更新检查（官方 0.17.3 发布后）**：2026-12-24 用 `release.yml` 发布正式 `v0.17.3`（提交 `c6cec07`，versionName 0.17.3 / versionCode 45，APK SHA-256 `de3a97b3dd93ad5ee5a34163b2a9acd59e407f94cd3507ffba91e9f70fd3113b`），GitHub Release 资产含 `release.json` 与 `release.json.sig`（key id `mingji-2026-12`），`verify-manifest` 用内置 `manifest_keys.json` 验签通过；`publish-release.yml` 同步 `release-assets` 分支的 `mingji.apk` / `release.json` / `release.json.sig` 并更新 `docs/release.json` 与 `.sig`。在该机官方 0.17.2 上 `adb install -r` 官方 `mingji-0.17.3.apk` 成功（数据保留，版本 0.17.3），进入「设置 › 关于 › 检查更新」，约 25 秒后显示「已是最新版本」（GitHub 清单路径验签通过并正确比较版本），未出现验签失败或来源被跳过的提示。同日从 jsDelivr CDN 取回 `release-assets` 镜像的 `release.json`（7726 字节，version 0.17.3 / versionCode 45 / 同 SHA-256）与 `release.json.sig`（131 字节），用 `verify-manifest` 与内置公钥验签通过；当前 `mirrors.json` 未把 jsDelivr 配为清单来源，应用实际走 GitHub 清单。应用侧镜像清单路径（`direct` 条目配置 `manifest`）与签名缺失/不匹配时整份跳过仍由 `ManifestSignatureTest`（8 例）、`UpdateFlowTest` 与 `check_repository.py` 覆盖。

### 0.17.6 性能复核后续提交（2026-12-29，仅桌面验证）

基于 `3078481` 之后的性能复核处理与一致性修正（lint、detekt、四模块单测、`assembleDebug`/`assembleRelease` 与 `MINGJI_BENCH=1` 合成基准均在桌面 JVM/模拟器通过）尚未上真机，以下未验证项保持 `[ ]`：

- [x] **0.17.6 性能复核后续提交真机复测**（2026-12-30 OnePlus PKG110 / Android 17，隔离测试包 `com.libai4hao.mingji.measure` 基于 `314cd05` + 24 个未提交改动测得：冷启动首屏 60–75 ms，30 天全量明细 476 ms，30 天冷摘要 1,433–2,222 ms，后台建满小时缓存 7.65–7.68 s，重启后首次 30 天摘要 714 ms，同进程热摘要 30 天 184–268 ms / 7 天 91–141 ms，后台重建期间 7 天 121 ms / 30 天 1,129 ms 无 ANR，应用详情 105 ms，PSS 112.7–114.2→125.5–125.7 MB；v21→v22 真机迁移通过；注入小时重建失败复现了同步重建未捕获导致的进程崩溃，已在本轮修复；未覆盖：真实 30 天数据首次摘要、SQLite 事务/日志模式下并发写阻塞压测、解码小时缓存 `hourSummaryCacheBudget=20000` 调参、固定窗口末尾不足一分钟流量与系统 `NetworkStats` 逐窗对账）：
### 2026-12-30 复核修正三：小时重建移出写事务（仅桌面验证，无新增真机项）

`rebuildHourSummary` 改为事务外计算、短写事务校验 `hour_dirty.seq` 后才落库，计算期间再被写入则保留脏标记；数据库升到 v22（v19–v21 旧库加 `hour_dirty.seq`）。补 `HourSummaryTest` 覆盖计算期间写入不阻塞、计算被推翻时保留脏标记与旧缓存、随后重建与全量一致。桌面 JVM 四模块单测、detekt、lint 与契约检查通过；2026-12-30 已在 OnePlus PKG110 隔离包真机完成 v21→v22 迁移（`user_version` 21→22、`hour_dirty` 加 `seq` 并保留脏行，切 30 天摘要无崩溃，最终 712 built / 473 非空 / 2,365 行、`hour_dirty=0`）；后台写阻塞并发压测仍待补测。

### 2026-12-30 复核修正二：范围切换先展示后同步（仅桌面验证，无新增真机项）

`setRange`/`selectSession` 改为先本地重建再后台刷新，无变化刷新复用存储数据修订号跳过重建；连续点击合并；范围控件超过 300 ms 显示细进度条；补范围规则、无变化刷新与点击合并单测。桌面 JVM 四模块单测、detekt、lint 与契约检查通过；未触碰真机。待真机测量项：

- [x] **切换范围与冷启动耗时**：2026-12-30 在 OnePlus PKG110 / Android 17 上以 `975c853` 同签名 release 包覆盖安装（保留数据，71,343 次访问）实测：三次冷启动 `TotalTime` 271/191/167 ms、`controller built in` 71/8/10 ms、`first report available in` 884/612/577 ms；范围切换 `range switch lock=0ms rebuild=…ms`：本次 510 ms、今天 135 ms、7 天 637 ms、30 天 634 ms；应用详情 `app detail built in 7ms`。等锁均为 0，瓶颈在重建报告而非锁，暂不拆锁；`PRAGMA journal_mode` 三次均为 `truncate`（该机默认未启用 WAL），显式 WAL 对比测量待做。

### 2026-12-30 复核修正（仅桌面验证，无新增真机项）

修正实时连接窗口缓存（缓存键改为起始时刻，并记录读取时是否覆盖库内最新连接）、解码小时缓存优先淘汰本次请求范围之外的小时、拒绝嵌套 `writeBatch` 且不扰动外层批次、探针调用筛选改为接口→方法两级查找；补连接缓存实时窗口、小时缓存淘汰与嵌套写批单测。桌面 JVM 目标单测通过；未触碰真机，上述 2026-12-29 真机复测项保持不变。

### 2026-12-30 架构收尾（仅桌面验证，无新增真机项）

拆出 `HourSummaryCache.kt`（解码行缓存 + `HourDirtyBatch`）、统一 `writeBatch(db) { ... }` 写批事务入口、报告两路径统一 `AppFacts` + `assemble()`、连接会话按修订号缓存，并补 `writeBatch` 失败回滚、连接缓存与 30 天流式基准；`MonitorController` 按 `ARCHITECTURE.md` §8 组合根方针暂不再拆。桌面验证：四模块单测、detekt、lint、`assembleDebug`/`assembleRelease`、`check_repository.py` 与 `MINGJI_BENCH=1` 合成基准通过；上述 2026-12-29 `[ ]` 真机复测项保持不变，本轮未触及真机或外部凭证。

### 2026-12-30 当前工作树 Review 处理（仅桌面验证，无新增真机项）

`prepareHourSummaries` 的同步小时重建（不超过 4 个缺失小时逐个、超过 4 个时同步建最新一小时）改为逐小时捕获异常、记录失败并向 `onHourBuildFailure` 报告；同步与后台共用 60 秒失败退避（同步路径过滤冷却中的小时，未建好小时仍按原始记录回退），并修正 `scheduleHourBuilds` 在首次建立队列版本时清掉刚记录的失败导致后台立刻重试的问题；`MonitorController` 各报告重建入口经 `rebuildReport()` 兜底捕获失败保留上一份报告；`requestRangeChange` 改为 `CoroutineStart.LAZY` 在锁内创建/登记/清理 Job，避免锁外赋值覆盖较新 Job。`MingjiStore` 的 `connectionRevision`/`dailyRevision`/`dataRevision` 改为 `AtomicLong`，`writeBatch` 内的数据、日合计与连接写入把修订号推迟到事务成功提交后再递增，回滚不递增；探针方法筛选跳过 `ContentProvider@` 规则；同步 `CODE_MAP`/`DATA_MODEL`/`ARCHITECTURE`/`COMPATIBILITY` 中过时的 v21 与单事务重建描述并更新真机复测记录。补 `HourSummaryTest` 5 例（写批提交后修订号、失败回滚修订号、并发写入不丢增量、同步小时重建失败回退与退避、最新小时失败时其余小时仍由后台重建）。桌面验证：四模块单测、detekt、lint、`check_repository.py` 通过；未触及真机，上述未覆盖的真机项保持不变。

### 2026-12-30 复核处理：剪枝失效、DNS 域名缓存与单小时批量读（仅桌面验证，无新增真机项）

按 2026-12-30 静态复核建议落地四项不依赖真机的改动：`prune` 按表统计删除行数，只有删了 `access`/`call`/`hour_summary` 行才清解码小时缓存、删了 `connection`/`dns` 行才递增对应修订号、删了任意行才递增 `dataRevision`（空清理不再让下一个摘要冷读）；修订号与批内标记收进 `TableRevisions.kt`，`HourDirtyBatch` 与 `TableRevisions` 的批内标记按打开 `writeBatch` 的线程归属，别的线程写入立即落库/递增；单小时重建 `computeHourRows` 一次读整点两侧上下文再按 uid 分组分类（固定 4 条查询）；报告域名索引按 `dnsRevision` 与窗口起点缓存并经 `forEachLookupAfter` 按 rowid 增量读（`rcode = 0` 才构造 Lookup、负应答推进游标，删除/换起点/`clearGroupCache()` 重读），`hour_dirty.seq` 删行后归零的前提写明注释；30 天合成基准补 38,400 条 DNS、4,800 条调用与 2,880 条连接（同机全量冷 451.5 ms、摘要稳态 48.5 ms、摘要总览 21.6 ms、`forEachLookup` 30 天 89.4 ms，见 PERF-NOTES）；补 `TableRevisionsTest`（3 例）、`ReportNamesCacheTest`（5 例）、`MingjiStoreTest` 2 例与 `HourSummaryTest` 3 例。连接增量缓存与 WAL 显式模式按复核建议等真机十万级连接与 `PRAGMA journal_mode` 测量后再定，本轮未改。桌面验证：四模块单测、detekt、lint、`check_repository.py` 与 `MINGJI_BENCH=1` 合成基准通过；未触及真机，上述 2026-12-29 真机复测项保持不变。


### 2026-12-30 复核处理（第二轮）：HourSummaryBuilder 拆分、日志模式可观测与十万连接基准（仅桌面验证，无新增真机项）

- 拆出 `HourSummaryBuilder.kt`：小时摘要的重建锁、后台队列与 worker 标志、60 秒失败冷却表及 `mingji-hour-summary` 后台线程由它持有，`ReportBuilder` 只构造并把 `HourSummaryRow.version(...)` 传给 `prepare(fromHour, toHour, version)`；锁顺序、退避与回退行为不变，既有 `HourSummaryTest` 全通过。
- `MingjiStore.onOpen` 打开数据库时读一次 `PRAGMA journal_mode` 并以 `MingjiStore` 标签写 info 日志 `database journal mode: <模式>`（不设置、不改日志模式）；`preserveNewerDatabase` 已连同 `-wal`/`-shm`/`-journal` 移动，无需改动。补 `MingjiStoreTest.openLogsTheJournalModeThePlatformChose`。
- 新增 `ReportBenchmarkTest.hundredThousandConnectionsBenchmark`（`MINGJI_BENCH=1`，写 `build/benchmark-connections.txt`）：30 天 100,000 条连接、20 应用、200 地址；桌面 Robolectric 结果：连接列表 30 天 5,122–5,183 ms、`forEachConnection` 1 天 25–28 ms / 7 天 515–521 ms、`NetCorrelation.conversations` 42–56 ms、全量报告冷 5,184–5,458 ms、缓存命中 69–76 ms、插入 1 条新连接后 5,117–5,303 ms。同库只走 `moveToNext` 的单列游标 15–16 ms 而读 12 列构造 `Connection` 约 5.29 s，说明绝对读取耗时被 Robolectric 的逐列游标访问/窗口重填放大（1 天到 30 天超线性），不代表真机；只据此确认同环境相对关系（连接合并本身便宜、缓存命中很快、单条新连接导致整窗重读）。连接“历史段缓存 + 尾部重合并”按复核意见不在未取得真机数据前改动。
- 真机确认路径（未执行，待安排）：`adb logcat -s MingjiStore` 看 `database journal mode:` 是否已是 WAL；若有十万级连接的真机库，比较有/无新连接时全量报告耗时，再决定第 4、5 条是否改代码。桌面验证：四模块单测（1,103 例）、detekt、lint、`assembleDebug`/`assembleRelease`、`check_repository.py` 与 `MINGJI_BENCH=1` 基准通过；未触及真机，上述 2026-12-29 真机复测项保持不变。


### 2026-12-30 相关修改自审修正（仅桌面验证，无新增真机项）

对复核处理两轮提交（`9369857`、`b4ad3e6`）自审后修正三处边界并加一处防护：`MingjiStore.prune` 只删 `hour_summary`（无同窗 `access`/`call`/标记删除）时也计入 `dataRevision`；`DomainNames.Collector.index()`/`build()` 返回映射与列表的拷贝快照，报告域名缓存的增量追加不再改动已返回的 `DomainNames`（导出与重建并发时避免共享可变列表）；`HourDirtyBatch.begin` 拒绝另一线程持有的批次、`flush`/`discard` 只对 owner 线程生效，`writeBatch` 把 `dirtyBatch.begin()` 放进受保护区间；`MingjiStore.onOpen` 的 `PRAGMA journal_mode` 探测用 `runCatching` 包住，失败只记 `?` 不影响数据库打开。补 `MingjiStoreTest.pruningOnlyHourSummaryRowsStillMovesTheDataRevision`、`DomainNamesTest.aBuiltIndexIsASnapshotThatLaterLookupsDoNotChange`、`TableRevisionsTest`（另一线程不能丢弃 owner 的脏小时）3 例。桌面验证：四模块单测（1,106 例）、detekt、lint、`assembleDebug`/`assembleRelease`、`check_repository.py` 与 `MINGJI_BENCH=1` 基准通过；未触及真机，上述 2026-12-29 真机复测项保持不变。


### 2026-12-30 剩余桌面待办处理：域名缓存读锁分离与修订号复查（仅桌面验证，无新增真机项）

- 处理上文两项桌面已知边界：`ReportBuilder.namesFor` 读库改用独立 `namesReadLock` 串行，`clearGroupCache()` 只递增 `namesCacheGeneration` 并清表、不再等进行中的 DNS 读取；读取期间被清缓存的条目只供该次报告、不回填缓存。读完行后复查 `dnsRevision()`，若读取期间 `prune` 提交了新修订号（删行或 rowid 重排），放弃本次结果并从新修订号从 0 重读。补 `ReportNamesCacheTest` 2 例（修订号在读取期间变化重读 `[0, 0]` 后按新修订号增量；读取期间清缓存不入缓存、下次从 0 读）。
- 复跑两项 `MINGJI_BENCH=1` 基准确认无回归（全量冷 416.7 ms、摘要热 51.3 ms、总览热 25.4 ms、`forEachLookup` 30 天 83.2 ms、十万连接缓存命中 91.5 ms，详见 PERF-NOTES）。
- 桌面验证：四模块单测（1,108 例）、detekt、`lintRelease`、`assembleDebug`/`assembleRelease`、`check_repository.py` 与两项基准通过；未触及真机，上文真机待办（WAL 日志确认、十万级连接真机耗时、后台写阻塞压测、范围切换耗时、处理之后/更新后变化、§5/§8 真机项）保持不变。


### 2026-12-30 真机测量：日志模式、冷启动与范围切换（`975c853` 同签名 release）

- 设备 OnePlus PKG110 / Android 17（无线 adb `192.168.18.240:5555`），在已装 0.17.6（12-28 安装，vc48）上以同签名 `975c853` release 包 `adb install -r` 覆盖安装，原记录保留（首页仍显示 71,343 次）；三次冷启动 `MingjiStore: database journal mode: truncate`，`MingjiApp: controller built in` 71/8/10 ms，`MingjiSync: first report available in` 884/612/577 ms；范围切换 `range switch lock=0ms rebuild=…ms`：本次 510 ms、今天 135 ms、7 天 637 ms、30 天 634 ms；应用详情 `app detail built in 7ms`。
- 结论与待办：范围切换等锁为 0，无需拆锁；7/30 天重建约 0.63 s、今天 0.14 s，冷启动首屏约 0.6 s（首启 0.88 s）。日志模式为 `truncate`，未启用 WAL；是否显式 `setWriteAheadLoggingEnabled`、后台写阻塞并发压测与十万连接真机测量仍需另行安排（见上文）。


### 2026-12-30 WAL 真机对照与正式启用（隔离测量包 + 同签名 release 复核）

- 设备 OnePlus PKG110 / Android 17：基于 `975c853` 的隔离测量包（`com.libai4hao.mingji.measure`，测后已卸载）对 30 天合成库（23,950 次访问、312 次调用、958 条连接）比较平台默认 `truncate` 与 `setWriteAheadLoggingEnabled(true)`：后台建小时摘要 + 持续写入期间，TRUNCATE 前台摘要单次 10.5–11.7 s、写入提交 p50 6.35–6.99 ms；WAL 前台摘要 8 秒完成 17–18 次（p50 343–439 ms，p95 905–949 ms）、首次触发 3.5–4.1 s→1.47–1.53 s、写入提交 p50 1.45–1.51 ms、后台 8 秒建成小时 588–607→686–695；单独完整报告循环耗时基本不变。详见 PERF-NOTES。
- 据此 `MingjiStore` 构造时显式启用 WAL，`onOpen` 仍记录实际 `PRAGMA journal_mode`；补 `MingjiStoreTest.databaseOpensInWalMode`（四模块 1,109 例）。同签名 release 覆盖安装到真机（原记录保留，总计 71,343 次）：日志 `database journal mode: wal`，冷启动 `TotalTime` 204 ms、`first report available in 680ms`，范围切换 `range switch lock=0ms rebuild=…ms` 本次 408 / 今天 63 / 7 天 504 / 30 天 519 ms。


### 2026-12-30 相关修改 review 收尾（仅桌面验证，无新增真机项）

- 复核 `4c1ab63..a750902` 后修正一处增量 DNS 读边界：`forEachLookupAfter` 原先在 SQL 过滤 `rcode = 0`，导致位于游标之后的负应答不推进 rowid，之后每次摘要/总览报告都会重复扫描它们；改为只按起点与 rowid 过滤、负应答也推进游标但不构造 `Lookup` 也不入索引，`MingjiStoreTest` 原有用例补尾部负应答断言（总例数不变，四模块仍 1,109 例）。
- 修正 `CODE_MAP` 中仍写着 `onOpen` “不设置、不改日志模式”的过期描述，改为与构造时显式启用 WAL 一致；同步 ARCHITECTURE/DATA_MODEL/PRD/PERF-NOTES/COMPATIBILITY 中“SQL 过滤 `rcode = 0`”的表述。
- 复核未发现新的阻断级正确性问题：`TableRevisions`/`HourDirtyBatch` 的 owner 语义、`writeBatch` 回滚/提交时序、`HourSummaryBuilder` 锁顺序与 `namesFor` 的 generation/revision 复查、WAL 开启与伴生文件移动均与既有测试及真机日志一致。剩余风险与待办见 review 结论（域名缓存内存上限与历史窗口无上界读取需真机量测；WAL 对照使用独立小表写线程而非真实同步写入路径，降级移库的 WAL 伴生文件场景未加专门单测）。
