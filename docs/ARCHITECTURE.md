# 架构设计

本文说明明迹各部分的职责边界、进程与权限模型、数据流和关键不变量。产品需求范围见 [PRD](PRD.md)；代码文件导航见 [CODE_MAP](CODE_MAP.md)；功能范围与使用说明见 [README](../README.md)；威胁模型见 [SECURITY](../SECURITY.md)；表结构与事件格式见 [DATA_MODEL](DATA_MODEL.md)；系统版本与连接方式差异见 [COMPATIBILITY](COMPATIBILITY.md)。

## 1. 组件与进程边界

| 组件 | 进程与身份 | 职责 |
|---|---|---|
| `code/app` | App 进程，普通应用 UID | 界面、规则判定、记录整理、数据库、导出、更新、应用管理协调 |
| `code/core/probe` | `mingji_probe` 进程，**shell（UID 2000）** | 读取系统信号、事件缓冲、AppOps／进程／连接／跟踪采集、应用管理的执行与回读 |
| `code/core/adb` | App 进程内 | 无线调试配对、mDNS 发现、ADB 连接与 shell 通道 |
| `code/core/util` | App 进程内（随依赖编入各模块） | 跨模块共享的小工具（尽力而为的 `ignoringFailure`） |
| DNS VPN 服务 | App 进程内（前台服务） | 仅接收并转发 DNS 查询，记录域名；不接管其他流量。上游与策略跟随系统默认网络；Android 要求加密 DNS（Private DNS active 或严格模式）或无法确认网络隐私状态（候选冲突）时撤下隧道并保持前台服务与网络监听，由系统解析（ADR 0007） |
| 监测通知服务 | App 进程内（前台服务） | 监测期间常驻通知，提供从通知停止监测的入口 |

探针是一个独立进程：由 `app_process` 以 shell 身份启动 `ProbeMain`，不随 App 进程存活或结束。App 与探针之间只有 AIDL 接口（`IProbeService`），没有共享内存；唯一的文件通道是卸载备份目录：App 把安装包写进 `getExternalFilesDir/backups`，恢复时探针以 shell 身份从 `/storage/emulated/<用户>/Android/data/<包名>/files/backups` 读取（`ProbeService.reinstall`）。

## 2. 启动链路

四种连接方式最终都落到同一件事：以 shell 身份启动探针，再把探针的 Binder 交给 App。

| 方式 | 启动动作 | 探针身份 | 应用管理执行身份 |
|---|---|---|---|
| 无线调试 | 配对（SPAKE2）→ 连接本机 ADB 端口 → 建立 shell 通道 | shell | shell |
| 网络调试 | 查找或填写本机 ADB 端口 → 建立 shell 通道 | shell | shell |
| Shizuku | 通过 Shizuku 的 shell 服务启动 | shell | shell（若 Shizuku 以 root 启动则为 root） |
| Root | 通过 root shell 启动 | shell | root |

App 侧负责启动的类与入口：

- `MonitorController`：协调刷新、会话、通知、应用管理与诊断，对上层界面只暴露状态流与动作。同步锁与重建统计由 `MonitorSyncState` 持有；忙/等待/问题状态、网络 ADB 端点检查与重试、通知运行时状态与后台更新任务由 `MonitorLifecycle` 持有；启动、恢复、停止与强制结束的编排在 `MonitorSessionFlow`，报告重建与通知展示分别在 `MonitorReportFlow` 和 `MonitorNoticeFlow`，控制器保留会话开合、同步、应用管理与诊断等组合根职责。`MingjiApp.onCreate` 把它交给 IO 线程预热（构造末尾才 `startCollectors()`）；`state` 是 `stateIn(Eagerly, UiState())`，默认值先出，首屏只在预热没赶上时等剩下的构造时间，这段构造耗时写进诊断的 `controller built in N ms`。
- `MonitorStartRules`：启动阶段的判定（能否后台恢复、结束后留下哪个问题、网络启动失败的原因、启动后的提示与自愈重试），纯函数，由 `MonitorController` 调用。
- `MonitorNoticeRules`：常驻通知的判定（何时清掉"已通知过"标记、何时报中断、何时改报停止、每种问题用哪句话），纯函数，由 `MonitorNoticeFlow.showIndicator` 调用。
- `MonitorRefreshRules`：刷新节奏的判定（何时清理旧记录、实时拉取何时值得重建、无新数据的刷新是否仍需为当前视图重建（`reportNeedsBuild`）、会话范围是否已直接显示当前会话、建好的报告是否仍属于当前视图、开放会话的报告缓存是否仍可复用（`liveCacheReusable`，缓存时长 `LIVE_CACHE_TTL_MS` 为 60 秒）），纯函数，由 `MonitorController.refresh` 与 `MonitorReportFlow.rebuild` 调用。
- `access/AccessMethod`、`RootShell`、`ShizukuShell`：按所选方式启动探针。
- `AirModePairingManager`（`core/adb`）：无线调试的配对、发现与重连编排；配对状态保存在 App 私有目录，本地 ADB 私钥（PKCS#8）由 Android Keystore 内不可导出的 AES-256-GCM 密钥封装后存放，旧版明文 PEM 首次加载时原地迁移为同一把密钥（Keystore 暂时不可用或封装失败时报密钥不可用并保留原文件，不视为密钥损坏）；一次连接尝试的细节（候选端点顺序、密钥、健康与身份校验、回环端口核对）在 `AdbConnectAttempt`。
- `ProbeLaunch`：探针启动参数（包名、协议版本、APK 路径）与启动前的前置检查。
- 包名形状由 `ProbeProtocol.isPackageName` 一处判定，启动侧与探针侧各查一次：`ProbeLaunch` 拼 shell 命令前查，`ProbeMain` 在把包名拼成 spool 路径、查包之前再查，所以一条不是包名的参数既进不了命令，也说不出探针往哪写。

协议版本 `ProbeProtocol.VERSION` 在连接建立时校验，只允许与 App 同版本的探针接入。`DUMP` 权限只说明发送方能投递 Binder，不等于它就是本次启动的探针（`adb` 可把 `DUMP` 授予第三方应用）：App 收到 offer 后在主线程之外以单向 `attach(token)` 把一个一次性令牌交给对方，探针随即以 shell UID 单向回调该令牌的 `TOKEN_HELLO`；App 用内核记录的调用方 UID 校验（`Binder.getCallingUid() == 2000`）后才采用这个 Binder、再查 `protocolVersion()` 并 `linkToDeath`。普通应用投递的假 Binder 无法产生 shell UID 的调用；能以 shell 身份调用的应用（已授权 Shizuku 客户端）与探针同等可信。握手期间不向未认证 Binder 发同步调用，等待回调最多 3 秒，假 Binder 卡不住主线程或握手线程；已采用的 Binder 在 `linkToDeath` 触发前一直保留，新 offer 不会顶替它；若应用因 3 秒内没等到问候而丢弃了这次 attach，它会在下次启动监测时留下 reoffer 文件，监测端收到后先放弃旧 token 再无条件下重新 offer，避免双方长期各自认为已连接/未连接。`ProbeClient` 用 `goAsync()` 保持握手期间的进程优先级，并在忙时暂存最新合法 offer 供当前尝试结束后继续。

