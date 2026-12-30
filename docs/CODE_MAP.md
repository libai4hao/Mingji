# 代码地图

本文是仓库的导航图：模块怎么分、一件事从系统到界面经过哪些文件、想改某个功能该从哪里入手。设计意图与不变量见 [ARCHITECTURE](ARCHITECTURE.md)，产品需求见 [PRD](PRD.md)，表与事件格式见 [DATA_MODEL](DATA_MODEL.md)，系统差异见 [COMPATIBILITY](COMPATIBILITY.md)，威胁模型见 [SECURITY](../SECURITY.md)，构建与提交约定见 [CONTRIBUTING](../CONTRIBUTING.md)。

当前基线：版本 `0.17.6`（versionCode 48，协议版本 `ProbeProtocol.VERSION = 42`、数据库版本 `MingjiStore.VERSION = 22`）。

## 1. 仓库总览

```
Mingji/
├── code/
│   ├── app/                    # 应用：界面、数据库、判定、导出、更新（Android application）
│   ├── core/probe/             # 以 shell 身份运行的探针（Android library，含 AIDL 与单测）
│   ├── core/adb/               # 无线调试配对、mDNS 发现与连接（Android library，含 libadb.so）
│   ├── core/util/              # 跨模块共享的小工具（Android library，含单测）
│   ├── third_party/libadb/     # libadb 原生库的来源、构建脚本与溯源记录
│   ├── scripts/                # 仓库契约与发布脚本（Python）
│   ├── gradle/                 # 版本目录 libs.versions.toml
│   ├── build.gradle.kts / settings.gradle.kts / gradle.properties
│   └── gradlew / gradlew.bat
├── docs/                       # 架构、产品、数据、兼容性、ADR、发布清单、多语言 README 与图片
├── .github/workflows/          # ci.yml（契约/单测/lint/构建）、release.yml（标签构建发布）、publish-release.yml（发布后刷新镜像分支/清单/缓存）
├── README.md                   # 中文主 README
├── CHANGELOG.md                # 变更记录（应用内英文更新说明来源于此）
├── CONTRIBUTING.md             # 贡献约定（中英）
├── SECURITY.md                 # 安全政策（中英）
├── NOTICE / LICENSE / .gitignore / .gitattributes
```

| 模块 | 构建 | 职责 | 单测 |
|---|---|---|---|
| `code/app` | Android application，`compileSdk=37.2`、`minSdk=30`、`targetSdk=36`、`arm64-v8a`、Java 17 | Compose 界面、规则判定、报告与统计、数据库、导出、更新、DNS 记录（VPN 服务）、应用管理协调 | `src/test`，Robolectric/JVM，728 例（含 2 例需 `MINGJI_BENCH=1` 才运行的基准：30 天合成基准与十万连接基准） |
| `code/core/probe` | Android library（`com.libai4hao.mingji.probe`），含 `IProbeService.aidl` | 独立进程 `mingji_probe` 以 shell（UID 2000）运行：系统信号采集、事件缓冲（含加密）、应用管理执行与回读 | `src/test`，248 例 |
| `code/core/adb` | Android library，含 `libadb.so`（`jniLibs/arm64-v8a`） | ADB 配对（TLS/SPAKE2）、mDNS 发现、本机 ADB shell 连接、回环端口与备用连接 | `src/test`，126 例 |
| `code/core/util` | Android library（`com.libai4hao.mingji.util`） | 跨模块共享的小工具：`ignoringFailure`（普通与接收者两种形式）、事件缓冲加密格式 `SpoolCrypto`（段密钥包装、AES-GCM 封解、格式常量） | `src/test`，7 例 |

测试合计 1109 例（CI 运行四模块的 `testDebugUnitTest`：`:app` 728 例、`:core:probe` 248 例、`:core:adb` 126 例、`:core:util` 7 例）；无 `androidTest` 仪器测试，真机行为靠人工验证，未验证清单见 [COMPATIBILITY](COMPATIBILITY.md)。

## 2. 三条主干链路

### 2.1 监测数据：系统信号 → 缓冲 → 数据库 → 报告/导出

```
ProbeMain（app_process 启动，shell）
  ├── AccessWatcher / AccessPolls / AppAccess       AppOps 访问（含前后台、屏幕状态、拒绝）
  ├── EventLogWatcher                              进程启动及启动原因（logcat event 标签，阻塞读取）
  ├── ConnectionWatcher / ProcNet                  连接表快照（默认 5 秒；采集档位可调 10/30 秒）
  ├── UidStates / ScreenStateWatch                 屏幕状态（显示回调 + 兜底轮询）与进程重要性
  ├── PerfettoTracer / BinderCalls / NetworkPackets Binder 调用与 Android 14+ 按连接流量
  └── AppOpsHistory / DiscreteHistory               系统保留的计数与逐条历史
        │ 写入
        ▼
EventSpool（/data/local/tmp/<包名>，按序号分段、JSON 行、epoch；段密钥与事件内容以 App 公钥加密）
        │  IProbeService.readEvents（AIDL 分页；app 侧 ProbeClient）
        ▼
MingjiSync.pullEvents（游标、epoch、lost 缺口、失败重试、SpoolDecryptor 解密）
  + 系统历史（readDiscreteHistory / readHistoricalOps）→ MingjiStore
        ▼
MingjiStore（mingji.db，版本 22，含 daily_agg 按天汇总、day_coverage 按天观测覆盖与 hour_summary 小时摘要缓存）→ ReportBuilder / Activity / TimelinePages / SystemShare / DomainNames
        ├── MonitorController.state（UiState.ledger / activity / live）→ Compose 界面（含 HomeCards.EarlierTrendCard）
        └── LogExport（ZIP：timeline.csv、raw/*（含 daily_counts.csv、day_coverage.csv）、sessions.csv、summary.md、app/profile.json…）
```

### 2.2 启动、连接与恢复

```
MingjiApp.onCreate → 预热 MonitorController
MonitorController.startMonitor / resumeInterrupted
  ├── access/AccessMethod：WIRELESS（核心是 core/adb 的 AirModePairingManager）、NETWORK（NetworkAdb）、SHIZUKU（ShizukuShell/ShizukuShellService）、ROOT（RootShell）
  ├── ProbeLaunch（shell 命令启动 app_process，包名校验）
  ├── ProbeClient（校验探针 Binder 的 EXTRA_UID/EXTRA_SOURCE/EXTRA_UPDATED_AT/协议版本，不阻塞主线程：goAsync + 单 worker；单向 attach 交出一次性 AppToken，收到 shell UID 的 TOKEN_HELLO 回调后才采用、再校验 protocolVersion 并 linkToDeath；已采用的 Binder 在死亡前不被新 offer 顶替；若应用因 3 秒内没等到问候而丢弃了这次 attach，它会在下次启动监测时留下 reoffer 文件，监测端收到后先放弃旧 token 再无条件下重新 offer）
  └── 会话与状态：ResumeReceiver / ResumeRules、MonitorStartRules、MonitorNoticeRules、MonitorRefreshRules、MonitorWindows
```

### 2.3 应用管理：用户确认 → 探针执行 → 回读 → 记账

```
AppManagePanel / AppAccessScreen / AppBackgroundScreen / RestrictionScreen
  → MonitorController.manage() / appAccess() / background()
     （先确认监测在运行，否则返回 NO_MONITOR；管理锁内执行）
  → IProbeService（ProbeService.kt）→ 校验 enforceOwner()
      ├── AppAccess.kt（停用/启用、权限与 app-op 改动、批量控制、网络防火墙、后台限制）
      ├── SystemRemoval.kt（所有用户卸载预装应用，含先移除更新回退）
      ├── PackageDump / PackageApks / PackageInventory / PackagePermissions / PackageProtection / PackageEnabledChange
      ├── BackupIntegrity / PackageApks（卸载备份生成与恢复校验）
      └── Shell.kt / ShellContext.kt / SystemRemoval 的 pm 回落
  → 回读系统状态 → MingjiStore.user_action（含每次尝试的结果、身份、范围与原文）/ package_event → OwnedChanges / ManageLogScreen / Freezes / Restricted / UI 文案
```

## 3. `code/app` 地图

包根：`code/app/src/main/java/com/libai4hao/mingji/`。

### 3.1 入口、生命周期与通知