## 3. 监测生命周期

```
用户开始 → session(start_t) → 探针 start 事件
          ↓（每 5 分钟 alive 心跳）
   探针重启 / 连接中断 → 记为中断，仍属同一次 session
          ↓
用户停止 → stop 事件 → session(end_t)
```

- 探针启动时写 `start`、每 5 分钟写 `alive`、正常停止时写 `stop`；相邻两条通知间隔不超过 7.5 分钟视为这段时间在监测。
- 心跳按墙钟判定：`uptimeMillis` 在设备休眠时不走，只靠延迟任务会让心跳在睡一晚之后迟到数小时。探针用一个短周期检查墙钟，唤醒后写一条带 `slept` 原因的 `alive`；App 把这条之前的间隔计入监测时长，不算中断。
- 超过间隔的静默算一次中断；同一次 session 内出现新的 `start` 也按同一个间隔判定：距上一条通知没超过 7.5 分钟的 `start` 算重启（APK 被替换时探针自己以 `apk_changed` 收尾、supervisor 把崩溃的探针拉回来），既不打断这段监测也不留空档；超过间隔的 `start` 才算中断。中断时间不计入监测时长，也不在曲线上画出来。
- 跟踪会话按每段启动时刻（`SystemClock.uptimeMillis`）排期：下一段在本段启动后 28 秒（30 秒时长减 2 秒重叠）启动，再阻塞等本段退出并解析完，所以排空与解析的延迟不会把重叠窗口往后推。跟踪会话没能产出（启动、读取、收尾任一步失败）、相邻两段实际出现空档（下一段启动晚于上一段退出超过 100 ms 容差），或内核 ftrace 缓冲丢事件时，探针另外写一条 `trace` 通知，`reason` 记下失败的那一步、`trace gap` 或 `trace lost`；它只说明那一段的调用没记到（丢事件时已记录的调用保留），不说明探针没在跑，所以既不算中断也不扣监测时长，App 单独计「调用记录中断」次数。协议 42 起，有起点的缺口（`trace start`、`trace read`、`trace gap`）写在一个时刻上的通知里带 `until` 表示结束（`GapStretch`：同类失败在重试期间合并成一段，`t` 为开始、`until` 为最后确认结束的时刻，排期恢复或跟踪重新跑起来时封口；一段一条，起止相同不写）；没有起点的缺口（`trace lost`、`trace write`、`trace kill`、`trace drain`）不带 `until`，仍按每步 60 秒节流。
- 读取进程启动的事件日志子进程意外结束（EOF 或异常）时，探针写一条 `proc` 通知（`reason` 为异常类名或 `event log ended`），等待 30 秒后重启读取；协议 42 起同样用 `GapStretch` 把一次中断合并成一条带 `until` 的通知：事件日志读满 0.5 秒即认为起来了，上一段读到此刻封口；读到结束或异常且未处于计划内退出时记下新断点，重启后建立成功再封口，再次失败则延长同一段。它同样只说明这段的进程启动没记到，不算中断也不扣监测时长，App 单独计「进程启动记录中断」。计划内退出不写缺口：APK 被替换的切换分支在退出前先调用 `EventLogWatcher.dismiss()`。
- 探针内的采集器（`AccessWatcher`、`PerfettoTracer`、`ConnectionWatcher`、`EventLogWatcher`）统一实现 `ProbeCollector`：`ProbeService` 把同一份配置依次交给每个采集器、把各自 `health` 段合并为原有 `capabilities` JSON（字段形状不变，AIDL 不变）、停止时依次调用 `finishRecording` 并以返回值判断记录是否可能不完整；任一采集器在配置要求下已无法继续记录（`needsRestart`）时主机退出交由 supervisor 重启。缺口上报统一由 `CollectorGaps` 按 `TRACE_GAP`/`PROC_GAP` 写带 `t`/`until` 的注释，规则细节仍由各采集器维护。
- 探针由 supervisor 负责重启：以退出码 0 退出表示“该停”（用户停止、重复实例、APK 已变），其它退出码由 supervisor 重新拉起；连续快速退出按 5 秒 → 30 秒 → 300 秒退避，本次运行超过 60 秒后计数清零。
- 探针停止时若 Perfetto 跟踪无法收尾，会杀掉该跟踪并把已记录的内容标为不完整，而不是让停止失败。
- 事件缓冲（spool）以序号连续写入；缓冲被裁剪或探针重启会留下序号缺口，App 读到缺口时写入 `lost` 事件，UI 与导出都会显示丢失条数。同步时损坏或乱序的单条事件分别上报并回滚该条，同页其余事件继续写入；整页无法解析，或 `more=true` 但游标未前进时，上报失败并保留已提交的页面与原游标，待下次同步重试，spool 读取失败不阻塞同轮系统历史的读取。
- 事件缓冲加密（协议 41）：App 在 Android Keystore 生成不可导出的 RSA-2048 密钥（别名为 `mingji-spool-key`，仅用于解密），并把公钥经 `configure` 的 `spoolKey` 下发给探针持久化；探针每开新段随机生成 AES-256 段密钥，用该公钥 RSA-OAEP（SHA-256，MGF1-SHA-1，与 Android Keystore 默认 MGF1 摘要一致）包装后写在段头首行，每条事件用 AES-256-GCM 加密（AAD 为 `mingji-spool-v1:<段首seq>`），`seq` 保留明文以支持分页与缺口检测。分页读取时 App 按需收到段的包装密钥并解密；段密钥解不开（无密钥、密钥不匹配或格式损坏）时该条按丢失计 1 并继续前进，不阻塞同页其他事件。换钥（App 换发公钥）时探针关闭当前段、下一条事件开新段，绝不把密文尾段续写成明文。
- 采集档位（`CollectionProfile`）分详细（默认，全部采集）、标准（关逐包字节，连接表 10 秒）、省电（再关调用跟踪，连接表 30 秒）；App 访问记录与连接表三档都采，只改探针 `configure` 的 `calls.enabled`、`network.intervalMs`、`network.packets`，协议不变。App 在会话开始与监测运行中切换档位时写 `profile` 通知（`reason` 为档位 id；未监测时切档只存设置，不写通知），它不参与覆盖与中断判定，只作为 `ObservationQuality` 的档位分段依据。监测页与导出 `summary.md` 的未采集提示改读 `ObservationQuality`（见第 4 节）。会话开始、探针交接或重连、切档以及域名记录状态变化时，App 调探针 `capabilities()`（协议 40 起）并合成能力快照，以 `capability` 写入 `monitor_event`（值相同且同一会话内不重复）：它只描述这台手机和当前所选能看见什么，不记录瞬时故障，也不参与覆盖判定；首页监测卡显示摘要并可打开逐项清单，首次监测成功后弹出一次，导出 `summary.md` 给出最近一次快照表。
- 前台实时刷新只在有新记录、时间线未滚动且距上次重建不少于 15 秒与上次重建耗时的 19 倍时重建报告；后台通知更新只拉探针事件（`history=false`，不跑 dumpsys 系统访问记录与计数），且只有在拉到新事件或前台重建过报告时才重建会话报告，且摘要与提醒只用 `ReportBuilder.report(..., summaryOnly = true)` 的轻量报告（不做分组、日趋势与用户操作时间线）。普通刷新先把探针 spool 拉到新事件就重建一次首屏，再读系统访问历史，历史有变化时再重建。屏幕显示的不是「本次」范围时，运行中监测卡用的开放会话报告按会话缓存，最多 60 秒复用一次。后台更新靠应用进程内的协程定时器；部分系统（如 OnePlus ColorOS 实测）会在明迹离开屏幕约 10 秒后冻结其进程（即使有前台服务），冻结期间定时器不走、通知数字不更新，进程恢复运行（回到明迹等）时立即补齐；不引入闹钟或 JobScheduler 唤醒，这作为系统行为记录在设置页通知说明与 `PERF-NOTES.md`。
- 屏幕状态由 `DisplayManager` 回调驱动，`ScreenStateWatch` 决定何时记录与下次轮询间隔：注册监听后每 30 秒兜底轮询一次，轮询发现监听漏掉的切换时补记并回落为每秒轮询；监听注册失败时同样按每秒轮询。
- 跟踪的 ftrace 环形缓冲丢事件时（`FtraceStats` 读 `ftrace_stats` 的 overrun、commit_overrun、dropped_events，按各 CPU 的 END 快照减首个 START 快照得到本次跟踪的增量，并入 `BinderCalls` 的同一次 proto 扫描），复用 `trace` 缺口同一通道写 note，调用记录保留、缺口如实标注；事件缓冲 `EventSpool` 常驻当前段的输出流、自记段长并以浅拷贝补 `seq`，每个事件一次写入、不再二次序列化；`readEvents` 分页由 `EventPage` 直接拼装 JSON，每个事件只序列化一次。
- 域名记录的 TCP 重传与超时定时器只在存在 TCP 连接时运行；读线程意外退出后的重建等待由显式延时任务在到期时触发，不依赖周期巡检。兜底网络复查的间隔跟随屏幕状态：亮屏每 5 秒、息屏每 30 秒重读非 VPN 网络与隐私策略；网络回调与默认网络回调仍是主路径，但回调延迟或丢失时，策略变化最迟会延后一个复查间隔生效（ADR 0007 的不降级保护仍由回调与复查共同承担）。

## 4. 数据流

```
AppOps / 事件日志 / Perfetto / 连接表 / 进程扫描
        │（探针，shell 身份）
        ▼
EventSpool（按序号分段的追加文件，位于 `/data/local/tmp/<包名>`，目录 0700、文件 0600，只对 shell 身份可读 —— 任何 shell 身份程序都能读、改、删，见 SECURITY 残余风险；App 经 Binder 分页读取，未读时保留。段事件与段密钥经 App 下发的公钥加密，见第 3 节）
        │  MingjiSync.pullEvents（分页、游标、epoch、解密）
        ▼
MingjiStore（mingji.db，含按天×应用×类别累加的 daily_agg 汇总表与按天的 day_coverage 观测覆盖表）
        ├── Report / Activity / Timeline（界面展示，含「更早趋势（按天汇总）」卡）
        └── Export（CSV + daily_counts.csv + day_coverage.csv + summary.md，zip）
```

`MingjiStore` 在每次写入一条已归属应用的 `access` 行时同步累加 `daily_agg`（放行次数 `count`、拒绝 `denied`、后台/息屏时放行 `background`，按本机日界归日）；只增不重算，旧库升级到 v16 时从现存 `access` 回填。`daily_agg` 保留 180 天，随每小时的报告清理一起裁剪。读取方只有首页「更早趋势（按天汇总）」卡（`DailyAgg.earlier` 取选中窗口之前的整日汇总，显示 `count − system_count` 即监测期间观测到的次数）与导出 `raw/daily_counts.csv`（两列都给）；处理之后、更新后变化等对比仍按各自时间窗读取明细记录。

`daily_agg` 的 `count`/`background` 同时计入系统逐条访问历史（`access.source='system'`）补入的访问：读路径会丢掉被探针记录覆盖的系统行，但写入汇总时不去重，所以监测运行期间同一次访问在 `count` 里占两次；v17 起用 `system_count`/`system_background` 单记系统历史那部分（v16 库升级时从现存系统行回填，新建或更早的库在 `createDailyAgg` 一步建表即带这两列）。

`day_coverage`（v17 建表，v18 加 `calls_gap_ms`，v20 加 `rule_version`）按本地日期保存观测覆盖与缺口，与 `daily_agg` 一样保留 180 天：`MonitorReportFlow.summariseCoverage` 在每小时清理里先由现存明细汇总（`DayCoverage.compute` 纯函数：对整段作一次 `ObservationQuality` 推导再按本地日切分，`ACCESS` 的 `OK` 时长计 `covered_ms`、`CALLS`/`BYTES` 的 `OK` 时长计 `calls_ms`/`bytes_ms`，模型给出的调用追踪缺口区间（带 `until` 的 `trace` 缺口，只算落在档位采了调用追踪或逐包字节的覆盖时段内的部分）按日切分累加 `calls_gap_ms`，`trace`/`proc`/`lost` 通知按通知时刻归日计数），再 `prune` / `pruneDaily`；汇总失败本轮不清理、记诊断下小时重试。晚于 30 天清理边界 `cutoffDay` 的日期每次重算并覆盖（没监测的日子写 0），不晚于它的日期已冻结（已有行不重算，缺行仅在现存记录仍能说明活动时补插）；带起止的缺口有 `calls_gap_ms` 时长，未知时长（旧版探针写的不带 `until` 的缺口、`trace lost` 等）只计次数、不折成时长。