| 文件 | 职责 |
|---|---|
| `MingjiApp.kt` | Application：装配偏好、数据库、DNS、控制器；`onCreate` 在 IO 线程预热 `controller`，记录 `controllerBuiltMs`（写入诊断） |
| `MainActivity.kt` | 唯一 Activity：Compose 页面栈与路由（见 3.6）、3 秒前台实时刷新、首次设置门禁、启动时更新检查与弹窗 |
| `MonitorController.kt` | 核心协调器（1624 行）：事件同步、会话、配对与连接、诊断、导出入口；对外暴露 `state: StateFlow<UiState>` 与动作；`setRange`/`selectSession` 先本地重建再后台刷新，连续点击按版本号合并，无变化刷新不重建，并记录范围切换等锁/重建、详情构建与首个报告可用耗时。同步锁与重建统计由 `MonitorSyncState` 持有；忙/等待/问题、网络端点检查与通知运行时状态由 `MonitorLifecycle` 持有；启动/恢复/停止编排委托给 `MonitorSessionFlow`，报告重建与通知展示委托给 `MonitorReportFlow`/`MonitorNoticeFlow`，应用管理编排委托给 `MonitorManageFlow` |
| `MonitorSyncState.kt` | 从控制器拆出的同步状态：串行化拉取与重建的 `Mutex`、清理与重建时间/耗时/次数、待实时拉取标记、正在滚动的时间线集合 |
| `MonitorLifecycle.kt` | 从控制器拆出的生命周期状态：忙/等待恢复计数/最近问题（`StateFlow`）、网络 ADB 端点检查（`StateFlow`）与重试任务、通知运行时状态（开始展示的会话、中断通知标记、应用前台、通知更新间隔）与后台通知更新任务 |
| `MonitorSessionFlow.kt` | 从控制器拆出的会话生命周期编排：按无线/网络/Root/Shizuku 启动、恢复中断的会话、网络端点检查与重试、停止与强制结束；通过回调把会话开合、通知刷新与报告重建交给控制器 |
| `MonitorReportFlow.kt` | 从控制器拆出的报告构建：`ReportBuilder`、位置提供方名单、范围/会话选择、窗口与覆盖计算（`coverages` 一次读出全部会话所需的 `monitor_event` 再按会话切片）、同步锁内的范围重建与会话切换即时展示（`shownRange`/`shownSelected`、`needsBuild` 与相对上次构建的 `dataChanged`；`local.detailWanted` 为真时只建一次完整报告，卡片、总览曲线与通知数字从其时间线派生；否则只建摘要报告与总览曲线；屏幕不是当前会话范围时，运行中监测卡用开放会话摘要报告并按 60 秒缓存复用，见 `MonitorRefreshRules.liveCacheReusable`）、详情与导出报告、通知用会话报告（优先复用当前摘要/明细报告，否则 `summaryOnly` 轻量构建） |
| `MonitorNoticeFlow.kt` | 从控制器拆出的通知展示：常驻/摘要/提醒开关、`showIndicator`、中断与停止通知、后台通知更新任务（只拉探针事件，`history=false`；仅在有新事件或前台重建过报告时重建摘要）、提醒去重与摘要刷新；摘要与提醒只用 `summaryOnly` 的会话报告（不算分组、趋势、用户操作，不合并段） |
| `MonitorPackageCatalog.kt` | 从控制器拆出的包目录缓存：监控运行时的包/模块列表读取、`shell_packages.json` 原子写入、旧列表兜底、60 秒新鲜度与 UID 归属重建 |
| `MonitorManageAnswers.kt` | 从控制器拆出的应用管理判定：管理回复的 output/vendor 保留、丢失回复后的回读判定（`lostFailure`/`lostAnswer`，`enabled` 按数值读取，缺字段判 `UNVERIFIED`）、root 路径的命令校验与结果核对（同样按数值读取 `enabled`，按动作校验所需字段） |
| `MonitorManageFlow.kt` | 从控制器拆出的应用管理编排：动作是否可做、卸载前备份、经探针执行（按连接方式选 root/shell）、丢失答复回读与每次尝试审计；管理锁、包状态与刷新回调仍由控制器持有 |
| `MonitorStartRules.kt` / `MonitorNoticeRules.kt` / `MonitorRefreshRules.kt` / `MonitorWindows.kt` / `ResumeRules.kt` | 从控制器拆出的纯判定：启动与恢复、常驻通知文案、刷新/清理节奏（含开放会话报告缓存 `LIVE_CACHE_TTL_MS = 60s` 与 `liveCacheReusable`、无变化刷新是否仍要重建的 `reportNeedsBuild`）、时间窗口、恢复触发；`Components.kt` 的 `RangeSwitchProgress` 在切换超过 300 ms 时显示细进度条 |
| `MonitorNotice.kt` / `MonitorNotificationService.kt` | 监测常驻通知（时长、摘要、停止按钮）、提醒通知、通知权限与点击路由 |
| `ResumeReceiver.kt` | 接收 `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`，按 `ResumeRules` 恢复未结束会话 |
| `PairingTileService.kt` | 快捷设置磁贴：触发配对引导/输入面板 |
| `AppPreferences.kt` | 主题、语言、引导完成、隐藏最近任务等偏好 |
| `Footprint.kt` | 探针进程资源占用（PSS、CPU、运行时长）模型与解析；探针诊断接口返回 |

### 3.2 `access/`

| 文件 | 职责 |
|---|---|
| `AccessMethod.kt` | 四种启动方式（WIRELESS/NETWORK/SHIZUKU/ROOT）的枚举与启动抽象 |
| `RootShell.kt` | root shell 启动探针；应用管理在 root 身份下经 `asRoot` 执行 |
| `ShizukuShell.kt` / `ShizukuShellService.kt` | Shizuku 状态探测与 shell/root 通道；`ShizukuShellService` 是 Shizuku 拉起的小型辅助服务（AIDL：`aidl/.../IShizukuShellService.aidl`） |

### 3.3 `data/`：存储、同步、报告与判定