`hour_summary`（v19 新增，可丢弃缓存；v21 补齐跨小时长会话上下文与脏标记范围）是“摘要/明细两条读取路径”的数据层落地：摘要报告（通知、首页卡片、总览曲线、关注项、`By app` / `By type`、关注详情与应用页摘要）在真实存储上不再逐条扫整段 `access`/`call`，窗口内完整的自然小时直接读该表（按小时×应用×类别存放行/拒绝/后台/调用次数、最近结束时刻与精确事件串），只有首尾不满一小时的部分（或不足一小时的窗口）带两侧 65 秒上下文从明细现分类；峰值与 `SystemShare` 槽位规则由事件串重算，`NoticeSummary`、`apps`、`attention`、类别分组、前一日趋势与观测质量均与全量报告逐项一致（`overview` 模式），总览曲线由同一批合成事件计算。小时上下文按 65 秒两侧读取，起点更早但仍跨入上下文的长会话经 v21 部分索引 `access_span` 只作匹配上下文（不计数），全量报告对起点早于窗口 `from` 的会话按同口径补上下文；`uids()` 只看窗口内调用方，`forEachAccess` 只从窗口开始处回看仍跨入窗口的长记录，不再按 uid 从 24 小时前起读。`MingjiStore` 在 `insertAccess`/`insertCall`/`closeSession` 改动某小时时按记录起点/终点两侧各 65 秒（关闭会话按整段跨度）记 `hour_dirty` 并递增该小时的写入序号 `seq`（直接标脏与 `HourDirtyBatch` 提交刷写都递增），重复被忽略的调用不标；每个脏小时的 `rebuildHourSummary` 先在事务外读明细并算摘要，再用短写事务核对 `hour_dirty.seq`：序号未变才写缓存、标已建并清脏标记，计算期间又被写过则放弃写入并保留脏标记等下次重建（返回 false，摘要路径该小时走原始记录），缺失或脏小时不超过 4 个时在调用线程重建；规则、白名单或系统定位提供方清单变化使 `HourSummaryRow.version` 的 SHA-256 版本改变（v21 升到 `v20` 以丢弃旧缓存），整批小时清空重建，此时先用 `hoursWithRows` 一次查询跳过没有任何明细行的空小时（`markHoursBuiltEmpty` 在写事务内复查空小时后再标记，避免把并发写入的新行当成空小时），最新一小时同步建，其余缺失小时交给后台守护线程 `mingji-hour-summary` 按新到旧逐小时重建（每次重建取摘要锁、小时之间短暂让出），未建好的小时由摘要路径按与建缓存相同的 65 秒上下文从原始记录现分类，结果仍与全量报告一致；"符合预期"标记仍在读取时过滤。`MonitorReportFlow.rebuild` 在需要明细（`local.detailWanted`）时只建一次完整报告并由其时间线派生卡片、总览曲线与通知数字，不请求明细时只建摘要报告与总览曲线；时间线、分组页和记录详情通过 `MonitorController.setDetailWanted` 在显示时请求明细报告，离开即停止重建（不强制清空缓存）；导出始终读明细记录。通知读取的摘要报告（`summaryOnly = true, overview = false`）不读 `lookups`：连接会话先按地址归并再贴标签，因此跳过后只有 `AppSummary.destinations` 变为按原始地址计数，`sentInBackground`、`uploaded`、提醒与通知数字不变；总览摘要与全量报告仍读域名。小时摘要事件串按单字符扫描一次解析，解码行缓存与脏批次已从 `MingjiStore` 拆到 `HourSummaryCache.kt`：`HourSummaryCache` 持有锁、epoch、权重预算，按小时缓存未变脏小时的已解码行（标脏、替换/重建、重置与清理时失效，epoch 防止并发读回填旧值），按权重（每行 `1 + events.size + deniedEvents.size`，即行本身加放行与拒绝事件）设预算（默认 20000，`MingjiStore.hourSummaryCacheBudget` 兼容属性转发），超限先淘汰本次请求范围之外的小时（按时间最早优先），仍超限再淘汰范围内最早的小时，使 30 天顺序扫描只把最近的小时留在内存、查看较早范围时刚读入的小时不被立即淘汰；`HourDirtyBatch` 持有打开中的脏小时集合，记录打开批次的线程，`isActive`/`hold`/`flush`/`discard` 只对 owner 线程生效、`begin` 拒绝覆盖另一线程持有的批次（其他线程的写入直接落库，不会随别人的批次回滚丢失），仅由 `writeBatch` 启停与刷写（`dirtyBatch.begin()` 也在 `writeBatch` 的 try/finally 保护内），嵌套调用 `writeBatch` 在取得事务后被拒绝且不扰动外层批次；小时重建失败（同步或后台）都会捕获，该小时冷却 60 秒不再重试，并经 `onHourBuildFailure` 记入诊断；连续未就绪小时的原始回退按 24 小时分片分类，避免密集 30 天首次摘要整窗驻留内存。小时摘要的构建状态（重建锁、后台队列与 worker 标志、失败冷却表与 `mingji-hour-summary` 后台线程）由 `HourSummaryBuilder.kt` 的 `HourSummaryBuilder` 单独持有（状态所有权拆分），`ReportBuilder` 只构造它并把 `HourSummaryRow.version` 传给 `prepare(fromHour, toHour, version)`，锁顺序与外部行为不变。`MingjiStore` 构造时 `setWriteAheadLoggingEnabled(true)` 显式启用 WAL（2026-12-30 真机对照：该机默认 `truncate` 下后台建摘要/写入会把前台摘要阻塞到单次 10 秒以上，WAL 下前台摘要与写入保持可用，见 PERF-NOTES）；`onOpen` 打开数据库时把实际 `PRAGMA journal_mode` 以 `MingjiStore` 标签记一条 info 日志（探测失败记 `?` 且不影响打开数据库），供真机确认当前模式。`TrafficCache` 缓存每 uid 流量读取 60 秒（最多 4 个窗口）：活跃窗口的结束时间向下取整到分钟，已结束的固定窗口保留精确结束时间，窗口最后不足一分钟的流量不会被截掉；连续摘要读取同一小时不再重复查库解码。摘要路径按时间顺序合并首部零头小时、完整小时（缓存或未建好时的原始分类）与尾部零头小时，`SystemShare.sortByTime` 发现已有序直接返回；`overview=false` 的摘要只为系统槽位覆盖的 (应用, 类别) 构造合成事件；全量与摘要报告各自只产出统一的 `AppFacts`（每应用的桶、已合并会话的时间线项与峰值），再由同一个 `assemble()` 生成并按 `APP_ORDER` 排序 `AppSummary`；类别次数并列统一按类别名排序，应用并列按 uid、包名稳定排序，不再依赖两条路径各自的遍历顺序。报告构建按起始时刻与 `MingjiStorage.connectionsRevision()` 缓存按 uid 合并后的连接会话（`reportConnections`，最多 4 个起点，`clearGroupCache()` 清空；域名标签仍按当前规则重贴）；修订号不变时复用同一窗口，或缓存时已覆盖库内最新连接（`latestConnectionTime() <= to`）而结束时刻更晚的实时窗口；存储修订号（`TableRevisions`：连接、日合计、数据、DNS 四个原子计数，批内标记按线程归属，本线程批内写入在 `writeBatch` 提交后统一递增、回滚不递增，批外或别的线程写入立即递增）在含 `insertConnection` 的 `writeBatch` 提交后或 `prune` 真删了 `connection` 行时递增，`dnsRevision` 只在 `prune` 删了 `dns` 行（可能重排 rowid）时递增，不支持修订号或最新连接时刻的存储每次现读或只做精确匹配。同步的离散历史与事件页经 `MingjiStorage.writeBatch(db) { ... }` 在同一事务里收集 `hour_dirty`、提交前批量写入一次，失败或未提交时连同数据一起回滚并丢弃脏小时（调用方无法漏写或漏清）；单条写入仍立即标脏。`prune` 连同起点早于截止时刻的小时缓存一并删除，但按表统计删除行数：只有删了 `access`/`call`/`hour_summary` 行才清解码小时缓存，删了 `connection`/`dns` 行才递增对应修订号，删了任意行才递增 `dataRevision`（每小时一次的清理在截止点未变时什么都不删，不再让下一个报告冷读）。

`ObservationQuality`（阶段 B 统一模型，阶段 C 起读取缺口区间；纯函数、不建表）是观测质量的唯一口径：给窗口 `[from, to)`、监测会话覆盖区间（`Coverage` 的 `spans`，任意顺序、可重叠，内部裁剪合并）、窗口前最近一条 `profile` 通知（没有则按 `full`，即档位出现之前三样全采）与窗口内的通知，按 数据源（`ACCESS` 访问记录、`CALLS` 调用追踪、`BYTES` 逐包字节、`CONNECTIONS` 连接表、`PROCESS_STARTS` 进程启动）× 时间段 给出状态：`OK` 监测在跑且档位采了该源；`GAP` 监测在跑但档位没采该源，或该源在采集中断过（带 `until` 的缺口区间内，`trace` 缺口盖 `CALLS`/`BYTES`，`proc` 缺口盖 `PROCESS_STARTS`，未知档位仍是 `UNKNOWN`）；`OFF` 没有监测会话覆盖，什么也没采；`UNKNOWN` 通知里的档位 id 是此版本不认识的，只有 `CALLS`/`BYTES` 不可判（三档都采访问记录、连接表与进程启动）。每个源的状态段铺满窗口、无空洞，相邻同状态合并；`trace`/`proc` 缺口通知不带 `until`（`trace lost`、写入/停止失败、旧版探针写的点）时没有区间，只按窗口计数（`traceGaps`/`procGaps`），绝不画成区间；带 `until` 的缺口落在窗口内时切成状态段，调用追踪缺口区间另行暴露为 `traceGapSpans`（裁剪到窗口且仅限档位采了调用追踪或逐包字节的覆盖时段）供 `DayCoverage` 使用；DNS 没有可靠的采集事件，不作数据源，“不支持”仍由能力快照表达。消费方：报告窗口的 `Report.collection`（首页 `CollectionNotice` 与导出 `summary.md` 读 `missing(CALLS/BYTES)`；`ReportBuilder.report` 用调用方传入的覆盖区间，`MonitorReportFlow.build` 传已为图表算好的 `spans`，未传时如导出按重叠会话现算）、`AfterAction`（`watched` 取覆盖时长，规则依赖的源 `GAP` 或 `UNKNOWN` 标 `partial`）、`UpdateWatch`（`watched` 判断更新前后是否有覆盖）、`DayCoverage.compute`；图表（`Activity`）画空档用的覆盖区间与 `ACCESS` 的 `OK`/`GAP` 时段相同，仍直接吃 `spans`。与旧 `CollectionGaps` 的全窗口口径（整窗都当作被监测）在整窗被覆盖时逐项一致（`ObservationQualityTest` 有穷举对照单测），差别只在窗口内含未监测时段时：档位缺口只计监测真正在跑的部分，监测停下之后切到省电不算缺口；阶段 C 起有起止的缺口按区间计入对应源的 `GAP`。

`EventSpool` 在每个监测进程内按段缓存上次消费的序号与字节偏移，App 分页读取大分段时从上次停止处继续解析，不再每页从段首重新解析；游标回退或文件变短时重扫该段，已删除分段的缓存随下一次读取清理。

`Report` 的构建有一处按时间索引：判定“系统的这条记录是不是就在这次调用旁边”（`AccessIndex`，按应用与类别存起始时间与到目前最晚的结束），问一次是二分查找，而不是把该应用的记录逐条扫一遍；问答的判定与逐条扫完全相同，单测以随机数据对照两者。`Overlap.absorb` 也按应用与类别把访问分桶（访问先按开始时间排序、无序遍历时稳定排序），每个桶预计算前缀最大结束时间，对每次调用二分定位第一个可能重叠的访问再顺序检查到开始时间超过调用结束为止，结果与逐条扫描相同（3000 组随机对照单测）；`callConfirmedOps` 的“附近是否有同类调用”同样改按应用与类别建索引二分查找（`CallIndex`），不再对每条记录扫该应用全部调用。

同一处也不再为每条记录造对象：各类数据的总数、后台占比与最后时间在读到记录时累加（`ReportBuilder.categorySummaries`），不再先铺一张“每条记录一个 Event”的表，也不再为每条记录造 `AppKey to 记录` 的中间列表。全量报告同样不再为每条访问/调用构造 `HourSummaryEvent`：`SummaryBucket(storeEvents = false)` 只累加计数，峰值直接由原始记录经 `PeakSet` 计算；`peakEvents` 先按类别累计总次数，低于阈值的类别不建 `(t, count)` 列表也不排序，类别并列保持首次出现顺序。

窗口也不再整个读进内存：报告先问窗口里有哪些 uid（`MingjiStore.uids` 只按窗口内的记录列出，不回看 24 小时），一次只查一个 uid 的记录并逐片累加。跨行判定本来只在同一个 uid 内发生（`AccessIndex` 按 `AppKey` 分桶、`Overlap.absorb` 的候选键是调用方自己的 `AppKey`），所以逐片的结果与整窗相同；代价是同一窗口每个 uid 各读两次。域名查询（lookups）与连接表（connections）也按游标逐行流式读入（`forEachLookup` / `forEachConnection`），不再把整个窗口的行读进内存；报告构建的域名索引（`namesFor`）按存储 `dnsRevision()` 与窗口起点（含 6 小时回看）缓存 `DomainNames.Collector` 与已建索引（最多 2 个窗口起点）：修订号不变时只按 rowid 增量读起点之后的追加行（`forEachLookupAfter`，负应答只推进游标、不构造 `Lookup`），有新行才重建索引；清理删了 `dns` 行使 `dnsRevision` 递增、换窗口起点或 `clearGroupCache()`（排除规则变化等）时重读，不支持修订号的存储每次全读；读库与 `Collector` 更新由单独的 `namesReadLock` 串行、不占 `namesCacheLock`，`clearGroupCache()` 只递增代号并清表、不等待进行中的读取（读期间被清掉的新条目只供该次报告、不回填）；读取返回后复查 `dnsRevision()`，若读取期间 `prune` 提交了新修订号则放弃本次结果从 0 重读；增量构建的 `DomainNames` 是快照（`Collector.index()` 拷贝映射与列表），追加查询不会改动已返回的索引；单小时重建一次读出整点两侧上下文的跨界会话、窗口访问与调用再在内存按 uid 分组分类（固定 4 条查询），按天分片的原始回退仍逐 uid 读以限制内存；连接在报告构建内按起始时刻与存储 `connectionsRevision()` 复用按 uid 合并后的会话（上限 4 个起点；修订号不变时复用同一窗口，或缓存当时已覆盖库内最新连接且结束时刻更晚的实时窗口，`latestConnectionTime()` 默认 `Long.MAX_VALUE` 退回精确匹配；修订号变化、排除规则变化或清理缓存时重读），`summaryOnly` 与全量报告重建共享同一份合并结果；监测覆盖一次查出全部会话所需的 `monitor_event` 再按会话切片；「更早趋势」的 `DailyAgg.earlier` 按本地日期缓存，`dailyRevision` 变化（写入早于今天的日合计或裁剪旧日合计）或清理缓存时失效。当时的耗时与内存实测数字只作记录，不写在架构说明里，见 [PERF-NOTES](PERF-NOTES.md)。