| 分组 | 文件与职责 |
|---|---|
| 存储 | `MingjiStore.kt`（SQLite 表结构 v22、迁移、查询、写入、清理，实现 `MingjiStorage`；v16 建 `daily_agg` 并从现存 `access` 回填，v17 给 `daily_agg` 加 `system_count`/`system_background`（`oldVersion == 16` 时 `ALTER TABLE` 并从现存 `source='system'` 行回填；更早的库与新建库在 `createDailyAgg` 的建表语句里直接带上两列）并建 `day_coverage`，v18 的 `addGapStretches` 幂等补 `monitor_event.until_t` 与 `day_coverage.calls_gap_ms`（`INTEGER NOT NULL DEFAULT 0`），v19 的 `createHourSummaryTables` 建 `hour_summary`/`hour_summary_built`/`hour_dirty`/`meta_text` 并实现小时摘要版本、脏小时、读取与替换，v20 的 `addCoverageRuleVersion` 给 `day_coverage` 加 `rule_version INTEGER NOT NULL DEFAULT 1`，v21 的 `createAccessSpanIndex` 给 `access` 加部分索引 `access_span (uid, end_t) WHERE end_t > t`，v22 的 `addHourDirtySeq` 给 `hour_dirty` 加 `seq INTEGER NOT NULL DEFAULT 0`（重建在事务外计算后用该序号校验，计算期间被写入则保留脏标记）；`insertAccess`/`insertCall`/`closeSession` 按记录起点/终点两侧 65 秒（关闭会话按整段跨度）标 `hour_dirty`，重复被 `INSERT OR IGNORE` 忽略的调用不标；同步离散历史与事件页经 `MingjiStorage.writeBatch(db) { ... }` 在同一事务内由 `HourDirtyBatch` 收集脏小时、提交前多值写入一次，失败或未提交时随事务回滚并丢弃（调用方无法漏 flush/discard），单条写入立即标脏；`rebuildHourSummary` 先在事务外读明细并算摘要，再在短写事务核对 `hour_dirty.seq` 后写缓存、标已建并清脏标记（计算期间又被写过则放弃并保留脏标记，返回 false；`hour_dirty.seq` 在重建或清理删行后从 1 重新计数、不单调，前后相等依赖单 `ReportBuilder` 串行重建且清理不跨正在重建的小时这一前提，代码注释已写明）；`connectionsRevision()`、`dailyRevision()`、`dataRevision()` 与 `dnsRevision()` 由 `TableRevisions`（`TableRevisions.kt`，原子计数）持有，批内标记按打开批次的线程归属：`writeBatch` 内本线程写入在提交后递增、回滚不递增，批外或别的线程写入在语句完成后立即递增；`connectionsRevision` 随含 `insertConnection` 的写入与 `prune` 删了 `connection` 行递增，`dnsRevision` 只在 `prune` 删了 `dns` 行（可能重排 rowid）时递增、追加不加，`dataRevision` 随各类写入与 `prune`、`pruneDaily` 删除行递增；`latestConnectionTime()` 取 `connection` 最新 `t`（空表 `Long.MIN_VALUE`，接口默认 `Long.MAX_VALUE`），供 `ReportBuilder` 缓存按 uid 合并后的连接会话并判断缓存是否已覆盖最新连接；嵌套 `writeBatch` 在取得事务后被拒绝且不扰动外层批次；`rebuildHourSummary` 在事务内校验后写缓存与清脏标记；`hourSummaryRows` 委托独立文件 `HourSummaryCache.kt` 的 `HourSummaryCache` 按小时缓存未变脏小时的已解码行（标脏、替换/重建、重置、清理时失效，epoch 防并发回填旧值），按权重（`1 + events.size + deniedEvents.size`）由兼容属性 `MingjiStore.hourSummaryCacheBudget`（默认 20000，转发给缓存）限预算、超限先淘汰本次请求范围之外的小时（按时间最早优先），仍超限再淘汰范围内最早小时；`hoursWithRows` 一次查询列出指定范围内有明细行的小时，`markHoursBuiltEmpty` 在单个 `database.transaction` 内复查空小时、按 200 个一组写 `hour_summary_built` 并清对应 `hour_summary`/`hour_dirty` 与缓存；`uids` 只按窗口内访问/调用列调用方，`forEachAccess` 只从窗口开始处靠 `access_span` 回看仍跨入窗口的长记录并按原顺序合并，`forEachAccessSpanningBefore` 给出起点早于上下文但仍跨入上下文的长会话行；`forEachLookupAfter(afterRowId, from)` 按 rowid 增量读起点不早于 `from` 的行，`rcode = 0` 才构造 `Lookup`（负应答与隐藏 uid 也推进游标，不回看上限，供报告域名索引增量追加，返回扫描到的最大 rowid）；`prune` 一并删起点早于截止小时的小时缓存，并按表统计删除行数：只有删了 `access`/`call`/`hour_summary` 行才清解码小时缓存，删了 `connection`/`dns` 行才递增对应修订号，删了任意行（含只删了 `hour_summary` 行）才递增 `dataRevision`（每小时跑一次、什么都没删的清理不再让下一个报告冷读）；`MonitorEvent.until` 读写 `until_t`，`dayCoverage`/`saveDayCoverage` 带 `calls_gap_ms`，`insertAccess` 插入后同步累加（`recordDaily` 按 `source` 分出系统历史部分）、`dailyCounts` 查询、`dayCoverage`/`dayCoverageDays`/`saveDayCoverage`（`day > frozenThrough` 覆盖、否则只插缺行）、`pruneDaily` 同界删 `daily_agg` 与 `day_coverage` 保留 180 天，`dailyRevision` 在写入早于今天的日合计（`recordDaily` 的日期小于今天）或 `pruneDaily` 删除旧行时递增、写今天的行不递增，供趋势缓存校验；打开前把更新版本的库文件连同 WAL 等以移动日志方式改名为 `mingji.db.kept-vN`，`onDowngrade` 不再清表，无法安全移开时抛 `DatabaseUnavailableException`，`MingjiApp` 停用控制器并在界面显示无法打开记录的说明页；成功移开后记住旧库文件名，记录打开后弹窗提示一次旧记录仍保留；`onOpen` 打开数据库时查一次实际 `PRAGMA journal_mode` 并以 `MingjiStore` 标签写 info 日志 `database journal mode: <模式>`（仅在构造时显式启用 WAL，`onOpen` 不改模式，探测失败记 `?` 且不影响打开））；`HourSummary.kt`（`HourSummaryRow`/`HourSummaryEvent` 模型、事件串单次扫描编解码、`hourOf`，以及由规则类别/操作/调用/`recordedAs`、`checkedOps`、`activeOnlyOps`、`callConfirmedOps`、白名单 JSON 与定位提供方 salt 生成 SHA-256 `version`（当前口径版本 `v20`））；`HourSummaryCache.kt`（`HourSummaryCache` 解码行缓存：锁、epoch、权重预算与按小时读取/淘汰逻辑；`HourDirtyBatch` 打开中的脏小时集合，记录打开批次的线程，`isActive`/`hold`/`flush`/`discard` 只认 owner 线程、`begin` 拒绝覆盖他人批次，非 owner 线程的写入直接落库、不会被别人的批次回滚带走，由 `MingjiStore.writeBatch` 统一 begin/flush/discard（begin 在 try/finally 保护内）；`MingjiStore` 保留 `hourSummaryCacheBudget` 兼容属性转发给缓存）；`TableRevisions.kt`（`TableRevisions`：连接、日合计、数据、DNS 四个 `AtomicLong` 修订号与线程局部的批内标记——`beginBatch` 打开并拒绝同线程嵌套，批内写入只置标志，`commitBatch` 在事务提交后统一递增，`discardBatch` 只丢弃标志；批外或别的线程写入立即递增）；`DailyAgg.kt`（`daily_agg` 行/整日合计模型（含 `systemCount` 与 `monitoredCount`、`Total.monitoredCount`）、本机日界 `dayOf`、`unattended` 口径、按天汇总 `summarize` 与取此前整日 `earlier`、`KEEP_DAYS = 180`）；`DayCoverage.kt`（`day_coverage` 行模型（含 `callsGapMs`、`ruleVersion`）；纯函数 `compute`：对整段作一次 `ObservationQuality.over` 推导，按本地日切分 `ACCESS`/`CALLS`/`BYTES` 三源的 OK 时段得 `covered_ms`、`calls_ms`、`bytes_ms`，再遍历 `traceGapSpans` 按本地日界切分累加 `calls_gap_ms`，`trace`/`proc`/`lost` 通知按通知时刻本地日计数；`dueRows`：`cutoffDay` 之后逐日重写、遇到没监测的日子写 0，`cutoffDay` 及之前只补缺行、已冻结的行不重写，更早无数据的日期不写行）；`SpoolDecryptor.kt`（Android Keystore RSA-2048 `mingji-spool-key` 私钥解段密钥，16 段 LRU 缓存，提供 `publicKeyBase64` 给探针）；`MingjiStorage.kt`（控制器、同步、报告与导出使用的存储接口，含 `dailyCounts`/`pruneDaily`/`dayCoverage`/`dayCoverageDays`/`saveDayCoverage`、小时摘要接口、`forEachLookupAfter`/`dnsRevision` 与 `forEachAccessSpanningBefore`/`rebuildHourSummary` 默认实现（默认未知/不支持，供内存假实现回退原始路径）、`writeBatch`（批内标记与脏小时按调用线程归属）默认实现、连接/日合计/数据修订号接口；测试用内存假实现驱动流程）；`MonitoringPreferences.kt`（监测白名单持久化，与探针共享格式）；构造时 `setWriteAheadLoggingEnabled(true)` 显式启用 WAL（2026-12-30 真机对照见 PERF-NOTES），`onOpen` 只记录实际 `PRAGMA journal_mode`（探测失败记 `?`） |
| 同步 | `MingjiSync.kt`（从探针拉事件、游标与 epoch、漏读 `lost`、失败重试；分页 `keys` 取段包装密钥，遇 `enc` 用 `decoder` 解密，无密钥/解不开按 lost 计 1 且每页只报一次失败、游标继续前进；损坏或乱序事件单条上报并回滚，同页其余事件继续同步，`more=true` 但游标未前进时上报并保留游标待下次重试；系统逐条历史分页区分成功／不支持／失败／不完整，失败保留读取时间重试并上报诊断，不支持则不再请求；分时段计数写入；`syncHistory` 可单独同步系统历史，供刷新先显示 spool 新事件） |
| 报告与统计 | `Report.kt`（`ReportBuilder`、`categorySummaries`、排行与时间线数据，`earlier` 由此前整日 `daily_agg` 合计填充，按本地日期与 `dailyRevision` 缓存；connections 由 `forEachConnection` 流式读入，只留各应用连接；域名索引由 `namesFor` 按 `MingjiStorage.dnsRevision()` 与窗口起点（含 6 小时回看）缓存 `DomainNames.Collector` 与已建 `DomainNames`（最多 2 个窗口起点，`clearGroupCache()` 清空）：修订号不变时只经 `forEachLookupAfter(lastRowId, windowStart)` 增量读追加行（`rcode = 0` 才构造 Lookup，负应答只推进游标）并入缓存，有新行才重建索引，修订号变化或换窗口起点时从头读，不支持修订号的存储每次 `forEachLookup` 全读（`readNames`）；增量读取与 `Collector` 更新由独立的 `namesReadLock` 串行、不占 `namesCacheLock`，`clearGroupCache()` 只递增 `namesCacheGeneration` 并清表、不等待进行中的读取，读取期间被清掉的新条目只供该次报告、不回填缓存（代号不一致不写入）；读取返回后复查 `dnsRevision()`，若读取期间 `prune` 提交（删行或 rowid 重排）则放弃本次结果并从新修订号从 0 重读；单小时重建 `computeHourRows` 一次读整点两侧上下文的跨界会话、窗口访问与调用（固定 4 条查询：`forEachAccessSpanningBefore`、`forEachAccess`、`forEachCall`、`uids`），在内存按 uid 分组后仍逐个 uid 交给 `classify` 并归并（结果与逐 uid 读取一致），只有单小时路径这样批量读，按天分片的 `rawBuckets` 回退仍逐 uid 读以限制内存；`report(..., summaryOnly = true)` 只建通知摘要与提醒读取的部分：真实存储 `supportsHourSummary` 时，完整自然小时读 `hour_summary` 缓存（小时摘要构建状态由 `HourSummaryBuilder.kt` 的 `HourSummaryBuilder` 持有：重建锁、后台队列与 worker 标志、60 秒失败冷却表与 `mingji-hour-summary` 后台线程，由 `ReportBuilder` 注入 `computeHourRows` 与 `onHourBuildFailure`，`prepare(fromHour, toHour, version)` 校验规则/白名单/定位提供方版本：已建且未脏的完整自然小时直接读 `hour_summary`；缺失或脏小时先用 `hoursWithRows` 一次查询，经 `markHoursBuiltEmpty` 在写事务内复查并将无明细的小时标为已建跳过；不超过 4 个时逐个经 `MingjiStore.rebuildHourSummary` 在事务外读明细、算摘要，再用短写事务核对 `hour_dirty.seq` 后写缓存并清脏标记；超过 4 个（规则、排除规则或定位提供方变化使整批失效）时同步建最新一小时，其余排队由后台守护线程 `mingji-hour-summary` 按新到旧逐小时重建（取摘要锁、小时之间让出 5 ms），单个小时重建失败（同步或后台）均捕获、经 `onHourBuildFailure` 记诊断并在 60 秒内不再重试，未建好的小时回退原始记录；首尾不满一小时的部分与未就绪的完整小时按与建缓存相同的两侧 65 秒上下文从原始记录现分类，连续未就绪的长块按 24 小时分片避免整窗驻留，小时上下文经 `forEachAccessSpanningBefore` 补入起点更早但仍跨入上下文的长会话作只匹配不计数上下文），由行内事件重建 `frequent`/`frequentLow`/`frequentDenied` 峰值与 `SystemShare` 槽位补充得出 `Report.notice`，与全量报告的 `NoticeSummary`/`apps`/`attention` 等一致；`overview = true` 时再补齐首页与摘要视图需要的 `groups`、`earlier`、`collection`（`ObservationQuality.over`）、`latestNetwork` 与供 `Activity.of` 计算的合成事件 `summaryEntries`，不建明细时间线；`overview = false` 时不建分组、类别合计、趋势、用户操作与观测质量（`collection`），并跳过 `lookups` 读取（连接先按地址归并再贴标签，`destinations` 按原始地址计数，其他摘要字段不变），内存假实现回退原始分类路径；`report(...)` 的全量报告与原始回退逐 uid 读取时（`uids` 只列窗口内调用方，`forEachAccess` 只从窗口开始处经 `access_span` 回看仍跨入窗口的长记录）对全量报告也先补起点早于 `from`、仍跨入 `from - PAD_MS` 的长会话作只匹配不计数上下文，计数时滤掉起点早于 `from` 的行；`Report.withNotice` 在同一份完整报告上附 `notice`，供 `MonitorReportFlow` 只建一次完整报告时复用；“符合预期”标记在读取时过滤；`report(from, to, reuseGroups, summaryOnly, coverage)` 用调用方给的会话覆盖区间（`MonitorReportFlow.build` 传已为图表算好的 `spans`；未传如导出时按重叠会话由 `watchedWithin` 现算）经 `ObservationQuality.over` 得出 `Report.collection`）；全量报告以 `SummaryBucket(storeEvents = false)` 直接累加计数、不再为每条访问/调用构造 `HourSummaryEvent`，峰值由原始记录算 `PeakSet`（`peakEvents` 先按类别总次数过滤，低于阈值提前返回）；全量与摘要路径分别产出统一的 `AppFacts`（每应用桶、已合并会话的 `NetItem`、峰值），由同一个 `assemble()` 生成并按 `APP_ORDER` 排序 `AppSummary`（类别次数并列按类别名，应用并列按 uid/包名稳定排序）；`reportConnections` 按起始时刻与 `connectionsRevision()` 缓存按 uid 合并后的连接会话（最多 4 个起点，修订号不变时复用同一窗口或已覆盖库内最新连接且结束更晚的实时窗口，`clearGroupCache()` 清空；标签仍按当前域名与规则重贴），`summaryOnly`/全量重建共享同一份合并结果；摘要路径按时间顺序合并首部零头小时、完整小时与尾部零头小时；`HourSummary.kt`（小时摘要模型与版本）；`Notice.kt`（`NoticeSummary.of` 优先取 `Report.notice`，否则由 `Activity.of` 计算）；`Activity.kt`（按时间槽的活动与关注命中）；`Behavior.kt`（分桶计数）；`TimelinePages.kt`（分页时间线索引）；`Segments.kt`（重复记录折叠成行为段）；`Overlap.kt`（同一动作的调用与 AppOps 记录合并：按应用/类别分桶，桶内预计算前缀最大结束时间并对调用二分定位第一个可能重叠的访问，访问按开始时间稳定排序，输入顺序不影响结果）；`Coverage.kt`（会话覆盖时长、心跳中断、trace/proc 缺口判定；`profile` 与 `epoch` 通知不参与判定；缺口只单独计数，不扣时长；健康行优先显示真实中断）；`ObservationQuality.kt`（统一观测质量模型，阶段 B 建、阶段 C 起读取缺口区间，纯函数不建表：`Source`（ACCESS/CALLS/BYTES/CONNECTIONS/PROCESS_STARTS）× 时间段 × `Status`（OK/GAP/OFF/UNKNOWN）；`over(from, to, coverage, profileBefore, notes)` 把会话覆盖区间与 `profile` 通知切成基本段：档位采了的源为 OK，监测在跑但档位未采为 GAP，未被会话覆盖为 OFF，档位 id 不认识时只有 CALLS/BYTES 为 UNKNOWN；带 `until`（`until > t`）的 `trace`/`proc` 缺口通知经 `breakSpans` 裁剪合并成区间，切断相应源的状态段（`trace` 断 CALLS+BYTES，`proc` 断 PROCESS_STARTS；档位未知时段仍为 UNKNOWN），不带 `until` 的只按窗口计数（`traceGaps`/`procGaps`）；`Quality.traceGapSpans` 为调用追踪缺口区间与「档位采了调用追踪或逐包字节的已覆盖时段」的交集，供 `DayCoverage` 累加 `calls_gap_ms`；`Quality.watched`（ACCESS 为 OK 的时长）、`missing`/`unsure`/`leftOut` 供报告、首页未采集提示、导出、处理之后、更新后变化与 `DayCoverage` 读取；`ObservationQualityTest` 含与旧 `CollectionGaps` 全窗口口径的随机对照）；`SystemRecord.kt` / `SystemShare.kt`（系统记录去重与合并口径；`SystemShare.sortByTime` 已有序时直接返回，摘要只为系统槽位覆盖的 (应用, 类别) 构造合成事件）；`AppProfile.kt`（系统报告的应用档案） |
| 规则 | `AccessRules.kt`（加载 `access_categories.json`、类别匹配，按采集档位生成探针配置）；`CollectionProfile.kt`（采集档位：详细/标准/省电，决定调用跟踪、逐包字节与连接表间隔）；`AttentionRules.kt`（加载 `attention.json`、关注项判定与阈值）；`AccessIndex.kt`（按应用与类别的时间索引，加速“系统记录是否伴随调用”判定；含 `CallIndex` 供 `callConfirmedOps` 二分查找附近同类调用） |
| 证据 | `Evidence.kt`（四档 `reported`/`inferred`/`partial`/`unobserved` 与界面/导出口径） |
| 应用管理 | `AppManagement.kt`（`ManageAction` 枚举、可执行性判断、保护名单与角色判断）；`Restrictions.kt`（联网、待机分组、省电豁免、后台 app-op 限制及回读状态）；`NetworkManagement.kt`（重启后重建用户选择的防火墙规则）；`SpecialAccess.kt` / `PermissionOverview.kt` / `PermissionGroups.kt`（特殊权限、权限概览与分组）；`OwnedChanges.kt`（“我改过的”只列已回读生效的项）；`ChangeAudit.kt`（把 appAccess/后台/联网的请求与回读答复变成 `user_action` 审计行，读请求不写）；`UpdateWatch.kt`（更新基线快照、版本/重装/降级判定、更新前后新类别/后台行为/域名的对比，更新前后是否有覆盖读 `ObservationQuality.watched`）；`SplitAttention`/`Report.expected`（把已标记为符合预期的关注项与提醒分开）；`AfterAction.kt` + `EffectsRules.kt`（“处理之后”：取仍生效的限制类改动，按前 7 天与改动之后两窗比较次数，覆盖取 `ObservationQuality.watched`，规则依赖的源有缺口或不可判标不完整，覆盖不足不下结论，`op_history` 不参与）；`Freezes.kt` / `FreezeWatch.kt`（自动停用回读与重冻结看护；自动重冻尝试成败均写审计，应用存在晚于最近冻结的未确认解冻尝试时跳过自动重冻）；`SessionBook.kt`（会话开合与改动计数） |
| 备份 | `AppBackups.kt`（应用外部目录 `backups/<包名>/` 的 APK 备份与身份清单）；`BackupApks.kt`（探针列出的单个安装信息模型） |
| 导出 | `LogExport.kt`（ZIP 组装：timeline.csv、raw/*（含 expectations.csv、app_updates.csv、daily_counts.csv（加 `system_count`/`system_background`）、day_coverage.csv（加 `calls_gap_ms`、`rule_version`）、monitor_events.csv（`time,time_ms,until,until_ms,state,reason`））、sessions.csv、summary.md、app/profile.json、README.txt、诊断文件；`summary.md` 的「未采集」段标题为 “What was left out of this window”，调用追踪/逐包字节文案含“档位未开启或中途中断”，带起止的缺口在导出中画成区间、无起止的只列次数，并说明 `day_coverage` 为整机表、单应用导出不过滤；`ExportMode.ARCHIVE`/`SHAREABLE`：可分享版清空或脱敏域名、地址、user_action.detail，去 profile 同签名/同 UID 列表，诊断由控制器换成 `pairing-state.txt`/`monitor-summary.txt`）；`Csv.kt`（RFC 4180 与公式注入防护） |
| 网络与域名 | `NetworkUsage.kt`（系统按 uid 流量统计）；`TrafficCache.kt`（按窗口缓存每 uid 流量读取 60 秒，最多 4 个窗口：活跃窗口的结束时间向下取整到分钟，已结束的固定窗口保留精确结束时间）；`NetCorrelation.kt`（连接与访问的时间关联）；`DomainNames.kt`（同一 uid 的连接匹配此前域名查询；`Collector` 逐条喂入查询、只留 `uid >= 0 && rcode == 0` 的应答，每个地址桶按应答时间稳定排序，与整表构造等价；`index()`/`build()` 返回映射与列表的拷贝快照，之后向 `Collector` 追加查询不会改动已建 `DomainNames`） |
| 分类与排序 | `AppKinds.kt`（third_party/preinstalled/system_app/system）；`AppListOrder.kt`（应用列表筛选与排序规则）；`PackageOwners.kt`（仅在 UID 唯一归属时解析包名；`packagesOf` 在可见列表与目录列表对象未变时复用合并结果）；`Notice.kt`（通知摘要与关注提醒去重键） |
| `daily_agg` 关联 | `DailyAgg.kt`（见上行存储组）；`HomeCards.EarlierTrendCard`（首页关注卡后的「更早趋势（按天汇总）」卡，显示 `Total.monitoredCount` 即监测期间观测到的次数）；`LogExport` 写 `raw/daily_counts.csv`；`ReportBuilder` 的趋势缓存按本地日期 + 时区 + `store.dailyRevision()` 校验，`clearGroupCache()`（排除规则变化）一并清空 |
| `day_coverage` 关联 | `DayCoverage.kt`（见上行存储组，整段作一次 `ObservationQuality` 推导）；`MonitorReportFlow.rebuild()` 每小时清理时先调用 `summariseCoverage(now)`（读会话与一次 `monitorEvents`、`lastMonitorEvent(COLLECTION_CHANGED, from)`，写 `day_coverage`），成功后才 `store.prune` / `store.pruneDaily(DailyAgg.dayOf(daysEndingToday(now, 180)))`，失败经 `note` 记入诊断并照常推进 `prunedAt` 下小时重试；`LogExport` 写 `raw/day_coverage.csv` 并在 `summary.md` 说明 |

### 3.4 `dns/`（可选域名记录）

`DomainCapture.kt`（用户开关与授权状态持久化，暴露前台服务与暂停状态流）、`DomainVpnService.kt`（仅承载 DNS 的本地 VPN 前台服务，UDP/TCP 转发与记录；上游与策略跟随系统默认网络并监听默认网络变化；Android 要求加密 DNS 或候选网络隐私状态冲突时撤下隧道并保持前台服务与网络监听；回到应用或排除项变化时重新读取系统网络状态并原地重判；读线程退出由上报与延时重建检查共用同一记账入口（`ReaderExitWatch`，按 generation 去重，连续快速退出熔断，意外退出后 1 秒内不重建，等待由显式延时任务到期触发），存活超过 5 秒的隧道关闭时清零连击，兜底网络复查按屏幕状态动态调度（亮屏 5 秒 / 息屏 30 秒），TCP 重传/超时定时器只在有 TCP 连接时运行（新连接唤醒）；最后落库交后台 flusher 线程，停止后 `record()` 不再入队；回灌队列满时一次合并并按最新截断到 4,096 项）、`DnsPacket.kt`（IPv4/UDP/DNS 报文解析与构造）、`DnsTcp.kt`（发往本机内核的 TCP 终点）、`DomainUpstream.kt`（上游 DNS 选择与 Private DNS 策略判定：默认网络优先，无默认网络时按 validated/Wi‑Fi 顺序兜底，候选网络隐私状态冲突时暂停，返回 `Decision`）、`DomainNotice.kt`（域名记录独立通知，标题区分记录中与已暂停，内容含暂停与等待网络状态；状态选择纯函数；持续失败停止服务后另发可划掉的“域名记录已停止”通知，重新开始或停止记录时清除）、`DomainRecordingNote.kt`（设置页域名记录说明的状态选择与优先级）、`DomainResume.kt`（重启/更新后是否自动启动前台服务）。

### 3.5 `update/`（更新与分发）

`Updates.kt`（读取 `release.json` 与同目录 `release.json.sig`，每个来源先 `ManifestSignature.verify` 对原始字节验签、失败跳过；再校验 tag/版本/包名/APK 名/大小/SHA-256；带 `https` `manifest` 的 direct 镜像条目在前、GitHub 兜底；最多每 6 小时自动检查一次，可关闭；下载、校验、交系统安装器；持有已发布下载页列表）、`ManifestSignature.kt`（`ManifestKey`、内置公钥 `assets/update/manifest_keys.json` 解析、`mingji-manifest-v1/key_id/Base64 DER` 签名文本解析与 `SHA256withECDSA` 验签/签名）、`Mirrors.kt`（解析 `assets/update/mirrors.json` 的 `mirrors` 与 `downloadPages`、`release.json` 的 `download_pages`、白名单 `PROVIDERS = {"github", "direct"}`、合并发布页与出厂兜底）、`VersionComparator.kt`（SemVer 2.0 比较）。

### 3.6 `ui/`（Compose 界面）

三个顶层标签：`Tab.MONITOR`（监测）、`Tab.APPS`（应用）、`Tab.SETTINGS`（设置），由 `Tabs.kt` 的 `TabScaffold` 绘制。首次启动未完成引导时由 `SetupScreen` 占据根层；完成后页面栈路由在 `MainActivity.kt`：`app:`、`apex:`、`access:`、`log:`、`group:`、`attention:`、`settings:`、`theme`、`language`、`app-sort`、`spool`、`sessions`、`profile`（采集档位）、`export`、`export-app:`、`profile:`、`background:`、`restrictions:`、`about`、`licenses`、`notice:`、`pairing`、`pairing-options`、`pairing-code`、`network-adb`、`monitoring-exclusions`、`network-management`、`permission-overview`、`special-access`、`owned-changes`。通知点击可携带 `ROUTE_MONITOR` 或 `ROUTE_ATTENTION*` 直达（`MonitorNotice.kt`）。

| 页面/区域 | 文件 |
|---|---|
| 首次设置与配对 | `SetupScreen.kt`、`PairingScreen.kt`、`PairingOptionsScreen.kt`、`PairingCodeScreen.kt`、`PairingCodePad.kt`、`PairingGuideAnimation.kt`、`PairingTilePanel.kt`、`NetworkAdbScreen.kt` |
| 监测标签（首页） | `HomeScreen.kt`（总览与范围切换）、`HomeMonitorStrip.kt`（监测状态卡/会话条）、`HomeCards.kt`（中断/服务/关注卡）、`ActivityChart.kt`（曲线与热力图）、`Timeline.kt`（时间线组件） |
| 监测明细页 | `GroupScreen.kt`（按类型分组）、`AttentionScreen.kt`（关注项）、`LogDetailScreen.kt` / `LogRows.kt`（记录详情与行样式）；`EffectSummary.kt`（“处理之后”在应用详情与「我改过的」里的展示；`Strings.actionId` 把 camelCase 动作 id 换成小写资源名）；`ExpectationUi.kt`（标记为符合预期的确认框）；`UpdateSummary.kt`（应用详情的“更新后变化”） |
| 应用标签与详情 | `AppsScreen.kt`（分组/筛选/搜索/排序）、`AppListRows.kt`、`AppDetailScreen.kt`（应用总览）、`AppProfileScreen.kt`（应用档案）、`AppAccessScreen.kt`（权限管理与系统开关）、`AppBackgroundScreen.kt`（后台限制与运行状态）、`RestrictionScreen.kt`（单项限制详情）、`AppManagePanel.kt`（管理动作、确认框、备份/恢复/整机卸载说明） |
| 设置 | `SettingsScreen.kt`（六节：连接、监测、通知、日志、应用管理、高级；以及主题/语言/关于入口；无线调试下的“重置本地 ADB 密钥”入口）、`SettingsSubScreens.kt`（主题、语言、应用排序、缓冲上限、采集档位、监测记录列表）、`MonitoringExclusionsScreen.kt`、`SpecialAccessScreen.kt`、`PermissionOverviewScreen.kt`、`OwnedChangesScreen.kt`、`ManageLogScreen.kt`、`NetworkManagementScreen.kt`、`ExportScreen.kt` |
| 关于与更新 | `AboutScreen.kt`（版本、构建身份与切换/卸载前导出提醒、检查更新、手动下载页列表、开源许可列表） |
| 通用组件 | `Components.kt`、`Charts.kt`、`EvidenceBadge.kt`、`FastScroller.kt`、`HidingTopBar.kt`、`LiquidGlass.kt`、`Strings.kt`、`AppLabels.kt`、`AccessUi.kt`；`theme/`（Color/IconSize/Shape/Theme/Typography）；`icons/MingjiIcons.kt` |

## 4. `code/core/probe` 地图

包：`code/core/probe/src/main/java/com/libai4hao/mingji/probe/`；AIDL：`src/main/aidl/com/libai4hao/mingji/probe/IProbeService.aidl`。

| 分组 | 文件与职责 |
|---|---|
| 入口与协议 | `ProbeMain.kt`（`app_process` 入口：校验 uid=2000 与包名、写 `start`/`alive`/`stop`，构造各采集器并交给 `ProbeService` 统一启动/配置/收尾；`watchReoffer` 收到 reoffer 时清旧附件重新 offer；APK 切换退出前调用 `eventLog.dismiss()`）；`ProbeCollector.kt`（采集器统一契约：`id`/`configure`/`health`/`finishRecording`/`dismiss`/`needsRestart`，`collectorsCapabilities` 合并各采集器 capabilities 段，`CollectorGaps` 统一写带 `t`/`until` 的 `TRACE_GAP`/`PROC_GAP` 注释）；`ProbeService.kt`（`IProbeService` 实现：读事件/历史/包信息、把整份配置分发给所有采集器并检查是否需要重启、诊断，以及应用管理与恢复动作；`enforceOwner()` 校验调用 UID，`attach` 时以 shell UID 单向回调 App 令牌 `TOKEN_HELLO`，附件状态由 `Attachment` 单独维护；`reinstall` 用 `commitVerdict` 区分已生效/未生效/未确认）；`ProbeProtocol.kt`（`VERSION`、常量、`isPackageName`、`isMonitorGreeting`）；`ProbeLaunch.kt`（App 侧启动/停止 shell 命令与 `umask 077`、`chmod 700`）；`ProbeClient.kt`（App 侧校验并接收探针 Binder，含一次性 `AppToken`） |
| 事件缓冲 | `EventSpool.kt`（`/data/local/tmp/<包名>` 下按序号分段追加（当前段保留常驻输出流、自记段长，浅拷贝事件补 `seq`）、分页读取（每段缓存上次消费序号与字节偏移，游标回退时从头重扫；`forEachLine` 按 64 KB 块找换行，跨块的行才拼接到行缓冲）、裁剪、epoch；配置了 `spoolKey` 时每段随机 AES-256 密钥 RSA-OAEP 包装写段头首行、事件 AES-GCM 加密，换钥或从明文切密文关闭当前段并强制下一条开新段，末段非空时置 `rotateAfterWriteFailure` 防止密文尾段续写明文）；`EventPage.kt`（`readEvents` 分页 JSON 直接拼装，每个事件只序列化一次，新增 `keys` 对象按段首 seq 下发包装密钥） |
| AppOps 采集 | `AccessWatcher.kt`（约 5 秒轮询 AppOps，观察在其他应用上的权限使用）；`AccessPolls.kt`（无法观察时用前后快照差分推断新访问）；`AppAccess.kt`（应用管理的权限/app-op/防火墙/后台限制读写与回读）；`DiscreteHistory.kt`（Android 11 的 `--include-discrete` 读取）；`AppOpsHistory.kt` / `AppOpsHistoryTable.kt`（分时段历史计数解析与分页） |
| 跟踪采集 | `PerfettoTracer.kt`（连续 Perfetto 会话，按每段启动时刻（`SystemClock.uptimeMillis`）排期下一段的启动，使 2 秒重叠不随后一段的排空与解析延迟后移；停止时以 SIGTERM 让当前会话提前落盘；每段记录运行/退出/解析/重叠耗时日志；协议 42 起用 `GapStretch`（`GapStretch.kt`，重试/相接的同类失败合并成一段，`close` 时写一条带 `t`/`until` 的注释，`end <= start` 不写）记录有起点的缺口：启动失败或读取失败记 `trace start`/`trace read`，相邻两段实际出现空档记 `trace gap`，排期恢复或跟踪重新跑起来时以 `wallAt` 把内部单调时刻折回墙钟封口；内核 ftrace 丢事件、写入失败、停止收尾失败（`trace lost`/`trace write`/`trace kill`/`trace drain`）没有起点，仍由 `markIncomplete` 每步 60 秒节流写不带 `until` 的点；读完的 trace 读入跨段复用的缓冲（`readTraceInto` 只在需要时换更大数组，解析器按有效长度读，缓冲尾部的旧数据不参与））；`FtraceStats.kt`（`Collector` 按 CPU 保存首个 START 与最新 END 快照，从 trace 的 `ftrace_stats` 取 overrun/commit_overrun/dropped_events 的 END−START 增量）；`BinderCalls.kt`（从 trace 提取 AIDL 调用与线程，并在同一次 proto 扫描中读取 ftrace 丢事件与进程树（`ProcessTreeScan.Collector`）；ftrace print 先按字节前缀 `B|` 过滤再跑正则）；`NetworkPackets.kt`（Android 14+ 包元数据聚合为连接字节数） |
| 连接与进程 | `ConnectionWatcher.kt`（内核 socket 表快照，默认 5 秒，可配 2–60 秒）；`ProcNet.kt`（`/proc/net` 解析，先取第 4 列状态过滤监听的/等待的套接字，再切分其余列）；`ProcessTreeScan.kt`（进程树 proto 解析，`Collector` 可逐包喂给 `BinderCalls`）；`EventLogWatcher.kt`（阻塞 logcat 读进程启动与原因；协议 42 起用 `GapStretch`：起 logcat 后 `ESTABLISH_MS`（500 ms）内退出或读取结束/异常且未处于 `dismiss()` 计划内退出时记下断点，重启后建立成功时封口写一条带 `t`/`until` 的 `proc` 缺口、等待 30 秒重启，再次失败延长同一段；`dismiss()` 计划内退出不记缺口）；`UidStates.kt` / `StateHistory.kt` / `ScreenStateWatch.kt`（事件时刻的进程重要性/屏幕状态；屏幕切换优先显示回调，兜底 30 秒轮询，漏报回落每秒；进程列表按 2 秒缓存，不在运行的 uid 重查间隔至少 500 ms）；`ObservationBucket.kt`（相同状态下重复观察合并） |
| 辅助 | `LocationProviders.kt`、`MonitoringExclusions.kt`（白名单共享格式）、`Shell.kt`（输出上限可按调用指定）、`ShellContext.kt`（shell 身份 Context/AttributionSource）、`DumpText.kt`、`ProtoCursor.kt`、`ParseFailures.kt`（解析失败计数，进 `diagnostics()` 的 `parseFailures`） |
| 应用管理与恢复 | `PackageDump.kt`（`dumpsys package` 解析）、`PackageApks.kt`（安装 APK 列表与身份令牌，流式导出备份）、`PackageInventory.kt`、`PackagePermissions.kt`、`PackageProtection.kt`（仅识别 ColorOS 两条拒绝原文）、`PackageEnabledChange.kt`（变更前后身份核对）、`UidStates.kt`、`SystemRemoval.kt`（`IPackageInstaller.uninstall` 反射实现所有用户卸载与移除更新，回落 `pm uninstall`）、`BackupIntegrity.kt`（备份包名/版本/签名/哈希校验） |

## 5. `code/core/adb` 地图

包：`code/core/adb/src/main/java/com/libai4hao/mingji/adb/`。

| 分组 | 文件与职责 |
|---|---|
| 配对编排 | `AirModePairingManager.kt`（822 行：配对、发现、通知、重连、持久化与恢复的总编排）；`AdbConnectAttempt.kt`（一次开 shell 尝试：候选端点顺序、密钥、健康/身份校验、回环端口核对，带代际守卫）；`AdbConnectAttempt` 的纯规则在 `AirAdbPortPolicy.kt` / `AirAdbConnectionFailurePolicy.kt` |
| 协议与密钥 | `AirPairingClient.kt`（ADB 无线配对协议：TLS → keying material → SPAKE2 → PeerInfo）；`AirAdbClient.kt`（ADB 连接/认证/shell 命令与退出码）；`AirAdbKey.kt`（ADB 密钥生成与签名；仅认证失败/格式错误/封装密钥丢失算无效密钥，Keystore 暂时不可用与封装失败报密钥不可用并保留原文件）；`AdbKeyProtector.kt` / `AndroidKeystoreAdbKeyProtector.kt`（私钥以 Android Keystore 的 AES-256-GCM 密钥封装存储，旧 PEM 原地迁移，读取不创建 Keystore 密钥）；`AirAdbKey`/`libadb.so` 与 `third_party/libadb` 溯源对应 |
| 发现 | `AirMdnsDiscovery.kt`（Android 14+ 用 `registerServiceInfoCallback`，11–13 回落 `resolveService`）；`PairingSearch.kt`（配对对话框搜索生命周期：实例、重扫节奏、代际守卫）；`PairingSearchRules`（同文件） |
| 状态与信任 | `PairingStateMachine.kt`（纯状态机）；`PairingTrust.kt`（配对信任与端口记忆）；`LoopbackRecords.kt`（本机端口记录与 `LoopbackPortRules`、`LoopbackAdbPort.kt`）；`EarlyConnectWatch.kt`（配对期间旁听连接广播，只观察不开 TCP）；`PairingLog.kt` |
| 网络调试 | `NetworkAdb.kt`（连接本机已开启的经典 ADB 端口，不改 adbd）；`PortOwner.kt`（`ConnectivityManager.getConnectionOwnerUid` 判断对端是否普通应用，`isAnotherApp` 排除自身与 root/shell） |
| 通知与失败 | `AirModeNotificationController.kt`、`AirModePairingReceiver.kt`、`LocalizedNotifications.kt`、`AirPairingFailure.kt`、`AirPairingFailureMessage.kt`、`PairingContext.kt`（`moe.shizuku.manager.adb` 兼容类） |

## 6. 资源、原生与第三方

| 路径 | 内容 |
|---|---|
| `code/app/src/main/assets/rules/access_categories.json` | 12 个一级分组、56 个类别：`ops`（AppOps）与 `calls`（Binder 方法/ContentProvider 操作）、`recordedAs`、`checkedOps`、`activeOnlyOps`、`callConfirmedOps`、`providerOperations` |
| `.../rules/attention.json` | 5 条关注项（`sent_in_background`、`background`、`frequent`、`frequent_low`、`frequent_denied`）、阈值与类别特例、`lowSensitivityCategories`、`routineKinds`、`locationProviderCategories`、`onBehalfAttributions` |
| `.../rules/manage.json` | 应用管理保护名单：`sharedUsers`、`corePackages`、`protectedPackages`、`cautionPackages`、`cautionPrefixes` |
| `.../rules/app_ops.json` | 厂商 app-op 名称映射 |
| `.../rules/effects.json` | “处理之后”的改动规则：各限制动作看哪项指标（ACCESS/BACKGROUND/NETWORK/ALL）及是否只看到一部分（partial），危险权限到报告类别的映射 |
| `.../rules/permission_groups.json` | 权限概览的分组定义（location、camera、microphone 等 11 组） |
| `.../assets/update/mirrors.json` | 取包来源顺序（`jsdelivr-apk` direct、`github`，占位 `pan123` 关闭）；带 `https` `manifest` 的 direct 条目可作为清单来源但必须通过签名校验，当前镜像条目 `manifest` 为空只供包体；出厂兜底 `downloadPages`（仅发布页） |
| `.../assets/update/manifest_keys.json` | App 内置的更新清单验签公钥（`keys: [{id, public_key}]`，当前 `mingji-2026-12`，ECDSA P-256 SPKI Base64） |
| `.../assets/about/acknowledgements.json` | 关于页致谢名单 |
| `.../assets/licenses/` | lucide 图标许可 |
| `code/app/src/main/res/` | `values`（英文，含 strings/colors/themes）、`values-zh`（中文）、`values-night`；drawable/mipmap/layout/xml（`file_paths.xml`、`data_extraction_rules.xml`）；无其他语言 |
| `code/app/src/main/cpp/shell_launcher.c` + `CMakeLists.txt` | 打包进 APK 的小型原生启动器（`mingji_shell`），用于从安装包目录以 shell 身份拉起 `app_process` |
| `code/third_party/libadb/` | `README.md`、`source.lock.json`、`provenance.json`、`build_android.py`、`CMakeLists.txt`；产出预编译 `libadb.so`，由 `check_repository.py` 校验哈希 |
| `code/app/src/main/AndroidManifest.xml` | 权限（WRITE_SECURE_SETTINGS、PACKAGE_USAGE_STATS、RECEIVE_BOOT_COMPLETED、FOREGROUND_SERVICE*、QUERY_ALL_PACKAGES、GET_INSTALLED_APPS、INTERNET、REQUEST_INSTALL_PACKAGES）、服务（监测通知、DomainVpnService、PairingTileService、ShizukuProvider、ResumeReceiver、FileProvider）、`allowBackup=false` |

## 7. 脚本、构建与 CI

| 文件 | 作用 |
|---|---|
| `code/scripts/check_repository.py` | 仓库契约检查：`version_errors`（AIDL 契约/协议版本、数据库版本与迁移步骤随改动递增）、`localization_errors`（中英字符串键对齐）、`rule_field_errors`（规则文件字段完整性）、`native_provenance_errors`（libadb 溯源哈希）、`test_count_errors`（`@Test` 总数与文档口径一致）、`readme_errors`（11 语言 README 标题与表格行数同中文版）、`readme_download_errors`（README 手动下载链接与 `docs/download-pages.json` 一致）、`manifest_errors`（`docs/release.json` 的 tag/apk 名、`download_pages` 与 `docs/download-pages.json` 一致、`docs/release.json.sig` 存在且用内置公钥验签通过）、`repository_errors`（未跟踪被忽略文件） |
| `code/scripts/test_repository.py` | 上述契约脚本的自测（16 例） |
| `code/scripts/release.py` | 发布工具：`identity --tag vX.Y.Z --output DIR`（校验 tag 与 Gradle versionName/versionCode 并生成两语说明）、`verify-apk`（校验签名 APK 的包名/版本/对齐/证书并写 `release.json`，并入 `docs/download-pages.json`）、`sign-manifest`（离线 ECDSA P-256 私钥写 `release.json.sig`）、`verify-manifest`（按内置公钥验签）、`verify-published`（比对已发布 release 资产的 APK 与清单的大小/SHA-256）、`check-body`、`sync-pages`（把下载页回填到 `docs/release.json`，存在 `.sig` 时须带 `--key` 重签） |
| `code/scripts/test_release.py` | `release.py` 发布辅助函数的单测 |
| `code/gradle/libs.versions.toml` | 依赖版本目录（Compose、Kotlin、AGP、Robolectric、Conscrypt/Shizuku 等） |
| `code/app/build.gradle.kts` | 签名、`abiFilters arm64-v8a`、NDK `28.2.13676358`、CMake `3.22.1`、`BuildConfig.REPOSITORY` 等 |
| `.github/workflows/ci.yml` | 每次 push/PR：Python 契约单测与 `check_repository.py` → Temurin 17 → `:core:adb:testDebugUnitTest :core:probe:testDebugUnitTest :core:util:testDebugUnitTest :app:testDebugUnitTest :app:lintRelease :app:assembleDebug :app:assembleRelease` |
| `.github/workflows/release.yml` | 标签发布流水线（release.py 配合的正式发布构建；构建签名 APK、生成 release.json 与说明、用 secret 签名清单并验签，把 APK、`release.json`、`release.json.sig` 上传到 Release 资产） |
| `.github/workflows/publish-release.yml` | 发布草稿公开后（或手动带 tag）：下载并验证 Release 资产里的 APK、清单与签名，把 `mingji.apk`、`release.json`、`release.json.sig` 放进 `release-assets` 分支同一个提交，提交 `docs/release.json` 与 `.sig` 并校验契约，清理 jsDelivr 缓存 |

## 8. 测试地图

- `code/app/src/test/java/com/libai4hao/mingji/`：`Monitor*RulesTest`、`MonitorWindowsTest`、`ResumeRulesTest`、`StopOutcomeTest`、`ManageFlowTest`（经控制器驱动 `MonitorManageFlow`：调用、备份失败不触达监控、丢答复回读、审计、无监控不启动、未提供的动作不触达监控）、`ManageHardListTest`（探针硬名单与 `manage.json` 一致）、`MonitorControllerConstructionTest`、`MonitorFlowTest`（假探针 + 内存假存储驱动刷新/会话/实时重建/一次管理动作）、`MonitorStateOwnershipTest`（拆出的同步状态、生命周期状态与通知运行时状态的不变量）；`data/` 覆盖存储、同步、报告、活动、覆盖、备份、限制、权限概览、规则加载、导出摘要等；`dns/` 覆盖报文、TCP、域名记录、恢复、通知状态与设置页说明选择；`update/` 覆盖版本比较、镜像/下载页解析与发布清单，以及注入假网络后的检查→下载→`Range` 续传→校验整条流程（`UpdateFlowTest`）；`ui/OpenedLogsTest`。
- `code/core/probe/src/test/.../probe/`：探针启动命令、spool、AppOps 解析（discrete/history/table）、事件日志、连接与包元数据、备份完整性、包 dump/权限/保护、SystemRemoval、包管理命令判定与假 shell 驱动下的回读分支（`PackageCommandChecksTest`）、ProtoCursor、采集器契约（`CollectorContractTest`）等。
- `code/core/adb/src/test/.../adb/`：配对状态机、配对决策/报文、信任、搜索规则、mDNS 解析、回环端口、密钥（含 Keystore 封装文件的读写、旧 PEM 迁移与拒绝路径）、连接失败策略、ADB shell 回复等。
- `code/core/util/src/test/.../util/`：`IgnoringFailureTest`（共享 helper 的普通与接收者形式）、`SpoolCryptoTest`（段密钥 RSA-OAEP 包装与解包、包装结果按 Keystore 默认的 MGF1-SHA-1 可解开、AES-GCM 封解、换序号或改动密文字节无法解开的格式约束）。

常用校验命令见 [CONTRIBUTING](../CONTRIBUTING.md)「构建与测试」；Windows 下需显式指定 JDK 17（如 `JAVA_HOME`）并运行 `.\gradlew.bat`。

## 9. 按任务找入口

| 想改什么 | 从哪里开始 | 同时要改/注意 |
|---|---|---|
| 新增/调整一类权限访问 | `assets/rules/access_categories.json`；`data/AccessRules.kt`；`data/Report.kt`、`data/Activity.kt` | `values/strings.xml` 与 `values-zh/strings.xml` 的 `cat_`/`group_` 文案、`docs/DATA_MODEL.md`、规则字段检查 |
| 新增关注规则/阈值 | `assets/rules/attention.json`；`data/AttentionRules.kt` | 两语文案；`Report`/`Activity` 的命中计算与单测 |
| 增加一种应用管理动作 | `data/AppManagement.kt`（`ManageAction`）；`MonitorController.manage/appAccess/background`；`core/probe` 的 `ProbeService` + `AppAccess.kt` 或 `SystemRemoval.kt` | 回读与记账（`OwnedChanges`/`Restrictions`）、两语文案、导出说明、探针协议版本如变更 AIDL |
| 改监测生命周期/启动恢复 | `MonitorSessionFlow.kt`、`MonitorLifecycle.kt`、`MonitorController.kt`、`MonitorStartRules.kt`、`ResumeRules.kt`、`ResumeReceiver.kt`、`MonitorNoticeRules.kt`、`MonitorNoticeFlow.kt` | 单测 + 真机回归；`docs/ARCHITECTURE.md` 生命周期节 |
| 改刷新/保留/清理节奏 | `MonitorRefreshRules.kt`、`MonitorReportFlow.kt`（`KEPT_DAYS`）、`MingjiStore.kt`、`MingjiSync.kt`（`COUNT_DAYS`） | `docs/DATA_MODEL.md` 保留与清理节 |
| 改数据库表/版本 | `data/MingjiStore.kt`（`VERSION`、`onCreate`/`onUpgrade`） | 同步更新 `docs/DATA_MODEL.md`；契约脚本会检查版本与迁移步骤是否随动 |
| 改探针 AIDL / 启动参数 | `core/probe/src/main/aidl/.../IProbeService.aidl`、`ProbeProtocol.kt`、`ProbeLaunch.kt`、`ProbeClient.kt`、`ProbeService.kt` | `ProbeProtocol.VERSION + 1`；契约脚本强制 |
| 改导出内容 | `data/LogExport.kt` | 单测 `LogExportSummaryTest`、导出说明 `README.txt`、`docs/DATA_MODEL.md` |
| 改界面某屏 | `ui/` 中对应文件；路由在 `MainActivity.kt` | 两语文案全部走 `strings.xml`；深色主题 |
| 改更新来源/下载页 | `assets/update/mirrors.json`、`docs/download-pages.json`；`update/Mirrors.kt`、`update/Updates.kt` | `CONTRIBUTING.md`「更新镜像」；镜像分支与缓存由 `publish-release.yml` 刷新 |
| 发新版本 | 更新版本号与 `CHANGELOG.md` → `release.py identity` → 构建签名 APK → `release.py verify-apk` → 提交 `docs/release.json` → 上传 release 资产与 APK → 发布草稿触发 `Publish release mirror` 刷新镜像分支/清单/缓存 | 流程细节见 `code/scripts/release.py`、`CONTRIBUTING.md` 与 `docs/SIGNING.md` |
| 改后台/权限限制类别 | `data/Restrictions.kt`、`AppBackgroundScreen.kt`、`RestrictionScreen.kt`；探针 `AppAccess.kt` | 回读状态语义（`RestrictionState`）与两语文案 |

## 10. 文档地图

| 文档 | 回答的问题 |
|---|---|
| [README](../README.md) / `docs/readme/README.*.md` | 是什么、功能清单、怎么下载与开始监测（11 种语言） |
| [PRD](PRD.md) | 为谁解决什么问题、功能需求与验收口径、边界与限制 |
| [ARCHITECTURE](ARCHITECTURE.md) | 组件与进程边界、启动链路、监测生命周期、数据流、信任边界、不变量、失败模式、更新链路、模块现状 |
| [PERF-NOTES](PERF-NOTES.md) | 报告构建的耗时与内存实测记录（仅作对照，不是契约） |
| [DATA_MODEL](DATA_MODEL.md) | 数据库表、事件格式、系统记录格式、保留清理、证据分级、时间口径 |
| [COMPATIBILITY](COMPATIBILITY.md) | 支持范围、Android 版本差异、四种连接方式、厂商定制、未在真机验证项 |
| [SECURITY](../SECURITY.md) | 威胁模型、信任边界、残余风险、漏洞报告方式 |
| [ADR](ADR/) | 七个关键决策：只观察、回读或如实说不知道、独立 shell 探针、规则放 JSON、应用管理边界与危险操作分级（0005）、更新分发与镜像策略（0006）、域名记录遵守 Android Private DNS 并 fail closed（0007） |
| [CONTRIBUTING](../CONTRIBUTING.md) | 构建测试、检查脚本、代码结构、更新镜像、提交规范 |
| [SIGNING](SIGNING.md) | 发布签名密钥的保管与离线备份、恢复演练、APK Signature Scheme v3 轮换评估 |
| [LINT_BASELINE](LINT_BASELINE.md) | `lintRelease` 当前基线（0 error / 59 warning / 3 hint）、问题分类与增量判断规则 |
| [CHANGELOG](../CHANGELOG.md) | 各版本用户可见变化（含 `[Unreleased]`） |

维护约定：新增模块、移动文件、改数据流或新增对外入口时，同步更新本文对应小节；架构级决策写 ADR；用户可见行为变化进 `CHANGELOG.md` 的 `[Unreleased]`。