`MonitorController.setRange` 与 `selectSession` 先把选中项写进 `local`，再由 IO 线程取得同步锁用本地库重建一次（更新 `shownRange`/`shownSelected` 后界面即可显示），随后在后台刷新：只有拉取到新事件、系统历史有变化、存储数据修订号（`MingjiStorage.dataRevision()`，原子计数，随访问/调用/连接/会话/通知/审计/计数等写入递增，批内标记按线程归属、`writeBatch` 内延迟到提交成功后递增、回滚不递增，别的线程写入立即递增，接口默认视为未知而每次重建）有变化或当前视图还没有对应报告时才再重建；`MonitorRefreshRules.reportNeedsBuild` 判断后两类。连续点击用一个版本号合并：正在进行的同步不取消，同步结束后只按最新选择重建一次；`UiState.switching` 标记选中项与已显示报告不一致，范围控件在超过 300 ms 未完成时显示细进度条。`MonitorController` 另记录范围切换的等锁与重建耗时、应用详情构建耗时与首个报告可用耗时，供真机测量等锁/同步/建报告各占多少。

另有两条“系统自己的记录”，由 `MingjiSync` 定期读取并写入同一数据库：

| 来源 | 读取方式 | 写入 | 用途 |
|---|---|---|---|
| 逐条访问记录（约一周、带时间） | `readDiscreteHistory`，增量游标 | `access(source="system")` | 补上监测开始前与探针未运行时的访问 |
| 分时段计数（31 天内，按时间槽） | `readHistoricalOps`，每次整窗重读 | `op_history` | 概览里的“来自系统记录”部分 |

两条读法都有明确的失败语义：逐条记录读到末页才算读完；分时段计数读到末页即整体替换，读取失败则保留已有计数并上报问题（见 [ADR 0002](ADR/0002-readback-or-report.md)）。

可选域名记录：在 Android 允许未加密 DNS 时，DNS VPN 收到查询 → 转发给系统默认网络的 DNS 服务器 → 写入 `dns` 表。仅处理 DNS，其他流量直连；若 `LinkProperties.isPrivateDnsActive()` 为真（含自动/机会模式已启用），或 `privateDnsServerName` 非空（严格模式），明迹撤下 DNS VPN 并交由 Android 系统解析，不降级为 UDP/TCP 53（见 [ADR 0007](ADR/0007-private-dns-fail-closed.md)）。应用内 DoH 等加密 DNS 仍不可见。

## 5. 权限与信任边界

- “我改过的”只反映探针回读的当前状态（`ownedChanges` 不带时间，也不含联网以外的历史）。为能说“处理之后有没有用”，App 在 `appAccess`、`background` 与联网管理每次改动（含被拒绝、监视器未运行与无答复）时把请求与回读结果折算成 `user_action` 审计行（`ChangeAudit`，动作取 `permissionOff` 等 camelCase id，`detail` 存权限或 op 名，不增表）；`AfterAction` 取仍生效的限制类改动（后续恢复/允许或同族新改动覆盖前一次），按改动前 7 天与改动后两窗比较该应用的记录次数：覆盖取 `ObservationQuality.watched`（`ACCESS` 为 `OK` 的时长，即监测会话覆盖区间裁剪到窗口），结论只在处理后覆盖 ≥24 小时且 ≥ 处理后时长 50%、处理前覆盖 ≥12 小时且有记录时给出（`ABSENT`/`STILL`/`ELEVATED`），否则标 `NEED_MORE`/`BASELINE`/`NO_COVERAGE`；`ELEVATED` 只表示按覆盖时长折算的速率更高，不表述因果；`ObservationQuality` 里规则依赖的源（访问口径看 `CALLS`、联网与全部口径看 `BYTES`）有缺口或不可判（`missing`/`unsure`）或规则 `partial` 时标注不完整；`op_history` 不参与，强行停止不参与（`rules/effects.json` 由 `EffectsRules` 加载）。
- 「符合预期」与监测白名单是两套独立状态（`app_expectation` 按包名+关注项，不入窗口清理）：`ReportBuilder` 用 `SplitAttention` 把已标记项从 `Report.attention` 移到 `Report.expected`，因此首屏关注卡、关注排序、热力图（`Activity.of` 只吃 `attention`）、常驻通知与提醒（`MonitorNoticeFlow` 只读 `attention`）都自动不计，而时间线、排行、应用详情与导出仍保留全部记录；界面只在关注项明细与应用详情做过滤与取消。更新变化（`UpdateWatch`）在 `MonitorController.refresh` 末尾限频 10 分钟批量读一次 `getInstalledPackages(GET_PERMISSIONS)`，只写版本/权限/首次安装时间到 `app_update_baseline`/`app_update_note`（不碰 APK），行为对比在打开应用详情时由记录实时计算，更新前后是否有监测覆盖读 `ObservationQuality.watched`。导出分 `ExportMode.ARCHIVE` 与 `SHAREABLE`，后者在同一 `LogExport.writeZip` 内按字段脱敏，控制器替换诊断文件。
- 监测路径只观察：不注入、不 hook、不改写其他应用的代码或调用路径、不代理普通流量；应用管理动作由用户主动发起并确认，或由用户开启的「重新启用时自动停用」设置在巡检时对明迹停用过的应用自动再停用（自动重冻每次尝试成败都写审计；见 [ADR 0005](ADR/0005-app-management-boundaries.md)）。
- 探针 Binder 的投递方必须持有 `android.permission.DUMP`（即 shell），并通过来源与协议版本校验；因为 `DUMP` 也能被授予第三方应用，App 对每个 offer 用单向 `attach(token)` 交出一个一次性令牌，只采用以 shell UID 回调该令牌 `TOKEN_HELLO` 的 Binder——调用方 UID 是内核记录的事务发送方 UID，普通应用伪造不了；能以 shell 身份发起 Binder 调用的应用（已授权 Shizuku 客户端）与探针同等可信，不在防护范围内——同信任级别也意味着它能读、改、删 `/data/local/tmp/<包名>` 下的未读事件缓冲（见 SECURITY 残余风险）。事件缓冲密文对被动读取的 shell 身份程序不可读，但它们能改写探针 `config.json` 去掉公钥让后续缓冲回到明文，也能删改密文或让密钥失效，因此加密不防同身份的篡改与可用性。`ProbeService` 除 `protocolVersion` 外的接口（含 `attach`）另有调用 UID 校验（`enforceOwner`），只接受启动它的 App。应用管理策略仍由 App 判定，但探针侧会再拒绝 `ProbeProtocol.NEVER_CHANGE_PACKAGES` 中的「绝不可动」核心包（与应用 `rules/manage.json` 的 `corePackages` 由测试保证一致），请求即使绕过 App 直接到达探针也不会执行；App 选择以 root 直接执行管理命令时也先检查同一名单，命中即改走 shell 通道，由探针统一拒绝。
- App 侧只信任“探针读到并报告的系统事实”，不根据返回值推断结果：应用管理操作在命令成功后仍会回读系统状态，回读失败按 `UNVERIFIED` 上报。
- 配对与连接先向系统确认端口对端的属主（`PortOwner`，`ConnectivityManager.getConnectionOwnerUid`）：属主是 UID ≥ 10000 的应用时拒绝，不把调试或配对通道交给冒充的本地服务（配对本身走 TLS + SPAKE2，配对码不是明文发送的）。这一步依赖“使用情况访问”（`GET_USAGE_STATS` app op），新装机默认未授予；系统答不出来时按原有逻辑继续，并把答案写进配对日志。**实测边界（Android 17 / OnePlus PKG110，权限已授予）**：本机回环连接一律得不到答案（以已知 UID 的监听为对照、两个参数方向各试一次，均返回无答案），只有经网卡路由的连接才会作答；因此在这类系统上本地端口不会被拒，这一层只是尽力而为，设置 › 连接 ›「端口校验」显示访问状态，文案不再承诺必然拒绝。
- 记录只在本机：数据库随应用卸载删除，`allowBackup=false`；更新包另做大小、SHA-256、包名与签名校验。

- 管理能力分常规/进阶/专家三级，整机卸载仅在专家模式开放，确认框展示影响范围卡片（见 [ADR 0005](ADR/0005-app-management-boundaries.md)）。

## 6. 关键不变量

1. **监测只观察，管理由用户发起**：监测路径不注入、不 hook、不拦截、不改写其他应用的代码或调用路径，不代理普通流量；应用管理动作只在用户主动发起时执行，先备份（或写明为何不备份）、执行后回读、全程可审计（见 [ADR 0005](ADR/0005-app-management-boundaries.md)）。
2. **宁可漏报，不误报**：短连接、直接文件访问、加密 DNS 等看不到的行为，明确说明看不到，而不是猜测。
3. **规则写在配置里**：类别、阈值、提醒、受保护应用都在 `code/app/src/main/assets/rules/*.json`，Kotlin 不按具体应用或厂商硬编码判定。
4. **数据只在本机**：没有账号、没有上报；除默认开启、可关闭、只读取更新清单（`release.json` 与 `release.json.sig`，仅验签通过的来源）和包体（可经 jsDelivr 镜像）且不携带任何监测数据的更新检查外，不发起网络请求。
5. **操作先备份再执行，执行后回读**：卸载前校验备份身份，卸载、停用、恢复后从系统读回状态。唯一的例外是「对所有用户卸载」：备份只覆盖当前用户，而这一步删掉的是共享 APK，备份成了装不回去的东西，所以不做备份、也不提供恢复入口，改为在确认框里写死不可恢复并要求输入包名。
6. **协议与库表可演进**：AIDL 契约变更则 `ProbeProtocol.VERSION + 1`；表结构变更则数据库版本 + 1 并提供迁移。

## 7. 失败模式

| 失败 | 表现 | 处理 |
|---|---|---|
| 探针进程退出 | 监测卡片显示中断 | supervisor 重启；拿不到事件时以心跳间隔判断中断 |
| 调试连接断开 | 无法读取新事件 | 保留 spool；连接恢复后续上同一次 session |
| AppOps dump 失败 | 本次读不到系统记录 | 逐条记录：首屏报空并下轮重试；分时段计数：上报失败并保留旧值 |
| spool 超过上限或空间不足 | 序号缺口 | 丢弃最旧段，App 记录 `lost` |
| 配对失效或调试端口关闭 | 无线／网络调试连不上 | 在监测卡片提示并给恢复入口 |
| Android Private DNS 加密解析中或严格模式，或多个候选网络隐私状态冲突导致默认网络无法确认 | 暂停域名记录：撤下 DNS VPN，由系统解析，不降级明文；上游跟随系统默认网络，策略允许后自动恢复（ADR 0007） | 应用内 DoH 等加密 DNS 仍是观测盲区 |
| 权限被回收 | 应用管理操作失败 | 按失败类型区分：拒绝、未生效、无法确认 |
| 安装器接口与系统不一致（「对所有用户卸载」） | 请求未发出 | 解析阶段失败即回落到 shell 的 `pm`；要求移除更新时不回落，直接报无法确认 |
| 厂商拒绝卸载预装应用 | 失败并附系统日志原文 | 只有命中厂商自己的拒绝语句才算证据（见 COMPATIBILITY 第 8 节），未命中报通用失败 |
| 厂商改了 dumpsys 输出或回调参数格式 | 对应来源的读取或回调抛异常 | 单条跳过并计入诊断里的 `parseFailures`，不拖垮探针；连续崩溃时 supervisor 按 5 秒 → 30 秒 → 300 秒退避 |

## 8. 模块现状与拆分方向

当前模块：`app`、`core:probe`、`core:adb`、`core:util`，另有 `third_party/libadb` 的原生库与溯源记录。

| 文件 / 模块 | 现状职责 | 已拆出的部分 | 后续方向 |
|---|---|---|---|
| `MonitorController` | 刷新、会话、配对与连接、应用管理编排入口、诊断；委托报告重建与通知展示 | `MonitorSyncState`（同步锁、清理/重建统计与滚动时间线）、`MonitorLifecycle`（忙/等待/问题状态、网络端点检查、通知运行时状态与后台更新任务）、`MonitorSessionFlow`（启动/恢复/停止/强制结束编排）、`MonitorReportFlow`（报告构建、范围重建、会话切换即时展示、位置提供方事实、导出/详情报告、开放会话卡片报告 60 秒缓存）、`MonitorNoticeFlow`（常驻通知、摘要与提醒开关、后台通知更新、中断通知与提醒去重）、`MonitorStartRules`、`MonitorNoticeRules`、`MonitorRefreshRules`、`MonitorWindows`、`ResumeRules`、`ShellCatalogCache`、`ManageAnswers`；应用管理编排（备份→执行→回读→审计与锁等待）在 `MonitorManageFlow`；会话开合与改动计数在 `SessionBook`；冻结回读看护在 `FreezeWatch` | Controller 作为组合根；新增功能按状态所有权放入对应对象；不按行数拆 |
| `core:adb` / `AirModePairingManager` | 配对、发现与恢复的编排；职责偏多 | `PairingStateMachine`（判定）、`PairingSearch`（发现生命周期：实例、重扫节奏、代际守卫；规则在同文件 `PairingSearchRules`）、`PairingTrust`（是否信任 key 与随 key 记住的端口）、`EarlyConnectWatch`（配对期间旁听连接广播，只观察不开 TCP）、`LoopbackRecords`（本机端口记录，规则在 `LoopbackPortRules`）、`AdbConnectAttempt`（一次开 shell 的尝试：候选端点顺序、密钥、健康与身份校验、回环端口核对，各带代际） | 到 `AdbConnectAttempt` 为止：剩余配对执行与状态机耦合紧（排队码、超时任务、通知），再拆只会多一层回调动线 |

界面层已按"一个文件只放一屏的一部分"拆开，交互不变：`AppDetailScreen` 与 `AppManagePanel`（动作按钮、确认框、状态说明、风险面板）；`HomeScreen` 与 `HomeMonitorStrip`（状态卡片与会话条）、`HomeCards`（中断卡、服务卡、关注卡）、`AppListRows`（分组行、排行行、应用行）；`SettingsScreen` 与 `SettingsSubScreens`（主题、语言、排序、缓冲大小、会话列表）。

可信度由 `data/Evidence.kt` 的四档给出（REPORTED/INFERRED/PARTIAL/UNOBSERVED），导出写入说明表，界面用 `EvidenceBadge` 在时间线每条记录、记录详情页抬头、应用详情的"系统计数"与"网络活动"分节、排行数值旁标出同一套词。

逐文件清单、各包职责与「按任务找入口」见 [CODE_MAP](CODE_MAP.md)。

## 9. 更新与分发链路

分发取舍（静态清单优先、手动下载页独立、清单独立签名与发布说明固定提示）见 [ADR 0006](ADR/0006-update-distribution.md)。

更新包不经过 GitHub API，只读一份静态清单 `release.json` 及其独立的分离签名 `release.json.sig`；来源与顺序写在 `code/app/src/main/assets/update/mirrors.json`，不写在代码里。

```
打开应用（或手动检查）
  └─ Updates.checkIfDue：自动检查默认开启，距上次检查不足 6 小时直接复用缓存
       └─ 按 mirrors.json 顺序取清单：带 https manifest 的 direct 条目在前，github（本仓 releases/latest/download/release.json）兜底
       └─ 每个来源都读 release.json 与同目录的 release.json.sig（文本三行：mingji-manifest-v1 / key_id / Base64 DER）
       └─ ManifestSignature.verify 对 release.json 原始字节验签（SHA256withECDSA，ECDSA P-256），
            key_id 必须在本应用内置的公钥清单 assets/update/manifest_keys.json 中；签名缺失、格式错、
            钥未知或签名不匹配，该来源整份跳过，不降级为未签名信任
       └─ 验签通过后才 ReleaseManifest.parse：tag = "v" + version_name、
            package 等于本应用包名、apk 为 .apk 资产名、size_bytes > 0、sha256 为 64 位十六进制、
            release_notes 的 en/zh 均非空；任一不满足整份拒绝
       └─ 多个来源都通过时取版本最新的清单；取包体时才用直连镜像：
            jsdelivr-apk（provider=direct）→ https://cdn.jsdelivr.net/gh/libai4hao/Mingji@release-assets/mingji.apk
            失败后回退清单指向的 GitHub 资产
       └─ 发现更新：每个版本只提示一次；用户选择后才下载 APK，
            校验大小、SHA-256、包名与签名证书，并检查目标系统 API 不低于 minSdk，通过后交系统安装器
```

- `Mirrors.PROVIDERS = {"github", "direct"}`：未知 provider 或缺 `https` 地址会让整份 `mirrors.json` 被拒并退回仅 GitHub。`direct` 条目带 `https` `manifest` 时可作为清单来源，但没有有效签名不会被采用（见上）；只有 `apk` 的条目照旧只供包体。
- 清单签名密钥：离线 ECDSA P-256 私钥由发布者保管，PKCS#8 PEM 的 Base64 只在发布工作流里作为 secret `MANIFEST_SIGNING_KEY_PKCS8_B64` 使用；`release.py sign-manifest` 生成 `release.json.sig`，`release.py verify-manifest` 用 `assets/update/manifest_keys.json` 中的公钥校验。`assets/update/manifest_keys.json` 的 `keys` 可列多把带 `id` 的公钥，轮换时先随版本内置新公钥、再用新私钥签名，旧公钥保留到不再需要为止。签名只防篡改，不防把一份更早的有效清单回放给客户端（“保留较新缓存清单”只保护已见过新版的客户端），已写入 [SECURITY](../SECURITY.md) 残余风险。
- 给人点的下载页（如必须浏览器执行脚本的网盘，或直接给 APK 的镜像页）不放进只跑自动解析的清单，而是独立列表：人工唯一维护处是 `docs/download-pages.json`，发布时由 `code/scripts/release.py verify-apk` 并入 `release.json` 的 `download_pages`；App 读到已发布清单后「关于」页与更新弹窗列出这些页面（更新弹窗显示“或从 <名称> 下载”），无清单缓存时退回 `assets/update/mirrors.json` 的 `downloadPages` 出厂兜底（只放本仓 Releases 页，不放会过期的单包地址）。
- 镜像分支与缓存：草稿公开后 `Publish release mirror` 工作流把通过 `verify-apk` 的 `mingji.apk`、`release.json` 与 `release.json.sig` 放进 `release-assets` 分支的同一个提交，一次推送后清理 jsDelivr 上三个地址的缓存，清单、签名与包体不会各自停在不同版本；同时把同一份清单与签名提交到 `docs/release.json` / `docs/release.json.sig`（仓库内快照）并用 `check_repository.py --generated` 核对契约与验签。换下载页后用 `release.py sync-pages --key <pem>` 回填并重签 `docs/release.json`，再触发同工作流刷新镜像分支与缓存。包体下载优先使用 `mirrors.json` 里的 jsDelivr 镜像地址（`release-assets` 分支的稳定 `mingji.apk`），失败后回退清单中的 GitHub 资产；下载中断后同一次下载的重试用 `Range` 续传（全部来源与重试都失败则清除部分文件），完整文件仍按大小、SHA-256、包名、版本与签名校验。
- 契约保护：`check_repository.py` 校验 `docs/release.json` 的 `tag`/`apk` 命名、`download_pages` 与 `docs/download-pages.json` 逐项一致（提示运行 `release.py sync-pages`）、`docs/release.json.sig` 存在且能用 `assets/update/manifest_keys.json` 验签，以及 `README.md` 与 `docs/readme/README.en.md` 中的手动下载链接与 `docs/download-pages.json` 一致。

