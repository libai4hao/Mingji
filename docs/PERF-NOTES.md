# 性能记录

[ARCHITECTURE](ARCHITECTURE.md) §4 只描述机制。这里保存它在 2026-12 开发机上量到的数字，供改动前后对照；它们不是契约，换机器、换系统版本或数据规模变化后都会不同。

| 场景 | 改动前 | 改动后 | 备注 |
| --- | --- | --- | --- |
| 30 天窗口，`AccessIndex` 判定一条系统记录是否紧邻一次调用 | 约 0.7 秒 | 约 0.2 秒 | 从逐条扫描改为按应用与类别二分查找；单测用随机数据对照两种算法结果一致 |
| 30 天窗口，报告构建的内存峰值 | 129 MB | 71 MB | 报告按 uid 逐片累加，不再整窗读入内存 |
| 7 天窗口，报告构建的内存峰值 | 105 MB | 88 MB | 同上 |
| 30 天窗口报告构建耗时 | — | 慢约 0.15 秒 | 30 天窗口有 134 个 uid；原先整窗读两次，现在每个 uid 各读两次 |
| 30 天窗口的数据量 | — | 约 2.7 万行访问记录、6.6 万行调用记录（计数合计约 42 万次） | 汇总在读取记录时累加，不再为每条记录建中间对象 |

## 2026-12-30 真机对照：WAL 与平台默认 TRUNCATE 下的并发读写（隔离测量包，随后正式 `MingjiStore` 启用 WAL）

- 方法：临时隔离副本基于 `975c853`（applicationId `com.libai4hao.mingji.measure`，debug，临时 `MeasureReceiver` 未合入 main，测后已卸载），注入 30 天合成库（23,950 次访问、312 次调用、958 条连接、20 应用、451 个非空小时）。`op=full` 先完整报告一次，再在 8 秒内循环调用 `ReportBuilder.report(from, to)`；`op=summary`/`op=build` 先调用 `report(summaryOnly=true, overview=true)` 触发摘要/后台 `mingji-hour-summary` 重建，再循环摘要读取；每个场景同时有写线程对独立小表 `measure_kv` 以每事务 20 行、约每 2 ms 一次的节奏写入，用来观察 SQLite 日志模式的读写互斥（不代表真实同步写入路径耗时）。切换方式是在隔离副本 `MingjiStore` 构造时按标记文件调用 `setWriteAheadLoggingEnabled(true)`；`op=build` 在触发前清空 `hour_summary`/`hour_summary_built`/`hour_dirty` 并重灌种子库。
- 结果（OnePlus PKG110 / Android 17，8 秒窗口；`readerN` 为并发阶段完成的报告次数，`p50/p95/max` 为毫秒）：

| 场景 | TRUNCATE（平台默认） | WAL |
| --- | --- | --- |
| full（完整报告循环 + 写入） | trigger 1,119–1,166 ms；readerN 18，p50 410 / p95 612 / max 798；writer 2,320 次提交，p50 0.95 / p95 2.48 / max 6.6 | trigger 1,120 ms；readerN 19，p50 399 / p95 610 / max 767；writer 1,957 次提交，p50 1.32 / p95 4.65 / max 13.5 |
| summary（摘要循环 + 写入） | trigger 3,579 ms；readerN 1（单次 11,078 ms）；writer 737 次提交，p50 5.90 / p95 23.10 / max 48.7；builtHours 597 | trigger 1,494 ms；readerN 17，p50 398 / p95 940 / max 1,119；writer 1,939 次提交，p50 1.32 / p95 5.19 / max 13.2；builtHours 689 |
| build（清空小时摘要后重建 + 摘要循环 + 写入） | 3 次：trigger 3,528 / 4,072 / 4,037 ms；readerN 1（10,516 / 11,737 / 11,045 ms）；writer 684–703 次提交，p50 6.35–6.99 / p95 22.56–24.64 / max 46.6–48.5；builtHours 588–607 | 3 次：trigger 1,474 / 1,525 / 1,482 ms；readerN 17–18，p50 343–439 / p95 905–949 / max 1,087–1,122；writer 1,823–2,532 次提交，p50 0.54–1.51 / p95 3.95–5.32 / max 12.0–13.5；builtHours 686–695 |

- 结论：单独完整报告循环下两种日志模式的前台耗时基本一致（p50 399–410 ms）；但在后台建小时摘要 + 持续写入时，TRUNCATE 下前台摘要被写锁拖到单次 10.5–11.7 秒，WAL 下同样 8 秒窗口可完成 17–18 次摘要（p50 343–439 ms，p95 905–949 ms），首次触发 3.5–4.1 秒降到 1.47–1.53 秒，写入提交 p50 从 6.35–6.99 ms 降到 1.45–1.51 ms，后台建成小时数 588–607 提到 686–695。因此保留显式启用 WAL。
- 正式改动：`MingjiStore` 构造时 `setWriteAheadLoggingEnabled(true)`（注释说明并发摘要/后台重建/同步写入场景），`onOpen` 日志改为记录实际模式；`preserveNewerDatabase` 原已连同 `-wal`/`-shm`/`-journal` 移动数据库与伴生文件，不改表结构或版本；新增 `MingjiStoreTest.databaseOpensInWalMode`。桌面四模块单测 1,109 例（`:app` 728）。
- 真机复核：同签名 release 覆盖安装原 `975c853` 包（原记录保留：总计 71,343 次），启动日志 `MingjiStore: database journal mode: wal`；冷启动 `TotalTime` 204 ms、`first report available in 680ms`；范围切换 `range switch lock=0ms rebuild=…ms`：本次 408 ms、今天 63 ms、7 天 504 ms、30 天 519 ms；隔离测量包已卸载，手机保留带 WAL 的正式包。

## 2026-12-30 真机测量：日志模式、冷启动与范围切换（`975c853` 同签名 release 覆盖安装）

- 设备 OnePlus PKG110 / Android 17（无线 adb），在已装 0.17.6（12-28 安装，vc48，证书 SHA-256 `45e78766…d25a8`）上以同签名 `975c853` release 包 `adb install -r` 覆盖安装（`lastUpdateTime=2026-12-30 22:43:23`），数据保留：首页仍显示「总计 71,343 次」「上次 12月25日 21:01，实际监测 3 天 2 小时」。
- `PRAGMA journal_mode` 三次冷启动均为 `truncate`（`MingjiStore: database journal mode: truncate`），该机平台默认未启用 WAL；尚未对比显式 `setWriteAheadLoggingEnabled(true)` 后的后台建缓存/前台读取并发与写阻塞。
- 冷启动 3 次（`am force-stop` 后 `am start -W`）：`TotalTime` 271 / 191 / 167 ms，`controller built in` 71 / 8 / 10 ms，`first report available in` 884 / 612 / 577 ms（首次 271/884 为覆盖安装后首启，含冷初始化）。
- 范围切换（当前 30 天数据约 71,343 次访问）：`range switch lock=0ms rebuild=…ms`，本次 510 ms、今天 135 ms、7 天 637 ms、30 天 634 ms；等锁均为 0 ms，耗时在重建报告。
- 应用详情：DeepSeek `app detail built in 7ms`。
- 结论：锁定等待不是瓶颈，暂不需要拆「读库出报告」与「写入同步」的锁；7/30 天重建约 0.63 s、今天约 0.14 s，冷启动首屏约 0.6 s（不计首启 0.88 s）。日志模式为 truncate，是否显式切 WAL 需先做对照测量后再改代码。

## 2026-12-30 复核处理：空清理不再冷启动缓存、DNS 域名缓存与单小时批量读（仅桌面验证）

按 2026-12-30 静态复核建议落地不依赖真机的四项：

- `prune` 按表统计删除行数：只有真删了 `access`/`call`/`hour_summary` 行才清 `HourSummaryCache`（只删 `hour_summary_built` 空小时标记不清），删了 `connection`/`dns` 行才递增对应修订号，删了任意行才递增 `dataRevision`；每小时一次的清理在按天对齐的截止点未变时什么都不删，不再让下一次摘要冷读（30 天摘要冷读与热读真机数字见 COMPATIBILITY §11）。
- 修订号与批内标记收进 `TableRevisions`，`HourDirtyBatch` 也记录打开批次的线程：别的线程的写入立即落库/递增，不会被另一个线程未提交的 `writeBatch` 吞掉；本线程批内写入仍是提交后递增、回滚不递增。
- 单小时重建 `computeHourRows` 改为一次读整点两侧 65 秒上下文（跨界会话、窗口访问、调用）再在内存按 uid 分组分类，固定 4 条查询（20 个应用时原来每小时约 80 条）；`classify` 与归并仍按 uid，结果由既有全量/摘要一致性测试与新增 12 应用单测守住；按天分片的原始回退仍逐 uid 读。
- 报告域名索引 `namesFor` 按 `dnsRevision()` 与窗口起点（含 6 小时回看）缓存 `DomainNames.Collector` 与已建索引（最多 2 个起点）：修订号不变时只经 `forEachLookupAfter(lastRowId, windowStart)` 增量读追加行（SQL 只取起点之后的行、不回看上限，负应答只推进游标不构造 Lookup，窗口结束向前移动不重读整表），有新行才重建索引；`prune` 删了 `dns` 行时递增 `dnsRevision`（表清空后 rowid 重排也会重读），换窗口起点或 `clearGroupCache()` 时重读；不支持修订号的存储每次 `forEachLookup` 全读。`hour_dirty.seq` 删行后重置、不单调的前提已写进代码注释（单 `ReportBuilder` 串行重建，清理不跨正在重建的小时）。
- 30 天合成基准补到更接近真实分布：24,000 条访问、4,800 条调用（每块 2 条）、2,880 条连接（每小时 6 条）、38,400 条 DNS 查询（每小时每应用 4 条，约 1/10 `rcode=3` 负应答），并补 `forEachLookup` 30 天流式读取计时。同机 Robolectric SDK 34 结果：全量报告冷 451.5 ms / 84.1 MB（上一版基准无 DNS 为 279.7 ms / 40.7 MB，增量主要是 38,400 行 DNS 读取与解码）、`forEachLookup` 30 天 89.4 ms / 13.0 MB、摘要冷启动 1,004.3 ms / 41.3 MB、后台建满 30 天小时缓存 7,267.0 ms、摘要稳态 48.5 ms / 6.8 MB、摘要总览稳态 21.6 ms / 12.9 MB。通知专用摘要（`summaryOnly` 且 `overview=false`）仍不读 DNS，`destinations` 按原始地址计数，其余应用字段与全量报告一致。
- 新增单测：`TableRevisionsTest`（批归属线程、丢弃与嵌套 begin、`HourDirtyBatch` 跨线程 hold/isActive）、`ReportNamesCacheTest`（同修订号增量追加、负应答不命名、清理删行后从头读、换窗口起点与 `clearGroupCache()` 重读、无修订号存储每次全读）、`MingjiStoreTest` 2 例（`prune` 只递增有行被删表的修订号、`forEachLookupAfter` 只读正向应答并按 rowid 增量）、`HourSummaryTest` 3 例（空清理保留缓存与修订号、只删旧摘要仍清缓存、单小时重建固定 4 条查询且与全量一致）。
- 以上均为桌面 JVM 数字，**未在真机复测**；复核建议里的第 4、5 条（连接增量缓存、WAL 显式模式）按测量结果再定，本轮未改动。

## 2026-12-30 剩余桌面待办处理：域名缓存读锁分离、修订号复查与基准复跑（仅桌面验证）

- `ReportBuilder.namesFor` 重做同步：读库与 `Collector` 更新由单独的 `namesReadLock` 串行，不再占用 `namesCacheLock`；`clearGroupCache()` 只递增 `namesCacheGeneration` 并清空映射，不等进行中的 DNS 读取，读期间发生清缓存的那次条目只供本次报告、不回填缓存（代号不一致不写入）。`namesAttempt` 读完行后复查 `store.dnsRevision()`，若读取期间 `prune` 提交了新的修订号（删行或 rowid 重排），放弃本次结果并以新修订号从 0 重新读，消除并发报告可能漏标签的窗口。新增 `ReportNamesCacheTest` 2 例（读取期间修订号变化重读、读取期间清缓存不缓存该条目）。
- 复跑两项 `MINGJI_BENCH=1` 基准确认无回归（Robolectric SDK 34 桌面，单次）：30 天合成库（24,000 访问、4,800 调用、2,880 连接、38,400 DNS）全量冷 416.7 ms / 86.9 MB，`forEachLookup` 30 天 83.2 ms / 13.0 MB，摘要冷 1,007.3 ms / 41.5 MB，后台建满 30 天小时缓存 7,361.6 ms，摘要热 51.3 ms / 7.0 MB，总览热 25.4 ms / 13.6 MB，`forEachConnection` 30 天 6.6 ms；十万连接基准 30 天列表 5,405.6 ms / 28.7 MB、`NetCorrelation.conversations` 45.8 ms、全量冷 5,502.8 ms、缓存命中 91.5 ms、插入 1 条新连接后 5,455.6 ms（绝对读取耗时仍受 Robolectric 逐列游标放大，见下节）。四模块单测 1,108 例（`:app` 727）；未触碰真机。

## 2026-12-30 复核处理（第二轮）：HourSummaryBuilder 拆分、日志模式可观测与十万连接基准（仅桌面验证）

- `ReportBenchmarkTest.hundredThousandConnectionsBenchmark`（`MINGJI_BENCH=1` 才跑，写 `build/benchmark-connections.txt`）：30 天 100,000 条连接、20 个应用、200 个地址、两端口，随机时长 200–20,000 ms、次数 1–3。桌面 Robolectric SDK 34 结果（多轮）：30 天 `connections` 一次读 5,122–5,183 ms / 29 MB，`forEachConnection` 1 天 25–28 ms（约 3.3k 行）、7 天 515–521 ms（约 23k 行），`NetCorrelation.conversations` 100k 42–56 ms，全量报告冷 5,184–5,458 ms / 98–107 MB、连接缓存命中 69–76 ms / 55 MB、插入 1 条新连接后重建 5,117–5,303 ms / 87–92 MB。
- 这组绝对读取耗时是 Robolectric 测试环境的产物，不代表真机：同库 100k 行只走 `moveToNext` 的单列游标 15.4–15.8 ms，读 12 列构造 `Connection` 就要 5,292 ms，逐列访问随游标窗口重填被放大，1 天到 30 天呈明显超线性（行数约 30 倍、耗时约 200 倍）；真机原生游标不会按此比例增长。能据实的只有同一环境内的相对关系：连接合并本身很便宜（100k 约 42–56 ms），缓存命中后报告约 70–76 ms，而每来 1 条新连接都会让整窗 100k 连接重读一遍。
- 是否做“历史段缓存 + 尾部重合并”仍待真机量测再定：本轮不写语义风险高的增量合并；`forEachConnection` 的查询已走 `connection_time` 索引，没有在不改缓存语义前提下可顺手修的热点。真机有十万级连接时先测有/无新连接的全量报告耗时，再决定是否实现。
- 小时摘要构建状态从 `ReportBuilder` 拆到 `HourSummaryBuilder.kt`：`hourSummaryLock`、后台队列 `TreeSet` 与 worker 标志、60 秒失败冷却表、`mingji-hour-summary` 后台线程都归它所有；`ReportBuilder` 只注入 `computeHourRows` 与 `onHourBuildFailure` 并传 `HourSummaryRow.version` 给 `prepare(fromHour, toHour, version)`。锁顺序、退避、原始回退与后台调度行为不变，既有 `HourSummaryTest` 全部通过。
- 数据库日志模式可观测：`MingjiStore.onOpen` 打开数据库时查一次 `PRAGMA journal_mode`，以 `MingjiStore` 标签写 info 日志 `database journal mode: <模式>`（不设置、不改模式）；真机可用 `adb logcat -s MingjiStore` 确认系统默认是否为 WAL，再决定是否显式 `setWriteAheadLoggingEnabled` 与做写阻塞压测。`preserveNewerDatabase` 已连同 `-wal`/`-shm`/`-journal` 一起移动，不需要改。
- 新增单测 `MingjiStoreTest.openLogsTheJournalModeThePlatformChose`；四模块共 1,103 例（`:app` 722，含 2 例 `MINGJI_BENCH=1` 才运行的基准）。以上均为桌面 JVM 数字，未在真机复测。

## 2026-12-30 复核修正：小时重建计算移出写事务（仅桌面验证）

- `rebuildHourSummary` 改为先在事务外调用 `compute()` 读原始记录并分类，再用短写事务核对 `hour_dirty.seq`：计算期间该小时没有新标脏（序号未变）才执行 `replaceHourSummary` 并清除脏标记，变了则放弃写入、保留脏标记并返回 false；调用方（`prepareHourSummaries`/后台重建线程）只在返回 true 时把小时记为 ready，失败时该小时继续走原始记录回退或留待下次重建。
- 数据库升到 v22：`hour_dirty` 增加 `seq` 列（v19–v21 旧库 `ALTER TABLE` 加默认 0，新库创建时带列）；直接标脏与 `HourDirtyBatch` 刷写都递增序号（批量刷写对新增行插入 0 后统一 +1，旧行直接 +1）。
- 新增/加强 `HourSummaryTest`：计算期间写入不再被计算过程阻塞、返回 false 且保留脏标记与旧缓存；已有脏小时计算期间再次写入同样被丢弃，随后重建结果与全量报告一致。
- 验证：桌面 JVM 四模块 `testDebugUnitTest`、`detekt`、`:app:lintRelease` 通过（见下方验证记录）。未做真机测量，真机上 SQLite 写事务/日志模式下的后台写阻塞仍按 COMPATIBILITY §11 清单复测，但计算过程已不再占用写事务。

## 2026-12-30 复核修正：范围切换先展示后同步（仅桌面验证）

界面复核后的第一轮处理，仍为桌面 JVM 验证，没有真机体验数据：

- `setRange`/`selectSession` 不再直接走完整刷新：先写 `local` 选中项，IO 线程取同步锁用本地库重建（`shownRange`/`shownSelected` 更新即可显示），随后后台 `refresh`；没有新事件、系统历史无变化、存储数据修订号未变且当前视图已有报告时不再重建。范围为 30 天、有缓存的固定窗口可省掉一次重复构建；仍在同步锁内，别处长同步时仍会等锁。
- 连续点击按 `rangeRequestVersion` 合并：正在做的同步不取消，结束后只按最新一次选择在锁内重建一次（新增 `MonitorFlowTest` 用例覆盖阻塞同步期间连点与只读一次 spool）。
- 切换超过 300 ms 时在范围控件下显示 2 dp 细进度条（`RangeSwitchProgress`），期间旧报告保持可读；`UiState.switching` 同时覆盖范围与选中会话变化。
- 增加测量日志（标签 `MingjiSync`）：`range switch lock=…ms rebuild=…ms`、`first report available in …ms`、`app detail built in …ms`。真机需按这三项分别看等锁、同步、建报告占比，再决定是否拆读库/写同步锁、冷启动摘要缓存与 30 天首屏分步出；本轮未实现冷启动摘要缓存、30 天分步首屏和范围结果缓存。
- 验证：四模块 `testDebugUnitTest` 通过（共 1081 例）；`detekt`、`:app:lintRelease`、`check_repository.py` 与脚本单测通过。未触碰真机。

## 2026-12-30 复核修正：实时连接窗口、小时淘汰与嵌套写批（仅桌面验证）

复核上一轮改动后修正：

- `ReportBuilder.reportConnections` 的缓存键改为起始时刻 `from`，条目记录读取时的 `to` 与 `coversLatest`（`store.latestConnectionTime() <= to`）。修订号不变时，同 `from` 且结束时刻相同，或缓存时已覆盖库内最新连接且新结束时刻更晚的实时窗口直接复用合并结果；`MingjiStorage.latestConnectionTime()` 默认 `Long.MAX_VALUE`，不能回答的存储仍只做精确匹配。修复前今天、7 天、30 天、进行中会话和通知摘要的实时窗口每次都因 `to` 变化而重读连接表，最多留下 4 份过期合并结果。新增 `ReportConnectionCacheTest` 用例断言同一 `from`、`to` 递增且修订号不变时只读一次连接表。
- `HourSummaryCache` 超预算时先按时间淘汰本次请求范围之外的小时，仍超限再淘汰范围内最早的小时；新增单测断言读取较早范围后刚读入的小时仍命中缓存（不会读入即被淘汰）。`rebuildHourSummary` 的“计算在事务内”结构已在同日后继修正中改为事务外计算加 `hour_dirty.seq` 校验，见上节；原有 0.17.6 真机样本写事务 4–18 ms（平均 7.8 ms）不再代表新结构。
- `writeBatch` 在取得事务后拒绝嵌套调用（结束本次嵌套事务且不改外层批次状态），新增单测；`PerfettoTracer` 的调用筛选改为按接口→方法两级查找，不再为未命中接口的 slice 拼接 `"$iface.$method"`。
- 验证：桌面 JVM `ReportConnectionCacheTest`、`HourSummaryTest`、`BinderCallsTest` 通过。本轮未做真机量测；30 天真实数据首次摘要与后台重建期间刷新耗时仍待按 COMPATIBILITY §11 清单复测。

## 0.17.6 性能复核处理与 30 天合成基准（2026-12-29）

本轮按 0.17.6 性能复核报告处理，桌面 JVM（Robolectric SDK 34，Windows）用 `MINGJI_BENCH=1 ./gradlew :app:testDebugUnitTest --tests com.libai4hao.mingji.ReportBenchmarkTest` 跑出的数字如下；数据为 30 天合成：20 个应用、每天 7–22 点活跃（480 个非空小时、239 个空小时，共 719 个完整小时），约 2.4 万条放行访问（含拒绝与后台）与若干调用、连接、系统计数。

| 场景（30 天合成，桌面 JVM） | 耗时 | 分配量 | 说明 |
| --- | ---: | ---: | --- |
| 全量报告（冷） | 280.4 ms | 40.4 MB | `summaryOnly=false` 基线 |
| `hoursWithRows` 一次查询 | 6.3 ms | 0.1 MB | 719 个完整小时中 480 个非空 |
| 摘要报告冷启动（首次摘要，含同步建最新小时 + 未建小时回退原始分类） | 923.1 ms | 37.9 MB | 改前整批同步重建全部 480 小时；摘要结果与全量报告 `apps`/通知数字逐项一致 |
| 整批建满 30 天小时缓存（含上面的首次摘要与后台线程） | 4810.1 ms 总墙钟 | — | 后台线程按新到旧逐小时重建，空小时不建 |
| 摘要报告稳态（缓存已建满） | 48.2 ms | 7.1 MB | 读 480 个缓存小时、首尾零头原始分类 |
| 摘要总览稳态（`overview=true`） | 29.3 ms | 11.8 MB | `groups`/`apps` 与全量一致 |
| `Overlap.absorb` 8000 访问 × 8000 调用（30 天单应用单类别） | 111.2 → 8.6 ms | 1.7 → 2.3 MB | 结果与旧逐条扫描一致；多出的 0.6 MB 是每桶的前缀最大结束时间数组 |

复核后续改动后同机复跑（2026-12-29，机器负载有波动）：全量报告 361.1 ms / 40.5 MB，摘要冷启动 1450.6 ms / 37.8 MB，整批建满 5147.5 ms，稳态摘要 63.9 ms / 7.2 MB，总览稳态 45.5 ms / 12.3 MB，`Overlap.absorb` 旧 276.3 → 新 7.0 ms；分配量级与结论不变。

说明：

- 改前规则、排除规则或定位提供方变化触发的整批小时重建一次在同步锁内逐小时建完，模拟器中按 480 个非空小时估算需数秒（桌面首次摘要 923 ms + 后台约 3.9 秒）；改后首次摘要只阻塞约 0.9 秒、其余在后台按 5 ms 间隔逐小时重建，期间未建好的小时走原始记录分类，报告结果仍与全量一致（`HourSummaryTest` 用闸门卡住后台线程断言了回退期间与建满后都相等）。
- 空小时跳过对稀疏数据收益最大：合成数据 719 个整小时中 239 个空小时不再逐小时查 uid/读行；密集数据（每个小时都有行）只省掉标记开销。
- 解码小时缓存预算设为 20000（权重为 `1 + events.size + deniedEvents.size`，即每行本身加放行与拒绝事件）：30 天顺序扫描时只保留最近约 2 万事件的小时，内存不随窗口线性增长，重复的最近窗口仍命中；该值在 `MingjiStore.hourSummaryCacheBudget`，可在真机量测后调整。
- `summaryReport` 在 `overview=false` 时只对系统槽位覆盖的 (应用, 类别) 构造合成事件；全量报告不再为每条访问/调用构造 `HourSummaryEvent`，峰值直接由原始记录计算；`peakEvents` 先按类别总次数过滤，低于阈值提前返回。`SystemShare.sortByTime` 有序时直接返回，摘要合并按时间顺序（首部零头 → 完整小时 → 尾部零头）；未就绪的原始回退按 24 小时分片；后台小时重建失败记诊断并对该小时退避 60 秒。
- `TrafficCache` 对每 uid 流量读取按窗口缓存 60 秒（最多 4 个窗口，`invalidateCache()` 清除）：活跃窗口结束时间取整到分钟，已结束固定窗口保留精确结束时间（修正固定窗口末尾不足 60 秒被截掉的问题）；`PackageOwners.packagesOf` 在可见列表与目录列表对象未变时复用合并结果。
- 以上均为桌面 JVM/模拟器数字，**未在真机复测**；真机体验证项：30 天真实数据的首次摘要、后台重建期间的刷新耗时、解码小时缓存 PSS 占用与 20000 预算调参、流量固定窗口末尾数据，以及后台重建线程在真机 SQLite 事务/日志模式下的写阻塞情况。基准测试默认跳过（`Assume`），不会拖慢 CI。

## 2026-12-30 架构收尾、写批与连接会话缓存（仅桌面验证）

按 0.17.6 复核建议落地不依赖真机的架构与缓存项：`MingjiStore` 的小时解码缓存与脏批次拆到 `HourSummaryCache.kt`（`HourSummaryCache` 持锁、epoch、权重预算；`HourDirtyBatch` 仅由 `writeBatch` 启停/刷写）；同步离散历史与事件页改走 `MingjiStorage.writeBatch(db) { ... }`，事务、脏小时 flush 与失败回滚丢弃绑定在一个入口；全量与摘要报告各自只产出 `AppFacts`，由同一个 `assemble()` 统一生成并稳定排序 `AppSummary`；`ReportBuilder.reportConnections` 按起始时刻与 `MingjiStorage.connectionsRevision()` 缓存按 uid 合并后的连接会话（最多 4 个起点，修订号变化或 `clearGroupCache()` 清空；store 在 `insertConnection`/`prune` 后递增修订号，假实现默认不缓存；后续修正见下节）。`MonitorController` 维持 `ARCHITECTURE.md` §8 的“组合根、按状态所有权放对象、不按行数拆”方向，暂不再拆。

同机桌面 JVM（Robolectric SDK 34，Windows）复跑 `MINGJI_BENCH=1` 的 30 天合成基准，并新增流式查询计数（`ReportBenchmarkTest`）：

| 场景（30 天合成，桌面 JVM） | 耗时 | 分配量 | 说明 |
| --- | ---: | ---: | --- |
| 全量报告（冷） | 279.7 ms | 40.7 MB | `summaryOnly=false` |
| `forEachAccess` 30 天流式读 | 82.5 ms | 8.6 MB | 24,000 行访问 |
| `forEachCall` 30 天流式读 | 2.5 ms | 0.1 MB | 275 行调用 |
| `forEachConnection` 30 天流式读 | 3.1 ms | 0.3 MB | 960 行连接（仅首次读合并，之后同窗口同修订号命中缓存） |
| `hoursWithRows` 一次查询 | 6.5 ms | 0.1 MB | 719 个完整小时中 480 个非空 |
| 摘要报告冷启动 | 916.3 ms | 37.2 MB | 首次摘要含同步建最新小时与未建小时原始回退 |
| 整批建满 30 天小时缓存 | 4794.3 ms 总墙钟 | — | 后台按新到旧逐小时重建，空小时不建 |
| 摘要报告稳态（缓存已建满） | 53.4 ms | 6.6 MB | 比上轮同机 63.9 ms 少约 10 ms，部分来自连接会话缓存 |
| 摘要总览稳态 | 24.4 ms | 11.8 MB | `overview=true` |
| `Overlap.absorb` 8000×8000 | 旧 109.4 → 新 5.0 ms | 旧 1.7 → 新 2.3 MB | 结果与旧逐行扫描一致 |

说明：

- 连接缓存按 `from` 最多保留 4 个起点（后续修正为按起点命中实时窗口，见上节），每个起点按 uid 保存 `NetCorrelation.conversations` 合并后的结果；域名标签和 `persistentOf` 状态仍每次按当前域名与规则重贴，因此标签规则或排除规则变化不依赖连接修订号（`clearGroupCache()` 清空缓存）。
- 连接修订号在含 `insertConnection` 的 `writeBatch` 提交后（批外单独插入时立即）与 `prune` 提交后递增，事务回滚不改变修订号；`MingjiStorage` 默认返回 `Long.MIN_VALUE`，内存假实现不标明修订号时每次重读，避免测试夹具直接改列表造成脏缓存。
- 以上均为桌面 JVM/模拟器数字，**未在真机复测**；真机项沿用 COMPATIBILITY §11 的 0.17.6 性能复核后续提交复测清单。
## 0.17.2 性能评审残留项真机验证（2026-12-28）

上一轮留下的两项「没有独立日志、无法直接读出」的验证项，用临时埋点包（基于 `main` `94385e0`、同 release 证书签名，`adb install -r` 覆盖安装并保留原会话；埋点只加日志，未合入 `main`）在 OnePlus PKG110（ColorOS Android 17）上直接读出：

- **屏幕监听漏报兜底**（埋点在 `UidStates.onDisplayChanged` 丢弃每次显示回调，探针日志写 `MEASURE screen start/tick/listener released`）：
  - 探针启动 `MEASURE screen start registered=true screenOn=true`；此后 30 秒一次的慢轮询持续 `state=true record=false nextMs=30000 reliable=true listening=true`。
  - 某次熄屏后，下一个 30 秒 tick（`1798314395`，距前一 tick 30.015 秒）读到 `state=false record=true nextMs=1000 reliable=false listening=true`，紧接着 `listener released`（注销被系统接受却从未回调的 `DisplayListener`），之后 tick 间隔为 1.000–1.005 秒（`record=false`）。
  - 约 11.3 小时后亮屏：1 秒轮询在相邻两次 tick 间检出 `state=false → state=true record=true`（`1798354952 → 1798354953`，约 1.0 秒）；后续亮/灭屏同样在 1 秒内记录（如 `1798358420` 灭、`1798358440` 亮）。结论：慢轮询能发现漏报并把漏掉的状态变化补记进历史（`record=true`），随即注销失效监听并降到每秒轮询；每秒轮询期间亮/灭屏约 1 秒内记录。证据摘录在 `code/build/0172-screen-fallback-94385e0.log`（构建目录，未提交）。
- **域名 VPN 兜底复查间隔**（埋点在 `DomainVpnService.scheduleNetworkRecheck` 以 `Mingji0172Measure` 写 `RECHECK schedule/run`）：打开「记录访问的域名」并建立 `tun0` 后：
  - 亮屏前台：`delayMs=5000 interactive=true`，连续 4 次 `run` 相隔 5.00–5.01 秒，每次重排 5000。
  - `KEYCODE_SLEEP` 熄屏（`mWakefulness=Dozing`）：已在途的 5 秒定时器在 `16:32:31.097` 运行读到 `interactiveNow=false`，改排 `delayMs=30000`；下一次 `16:33:01.106` 运行（间隔 30.004 秒）仍为 `interactiveNow=false`，再排 30000。
  - `KEYCODE_WAKEUP` 亮屏后 `16:33:31.117` 运行读到 `interactiveNow=true`，重排 `delayMs=5000`；`16:33:36.129` 再运行时屏幕已回到非交互（`interactiveNow=false`），又改排 30000。结论：亮屏 5 秒 / 息屏 30 秒生效，且每次运行后按当时的 `isInteractive` 重新选择间隔。证据摘录在 `code/build/0172-domain-recheck-94385e0.log`（构建目录，未提交）。
- **收尾与仍未验证**：关闭「记录访问的域名」（开关恢复关闭，`tun0` 不存在）；`adb install -r` 换回从 `main` `94385e0` 干净构建的同证书签名包（`versionCode 48`），数据保留、监测会话延续（界面「监测中 2 天 19 小时」，访问 66,779 次 / 96 应用），探针重启后不再有 `MEASURE` 日志。跟踪丢事件 note 的实际触发于 2026-12-30 用隔离测试包真实触发，见文末“探针分配热点、完整 hprof 与 trace lost 真机复核”。

## 0.17.6 小时摘要复核修复（2026-12-26）

改动（单测与桌面 SQLite 执行计划验证；真机量测见下）：

- `uids()` 只按窗口内的访问/调用列出调用方，不再从窗口前 24 小时起读；`forEachAccess` 只从窗口开始处经 v21 部分索引 `access_span (uid, end_t) WHERE end_t > t` 回看仍跨入窗口的长记录（`INDEXED BY access_span`）。通知每次刷新首尾两个小段不再各回看 24 小时；整批建缓存时每行不再被重读约 25 次。
- 小时摘要上下文与全量报告都把起点更早、仍跨入窗口的长会话作为只匹配不计数上下文（`forEachAccessSpanningBefore`）；脏标记覆盖记录起点/终点两侧各 65 秒与 `closeSession` 的整段跨度；被 `INSERT OR IGNORE` 忽略的重复调用不标脏；每小时的读明细、算摘要、写缓存与清脏标记放在 `rebuildHourSummary` 同一事务内；缓存口径版本升到 `v20`，旧缓存整批重建。
- `MonitorReportFlow.build` 在 `detailWanted` 为真时只建一次完整报告（`Report.withNotice` 附上通知数字），卡片、总览曲线与通知数字都从同一份时间线派生；`detailWanted` 默认值保持 `true`。
- 通知路径（`summaryOnly = true` 且 `overview = false`）不再读取 `lookups`：连接会话先按地址归并再贴域名标签（`Report.conversations`），跳过后只有 `AppSummary.destinations` 变成按原始地址计数，`sentInBackground`、`uploaded`、提醒与通知数字保持一致；首页总览（`overview = true`）与全量报告仍读域名。`HourSummaryRow` 的事件串与拒绝事件串改为单次扫描解析，不再产生 `split` 的中间字符串列表；`decodeEvents` 仍容忍第三字段后的多余字段与空段。同步写入页（`pullDiscrete` 与 `pullEvents` 每页事务）先收集脏小时，提交前用一条多值 `INSERT OR IGNORE`（每 200 小时一段）写入 `hour_dirty`，未提交则丢弃；单条写入路径仍立即标脏。`MingjiStore.hourSummaryRows` 在内存中按小时缓存未变脏小时的已解码行，连续摘要读取同一小时不再查库与解码；标脏（写入或关闭会话）、`replaceHourSummary`/`rebuildHourSummary`、`resetHourSummaries` 丢弃对应缓存，`prune` 清空缓存，并用 epoch 防止并发读把旧结果写回缓存。

新增单测：`HourSummaryTest` 覆盖整点后迟到行、跨两小时 active 会话关闭、窗口前开始的长会话、计算期间写入保持脏标记、重复调用不标脏、`uids` 只看窗口、回看查询执行计划使用 `access_span`、v20→v21 迁移、事件串编解码与容错、批量脏标记提交/丢弃、未变脏小时的解码缓存及替换/标脏/重置/清理失效；`MonitorReportFlowTest` 断言 `detailWanted` 时 `forEachLookup` 只读一次且摘要通知数字与完整报告一致；`NoticeReportParityTest` 断言通知摘要跳过 `forEachLookup`、同一域名多地址时 `destinations` 口径变化而通知数字与提醒不变。

### 真机量测结果（2026-12-26 23:51 – 2026-12-27 00:06）

设备与包：OnePlus PKG110，ColorOS Android 17（API 37，`PKG110_17.0.0.105(CN01)`），USB 连接；基线为官方 0.17.6 代码 `0053bb3`（versionCode 48，数据库 v20，小时摘要版本串 v19），当前为 `main` `de8a8f4`（versionCode 48，数据库 v21，小时摘要版本串 v20）。两个临时 worktree 只加 `MingjiMeasure` 埋点与临时版本串来强制首次重建，均用同一 release 证书 `45e78766…d25a8` 签名，`adb install -r` 覆盖安装并保留原有 25 小时以上会话（开始量测时界面「1 天 2 小时」、访问 25,994 次 / 74 应用；结束时 1 天 3 小时、26,322 次 / 75 应用）。埋点代码未合入 `main`。

设备自带 SQLite 版本为 3.50.6，实测执行计划：

- 旧的 `access-window`（`t >= lo - 24h`）：`SEARCH access USING INDEX access_uid (uid=? AND t>? AND t<?)`；当前窗口查询仍走同一索引。
- `access-span`（`INDEXED BY access_span`，`uid=? AND end_t > ? AND ...`）：`SEARCH access USING INDEX access_span (uid=? AND end_t>?) | USE TEMP B-TREE FOR ORDER BY`，确认 Android SQLite 命中 v21 部分索引；临时 B-TREE 只用于把回看到的少量跨段行按 `t` 排序。

| 指标 | 基线 0.17.6（`0053bb3`） | 当前 main（`de8a8f4`） |
| --- | --- | --- |
| 会话整点小时数 | 25 | 26（跨 0 点后多 00:00 这一小时） |
| 首次整批建缓存：小时循环合计 / `ENSURE` | 25 小时 347 ms / 349 ms；单小时平均 13.9 ms（7–41 ms） | 26 小时 230 ms / 241 ms；单小时平均 8.8 ms（5–19 ms） |
| 首次建缓存逐小时读出的 `access` 行数 | 单小时 781–3,830 行（平均 2,566），25 小时合计 64,155 行 | 单小时 39–530 行（平均 152），26 小时合计 3,958 行；另 `spanRows` 合计 78 行（每时 0–12） |
| 首次摘要 `REPORT`（含建缓存 + 首尾小段 + 读缓存） | 748 ms（另一轮 655 ms）；`windowRows` 67,921；`uids` 查询 27 次 | 381 ms；`windowRows` 4,356（含 `spanRows` 82）；`uids` 查询 28 次 |
| 稳态摘要 `REPORT`（`summaryOnly=true`、`overview=true`，前台摘要视图） | 干净缓冲 3 个样本 54–95 ms（合并此前 5 个样本共 8 个：54–166 ms，中位约 89 ms）；`windowRows` 3,766–3,767；`uids` 2 次；每次读 `hour_summary` 630 行 | 10 个样本 114–166 ms（中位约 148 ms）；`windowRows` 407–642；`spanRows` 4–5；`uids` 2–3 次；每次读 `hour_summary` 0–36 行 |
| 有明细时一次刷新读取量 | 摘要 + 完整两套报告：3,766 + 4,098 ≈ 7,864 行；配对耗时 86+156、95+118、54+123 ms | 只建一次完整报告：4,086–4,101 行；9 个样本 133–292 ms（中位约 223 ms） |
| 每小时重建持写事务 | 旧 `replaceHourSummary` 写 0–3 ms（计算在事务外） | `rebuildHourSummary` 单事务包含读明细、计算、写回与清脏：26 次 4–18 ms，平均 7.8 ms，最大 18 ms |
| 同步页事务 `pullEvents` 观察 | 9 次 3–46 ms / 1–36 条 | 20 次 8–20 ms / 2–19 条；`pullDiscrete` 未观察到阻塞 |
| 小时摘要行解码缓存 | 无（每次读 630 行并解码） | 首次 26 小时全 miss、读 666 行；稳态命中 25–26/26 小时，每次只读 0–36 行；脏小时失效后仅重读该小时 36 行 |
| 进程内存 | 本轮未采基线 PSS | `dumpsys meminfo` TOTAL PSS 59,745 KB（无 Activity 时）；前台界面显示内存约 63 MB（随后新记录增长到 79 MB） |

结果说明：

- 读行数按预期大幅下降：首次建缓存 `windowRows` 67,921 → 4,356（约 −93.6%），逐小时合计 64,155 → 3,958 行（约 −93.8%）；首次 `ENSURE` 349 → 241 ms（约 −31%，且当前多重建 1 个小时）；稳态每次读 `hour_summary` 630 → 0–36 行，解码缓存命中 25–26/26 小时。写事务最长为 18 ms，`pullEvents` 同步耗时的观测范围与基线重叠，没有看到明显阻塞。
- 但稳态摘要的端到端耗时没有随读行数下降：基线 54–95 ms（8 个样本中位约 89 ms）→ 当前 114–166 ms（中位约 148 ms）；完整报告路径也从 118–187 ms 变为 133–292 ms。一个可能来源是当前每个 `uid` 除窗口查询外还会执行一次 `access_span` 查询（部分窗口活跃 uid 多而回看行只有 4–5 行）并走临时 B-TREE 排序；样本量小且未做 trace 分段，暂不能判定为回归，但这说明「少读行」没有直接转化为稳态提速，建议把按 `uid` 的 span 查询开销列入后续复测或合并查询优化，不把本次结果当作提速结论。（2026-12-28 分段补测见下节：span 回看合计约 20–35 ms，主要耗时在既有连接/流量/操作/汇总查询分段，跨时段对比噪声较大，不把上表跨时段数字当作回归信号。）
- 通知专用路径（`summaryOnly=true`、`overview=false`，跳过 `lookups`）未单独计时：设备上「显示监测摘要」默认关闭，临时打开后前台 15 秒级 UI 重建使 `sessionReport` 在 60 秒内命中缓存，未产生独立的 `overview=false` 构建；切到后台后进程被 ColorOS 冻结，75 秒内没有摘要/通知 tick。上表稳态数字来自前台 `overview=true` 摘要路径（仍读 `lookups`，工作量多于通知专用路径），只能作为通知路径的上限参考。设置已恢复为「常驻通知开、摘要关、提醒关」。（2026-12-28 已补测 `overview=false`，见下节）
- 跨两小时 active 会话在第二小时的对账断言未在真机构造定向样本，仍由 `HourSummaryTest` 单测覆盖。（2026-12-28 已在真机构造并补测，见下节）
- 量测结束后设备已换回从当前 `main`（`de8a8f4`）干净构建、同一 release 证书签名的 0.17.6 包，数据和 v21 数据库保留，监测恢复运行（`mingji_probe` 在运行）。

### 0.17.6 小时摘要复核补测（2026-12-28）

承接上节留下的四项：稳态耗时未降的定位、通知专用 `summaryOnly=true, overview=false` 路径补测、真机构造跨两小时 active 会话、基线 PSS/缓存占用。在同一台 OnePlus PKG110（ColorOS Android 17，USB）上完成；临时埋点包基于 `main` `e9e2130`（代码同 `de8a8f4`，versionCode 48、v21 库），用同一 release 证书 `45e78766…d25a8` 签名，`adb install -r` 覆盖安装并保留原会话（测量时界面「监测中 2 天 20 小时」，访问 66,779 → 67,022 次 / 96 应用）。埋点只在 `Report.report` / `summaryReport` / `ensureHourSummaries` 加 `MingjiMeasure` 分段与总计日志，未合入 `main`；证据摘录在 `code/build/0176-summary-probe-2026-12-28.log`（构建目录，未提交）。

分段计时（同一 build、同一会话数据；单位 ms）：

| 路径 | 样本 total | 主要分段 |
| --- | --- | --- |
| 「本次」（会话起点）摘要 `overview=true`，稳态 5 个样本 | 233.1 / 286.0 / 291.4 / 321.7 / 344.7 | `pConn` 93.9–132.8、`pTraffic` 8.0–106.8、`pOps` 11.7–24.0、`sumApps` 61.5–77.5；小时摘要与内存缓存 `ensure` 0.6–0.8 + `hourRows` 0.8–1.7；首尾零头小时 `edgeFrom`+`edgeTo` 约 30–35（含 168 次 span 查询、`spanRows=7`） |
| 「今天」摘要 `overview=true`，稳态 | 132.9–155.9 | `pConn` 85–105、`pTraffic` 4–83、`pOps` 12–17；`ensure` 0.7–1.2、`hourRows` 0.4–0.7；`hourHit=16`、`spanQueries=72`、`spanRows=7`、`windowRows≈248` |
| 通知专用 `overview=false`（`from`=会话起点，跳过 lookups），6 个样本 | 166.3–221.0（含关闭跨小时会话后首个 175.2） | `pLookup=0`；`pConn` 87.8–148.3、`pTraffic` 3.9–7.7、`pOps` 11.1–31.6、`sumApps` 12.5–19.8（明显低于同范围 `overview=true` 的 61.5–82.9）；`ensure` 0.5–0.6、`hourRows` 0.7–0.8；`hourHit=67` |

总计对账（同包加总计日志后，`AppSummary` 汇总）：

| 报告 | `to` 时刻 | 应用 | 访问 | 调用 | 拒绝 | 后台 | 备注 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 「本次」全量明细（冷启动，`summaryOnly=false`） | 17:04:02 | 110 | 42,983 | 22,702 | 7 | 40,911 | total 1715.1 ms；`windowRows=10726` |
| 「本次」摘要 `overview=true` | 17:04:52 | 110 | 42,983 | 22,702 | 7 | 40,911 | 与上一行逐项一致；`noticeTotal=66,975`、`noticeBg=40,838` |
| 「本次」摘要 `overview=true` | 17:07:57 | 110 | 42,985 | 22,744 | 7 | 40,946 | `noticeTotal=67,019`、`noticeBg=40,873`；界面监测卡「访问 67,009 次」与当时通知口径一致 |
| 「本次」通知摘要 `overview=false` | 17:08:01 | 110 | 42,985 | 22,744 | 7 | 40,946 | 与上一行逐项一致（跳过 lookups 不改变总计） |
| 「今天」全量明细 | 17:07:28 | 83 | 7,514 | 3,993 | 0 | 8,891 | total 164.8 ms |
| 「今天」摘要 `overview=true` | 17:07:41 | 83 | 7,514 | 3,995 | 0 | 8,893 | 晚 13 秒，差值为期间新增 2 次调用及其后台计数 |

跨两小时 active 会话的真机构造：16:58:18 用 `am start -a android.media.action.STILL_IMAGE_CAMERA` 打开系统相机预览（临时 `svc power stayon ac` 保持亮屏），16:58:23 相机在前台；保持预览跨过 17:00 整点，17:01:47 `am force-stop com.oplus.camera` 结束会话，随即恢复 `svc power stayon false`。会话关闭并同步后的首个报告（17:01:48，`overview=false`）计得 `hourMiss=1`、`hourDbRows=35`；17:01:50「今天」摘要 `hourHit=16`、`hourMiss=1`、`hourDbRows=35`（重建刚成为完整小时的 16:00 这一小时），「本次」`hourHit=67`、`hourMiss=0`。此后「今天」全量明细（83 应用 / 7,514 访问）与摘要（83 应用 / 7,514 访问、3,995 调用，较全量晚 13 秒）逐项吻合，说明会话关闭后跨边界重建的小时摘要与全量报告一致（对应 `HourSummaryTest` 的跨两小时 active 会话断言；设备侧无法直接注入第二小时的定向调用，只构造了跨整点的相机 active 会话）。

结论与限制：

- 稳态耗时的大头在既有分段：连接读取 `forEachConnection`（`pConn` 约 85–133 ms）、按 uid 流量读取（`pTraffic` 同 build 波动 4–107 ms）、`opCounts`（`pOps` 约 12–24 ms）与摘要路径 `addApp`/连接会话标签（`sumApps` 约 62–83 ms，通知 `overview=false` 约 13–20 ms）。小时摘要表读取与内存缓存只占约 0.5–2 ms；首尾零头小时 raw 段合计约 20–35 ms，其中每 uid 两次的 span 查询命中行数很少（`spanRows=7`），不足以解释上次「基线 54–95 ms vs 当前 114–166 ms」的差异。同 build 同一范围连续 5 个样本的 total 为 233–345 ms（`pTraffic` 8→107 ms），跨时段对比噪声很大，上次的跨时段数字不应当作回归信号；若要继续优化，应针对 `pConn`/`pTraffic`/`pOps`/`sumApps` 的既有查询与 `pTraffic` 的波动来源，而不是 span 回看。
- 基线（官方 0.17.6 `0053bb3`，v20）不宜在同一台设备上降级安装：v21→v20 会触发库隔离并保留旧库，有丢失当前会话的风险，因此本轮未采基线 PSS/缓存占用，也不做 A/B 内存对比；设备包保持干净 `main` 包（代码同 `de8a8f4`/`e9e2130`）。
- 当前 `main` 干净包的进程内存：换回干净包后 `dumpsys meminfo` 无 Activity 时 TOTAL PSS 67,187 KB（Java Heap 17,840 / Native Heap 12,412 / Graphics 3,324 / Private Other 8,512），热启动前台界面 76,579 KB，刚安装后冷启动到监测页 114,302 KB（界面监测卡自报内存 48 MB）。与上次 59,745 KB（无 Activity）的差异未做归因，仅作记录。
- 小时摘要缓存：重装后首次摘要（17:04:52）内存缓存 67 小时全部 miss，从库读回 1,897 行用 19.0 ms（`hourRows` 分段）；随后「本次」`hourHit=67 hourMiss=0`、「今天」`hourHit=17 hourMiss=0`，稳态不再读 `hour_summary`（`hourDbRows=0`）。
- 收尾：关闭「显示监测摘要」并确认「常驻通知开、摘要关、关注提醒关」、域名记录关；`adb install -r` 换回干净 `main` 包，数据保留、监测会话延续（「监测中 2 天 20 小时」，访问 67,022 次 / 96 应用），探针与应用进程在运行、无 `MingjiMeasure` 日志。临时 worktree 已移入回收站并 `git worktree prune`。

## 阶段 B3 真机四态短时基线（2026-12-22）

设备：OnePlus PKG110，Android 17（ColorOS），Mingji 0.17.0（versionCode 42，release 构建）。采样时 USB 连接充电，电量 15%–17%，电池温度包含充电发热，因此这组数据只用于对照 CPU、PSS、唤醒与温度，不能用于计算每小时耗电。

采样方式：约每 10 秒通过 adb shell 读取 `dumpsys power/window/battery/meminfo/connectivity`、`/proc/<pid>/stat` 与 `ip addr show tun0`；CPU 为 Δ(utime+stime) / CLK_TCK / Δt，即单核百分比均值与峰值；PSS 取 `dumpsys meminfo com.libai4hao.mingji` 的 TOTAL；探针进程由 `pidof mingji_probe` 获取。

| 状态 | 条件 | 有效窗口 | App CPU 均值/峰值（单核） | 探针 CPU 均值/峰值（单核） | App PSS 范围 | 备注 |
| --- | --- | --- | --- | --- | --- | --- |
| S0 未监测 | 停止监测，域名记录关，息屏 | 70 秒（8 点） | 0.87% / 1.0% | — | 53.1–53.2 MB | 探针进程已退出，`tun0` 不存在；仅取稳定 Dozing 段 |
| S1 监测开，域名记录关 | 息屏 | 170 秒（18 点） | 0.51% / 0.8% | 0.76% / 1.8% | 41.5–48.0 MB | 全程 `Dozing`，焦点为通知栏锁屏 |
| S2 监测开，域名记录开 | 息屏 | 120 秒（13 点） | 1.36% / 1.5% | 1.13% / 2.5% | 44.7–45.0 MB | `tun0` 存在；丢弃前 40 秒被系统/锁屏唤醒的片段 |
| S2 补充：亮屏空闲 | 域名记录开，明迹主界面前台静止 | 160 秒（17 点） | 4.51% / 5.8% | 3.32% / 8.5% | 45.4–56.5 MB | 全程 `Awake`；仅作亮屏空闲对照 |
| S3 活跃使用（短时） | 域名记录开，浏览器、系统设置与明迹之间切换/滚动 | 140 秒（15 点） | 39.73% / 60.89% | 4.95% / 12.5% | 61.5–219.8 MB | 全程 `Awake`；非 20–30 分钟网络切换长测 |

说明与限制：

- 四态均为短时基线，采样长度短于原计划的 S0/S1/S2 30–60 分钟与 S3 20–30 分钟，不能当作长时验收结论。
- 域名记录开启后的 S2 Dozing 比 S1 略高（App 0.51% → 1.36%，探针 0.76% → 1.13%）；样本短、后台波动与锁屏唤醒无法完全排除，不据此单独下因果关系结论。
- S0 的 App PSS（53.1–53.2 MB）高于 S1，主要反映停止监测后应用进程常驻状态与进程回收时机差异，不能直接当作功能回归。
- USB 充电状态下无法测真实耗电；后续长测需改用无线 adb、拔掉 USB，并记录电量下降与每应用/探针耗电。S3 也需补做真实网络切换与更长高负载窗口。
- 采样临时调整过系统屏幕超时与 USB 常亮设置，采样结束后已恢复；设备最终状态为监测开、域名记录关。

## 阶段 B3 无线长采样（2026-12-22，拔线）

设备同上一节，拔掉 USB、未充电（`dumpsys battery` 的 AC/USB/Wireless powered 均为 `false`），仅通过无线 adb 采样；Mingji 0.17.0 release。采样间隔 30 秒；CPU/PSS 口径同上。耗电使用 `dumpsys battery` 的 `Charge counter`（µAh）窗口首尾差折算为 mAh/h；电量百分比在 30 分钟内只变化 0–4 个百分点，仅作辅助记录。电池温度 26.7–34.8°C。

| 状态 | 条件 | 有效窗口 | App CPU 均值/峰值（单核） | 探针 CPU 均值/峰值（单核） | App PSS 范围 | 耗电 | 备注 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| S0 未监测 | 停止监测，域名记录关，息屏 | 29.5 分钟（60 点） | 0.33% / 0.50% | — | 64.9–97.0 MB | 62 mAh，126.1 mAh/h | 探针已退出，`tun0` 不存在；第 26.5 分钟有 1 个 30 秒 `Awake` 采样点；PSS 首点 97.0 MB 为停止监测后的瞬时值，随后约 64.9–67.2 MB；电量 84%→82% |
| S1 监测开，域名记录关 | 息屏 | 29.5 分钟（60 点） | 0.71% / 0.93% | 1.15% / 2.07% | 56.2–57.4 MB | 53 mAh，107.8 mAh/h | 全程 `Dozing`；电量 100%→100%；电池温度 27.2–33.0°C |
| S2 监测开，域名记录开 | 息屏 | 28.5 分钟（58 点） | 0.52% / 0.63% | 1.31% / 2.40% | 53.9–54.5 MB | 56 mAh，117.9 mAh/h | `tun0` 全程存在；丢弃开头 60 秒亮屏使用段；电量 90%→89%；完整 29.5 分钟窗口含开头亮屏段为 66 mAh、134.2 mAh/h |
| S3 活跃使用 | 域名记录开，亮屏；浏览器加载 example.com / baidu.com，系统设置与明迹页面切换、滚动 | 19.5 分钟（40 点） | 18.01% / 24.40% | 4.09% / 7.67% | 53.6–129.6 MB | 178 mAh，547.7 mAh/h | 全程 `Awake`；电量 88%→84%；电池温度 27.9–34.1°C；Wi-Fi 保持连接（无线 adb 依赖 Wi-Fi），未测 WLAN↔5G 切换 |

说明与限制：

- 拔线长采样中，S2 的 Dozing 耗电比 S1 高约 10.1 mAh/h（+9.4%），探针 CPU 也高 0.16 个百分点；差异可能与域名记录开启后的 DNS VPN 处理有关，但单次 30 分钟样本仍会受后台任务与环境波动影响，不单独归因。
- S0 的 126.1 mAh/h 反而高于 S1 的 107.8 mAh/h，且只有 1 个短暂 `Awake` 点；S0 未监测状态下 App 进程仍常驻且 PSS 初始偏高，整机后台波动较大，不能据此判断监测开销为负或功能回归。S1 与 S2 条件更接近，适合作为域名记录开销的主要对照。
- S3 只覆盖亮屏活跃使用，未覆盖真实 WLAN↔5G 切换和更长高负载窗口；无线 adb 依赖 Wi-Fi，切换网络会中断采样。
- 长采样结束后已恢复设备原状态：监测开、域名记录关、`tun0` 撤下、屏幕超时 1800000 ms、USB 常亮关闭。

## 0.17.1 采集档位四态采样（2026-12-23）

设备：同上一节（OnePlus PKG110，Android 17 / ColorOS），Mingji 0.17.1（versionCode 43，release 签名，阶段 4 代码）；无线 adb，未充电（`dumpsys battery` 的 AC/USB/Wireless powered 均为 `false`）。屏幕关闭、前台为桌面，域名记录关闭。采样脚本每次先读 `dumpsys battery/power/meminfo` 与各进程 `/proc/<pid>/stat`：CPU 按 Δ(utime+stime)/100 折算为每分钟毫秒数，PSS 取 `TOTAL PSS`，电池按 `Charge counter`（µAh）窗口首尾差折算 mA。脚本名义间隔 30 s，但息屏时 `dumpsys` 自身耗时使实际相邻采样点约 53–55 s；只统计 `Dozing` 的采样点。四态按「详细 → 标准 → 省电 → 停止监测」顺序连续各采约 30 分钟，未做交替轮换。

| 状态 | 处理中探针日志（切换后） | 有效息屏窗口 | App CPU ms/分 | 探针 CPU ms/分 | perfetto CPU ms/分 | traced / traced_probes ms/分 | system_server / logd ms/分 | 电池放电 | PSS App / 探针（均值，范围） | 电池温度 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 详细 | `watch 5000 ms, call tracing on, packet trace off` | 24.3 分钟（25 点） | 353 | 532 | 5 | 191 / 1559 | 4910 / 227 | 136 mA | 44.9 MB（44.2–46.9）/ 103.8 MB（73.7–189.7） | 26.8–34.0°C |
| 标准 | `watch 10000 ms, call tracing on, packet trace off` | 30.6 分钟（34 点） | 126 | 401 | 6 | 165 / 1469 | 4598 / 226 | 121 mA | 49.5 MB（44.0–49.8）/ 94.2 MB（62.2–159.1） | 26.6–33.5°C |
| 省电 | `watch 30000 ms, call tracing off, packet trace off` | 30.8 分钟（34 点） | 132 | 96 | 0 | 136 / 1399 | 4378 / 207 | 127 mA | 50.1 MB（43.9–50.4）/ 68.8 MB（59.5–92.5） | 25.4–28.8°C |
| 停止监测 | 探针与 perfetto 进程均退出 | 20.6 分钟（19 点） | 162 | — | — | 178 / 1535 | 5117 / 208 | 155 mA | 52.2 MB（51.9–55.3）/ — | 29.6–30.8°C |

说明与限制：

- **切档生效**：探针日志逐档确认连接表轮询 5000 → 10000 → 30000 ms，省电档关闭调用跟踪后 perfetto 进程退出、残留的 0 字节 trace 文件被清理；停止监测后 `pidof mingji_probe` 与 `pidof perfetto` 均为空。完整 30 分钟窗口里，详细档有两个亮屏打扰段（共约 4 分钟）、停止监测有 9 分钟接上了电源，这些采样点已剔除，所以有效窗口短于 30 分钟；停止监测只保留未充电、息屏的 19 点。
- **本机没有逐包字节数据源**：`perfetto --query` 不列出 `android.network_packets`，探针在「详细」档也记 `packet trace off`（与 `PerfettoTracer` 的能力检查一致）。因此这台机器上「详细」与「标准」实际只差连接表轮询 5 s 与 10 s，逐包字节标注只能到支持该数据源的机器上再验。
- **探针侧差异明确，App 侧不明显**：省电档把探针 CPU 从 401 压到 96 ms/分（约 −76%）、探针 PSS 均值从 94 压到 69 MB；但 App CPU 在标准/省电/停止三态为 126–162 ms/分，详细档的 353 ms/分明显偏高（该段在探针重启后不久，窗口内还有两次共约 4 分钟的亮屏打扰，不能全归因档位）。`traced_probes`（1399–1559）、`system_server`（4378–5117）与 `logd`（207–227）在各态之间没有与档位对应的单调变化，说明调用跟踪对系统侧 CPU 的影响被后台波动淹没。
- **电量与整机 CPU 分辨不出档位差异**：未充电各态均值在 121–136 mA 之间（停止监测含开头亮屏打扰为 155 mA，其纯息屏后半段约 123 mA），差异落在单次 30 分钟样本的波动内，不能据此排序耗电，也不能用来支持「关档省多少电」的结论。
- **未覆盖**：屏幕状态显示回调送达与漏报回落、后台通知路径少跑 `dumpsys`、亮屏前台重建节流（15 s / 19 倍）、域名为开时的 TCP 定时器与兜底复查（已改为亮屏 5 s / 息屏 30 s，尚未在域名为开场景上机验证）、逐包字节可用机型，均未在本轮验证。
- 采样结束后设备状态为：监测已停止（省电档保留）、未充电，屏幕已锁。

## 阶段 3 真机补测首轮（2026-12-23 晚）

设备与包：OnePlus PKG110，Android 17 / ColorOS，无线 adb，未充电（约 99%），屏幕亮起解锁；Mingji 0.17.1（versionCode 43，当日 04:28 安装的 release 包，含屏幕回调、后台通知、前台重建节流与初版域名 TCP 定时器；不含当晚后续 `4ec982f` 的亮屏 5 秒 / 息屏 30 秒复查）。测试时执行「详细」档、域名记录关闭，结束后停止监测并恢复「省电」档。

- **屏幕回调送达**：21:36 左右按电源键息屏（设备时间约 `1798033017`），探针在约 2 秒内写出 `screen:false` 的事件（调用记录 `1798033018913`、连接记录 `1798033019841`），早于下一次 30 秒兜底轮询（按探针启动时间推算约在 `1798033046`），说明 ColorOS 正常送达 `DisplayManager` 回调并写入屏幕历史，不依赖轮询补记。
- **后台通知路径不跑 dumpsys**：解锁亮屏、按 Home 将明迹退到后台（前台为桌面）后，以约 250 ms 间隔读取探针 `/proc/<pid>/task/<pid>/children` 共约 78 秒（覆盖一次 60 秒后台通知周期），未观察到 `dumpsys` 子进程。
- **亮屏前台重建节流**：监测页前台（详细档）每约 4.2 秒读取页面「总计」文字，约 73 秒内看到 82 → 87（19.2 秒处）→ 88（48.5 秒处）；相邻两次可见变化间隔约 29.3 秒，没有按 3 秒实时刷新持续重建，符合最短 15 秒且不小于上次重建耗时 19 倍的门限。
- **仍未验证**：监听被系统接受但漏报时的 30 秒兜底补记与每秒回落；逐包字节可用机型；四态交替长采样。

### 域名记录 TCP 定时器（安装最新包后补测）

2026-12-23 22:08 用同一台 PKG110 覆盖安装含最新 `main`（提交 `2f2b22e`，`versionCode 43`，release 签名与设备原证书一致）的 APK；安装前已停止监测，安装后旧记录保留。

- 开启「域名记录」后 `tun0` 建立（`10.215.173.1/32`）。从设备 shell 向 `10.215.173.2:53` 发送一条 TCP DNS 查询（`tcp-test.mingji.invalid`），收到带同一 ID 的 DNS 响应（NXDOMAIN），确认 TCP DNS 经隧道完成解析。
- 保持一条空闲 TCP 连接到 `10.215.173.2:53`（`tail -f /dev/null | nc ...`），在约 29 秒时观察 `nc` 退出——与 `DnsTcp.IDLE_MS = 30_000` 的按需定时器回收一致，说明有连接时 `scheduleTcpTick()` 每 250 ms 运行、连接清空后停止的路径在真机生效。
- 亮屏 5 秒 / 息屏 30 秒的兜底复查间隔无独立日志，未在本轮直接读出触发频次，仍由 `DomainVpnServiceLifecycleTest.networkRecheckUsesAShorterIntervalWhileTheScreenIsOn` 单测覆盖。
- 补测后已关闭域名记录（`tun0` 撤下）、停止监测并回到桌面，设备保持省电档、未充电。
### R1 开始监测首屏（同晚）

2026-12-23 22:28 在同一台设备、同一 release 包（代码与 02e7459 一致）上停止监测后重开，记录点击「开始监测」起连续截屏：0.77 秒与 1.25 秒画面仍为「启动中…」，1.76 秒时已显示「监测中 0:00:00」且下方「本次」报告区直接呈现当前会话（总计 0 次、22:28–现在、正在采集提示），没有停留在旧报告或空白异步等待。停止监测后探针进程退出。首屏等待约 1.3 秒（含启动过渡），体感可接受，无需把 spool 与系统历史再拆成更多批次。
### 干扰对照：设置冷启动与滑动帧率（同晚）

短测对象为系统「设置」（常用系统应用，入口 com.android.settings/.Settings），设置页为竖屏；测试设备接电源（AC powered: true，只做 UI 对照，不用于功耗结论）。同一台 PKG110、同一 release 包（代码与 02e7459 一致），分别测停止监测与「详细」档监测（探针日志 connection watch on, every 5000 ms、call tracing on）：

|状态|设置冷启动 3 次（m start -W -S，TotalTime）|中位数|滑动 5 次 gfxinfo|Janky 帧|95th / 99th|Missed Vsync / Slow draw|
|---|---|---|---|---|---|---|
|停止监测|456 / 308 / 245 ms|308 ms|546 帧|3（0.55%）|13 / 14 ms|0 / 3|
|详细档监测|294 / 243 / 262 ms|262 ms|543 帧|4（0.74%）|11 / 15 ms|0 / 4|

冷启动 3 次中位数与滑动掉帧都落在单组测量的噪声内，没有观察到监测使设置启动或滑动明显变慢；每组仅 3 次冷启动、5 次滑动，不能据此给出统计显著性结论。

## 0.17.2 覆盖安装复测（2026-12-24 00:00）

设备与包：同一台 OnePlus PKG110（Android 17 / ColorOS，无线 adb，接电源），从 0.17.1（`versionCode 43`）覆盖安装按 tag `v0.17.2` 代码本地构建、发布证书（SHA-256 `45e78766a5c9364392e4d67396fe50e850b2cf25f9d99b545f2b1cb7e02d25a8`）签名的 0.17.2（`versionCode 44`，本地构建包而非 GitHub Release 资产）；安装前已停止监测，安装后原有记录与省电档设置保留。

- 首页仍显示上一次监测记录（总计 55 次）；开始监测后探针以省电档启动（`connection watch on, every 30000 ms`、`call tracing off, packet trace off`）。
- 运行中在「设置 › 监测 › 采集档位」切到详细：探针日志随即出现 `connection watch on, every 5000 ms` 与 `call tracing on, 84 methods, packet trace off`，`perfetto` 子进程启动，未重启探针即生效。
- 详细档下按电源键息屏约 12 秒再亮屏：落在息屏窗口内的连接与访问事件写成 `screen:false`（如 `1798041680675`、`1798041691634`），亮屏后恢复 `screen:true`；期间探针保持运行、无崩溃。
- 停止监测后 `mingji_probe` 与 `perfetto` 均退出，探针日志记录 `monitor exit code=0 reason=shutdown requested`；随后将采集档位恢复为省电，设备保持未监测。
- 本次未推进的项：监听被系统接受但漏报时的 30 秒兜底补记与每秒回落、亮屏 5 秒 / 息屏 30 秒兜底复查间隔，均无法在不修改发布包、不注入测试钩子的情况下直接触发或读出；`android.network_packets` 仍不被本机 `perfetto --query` 列出（探针如实记录 `packet trace off`），逐包字节只能换支持机型再验；四态交替长采样仍需拔线后约 3–4 小时。

## 0.17.5 性能与资源占用评审改动真机补测（2026-12-24 晚）

设备与包：OnePlus PKG110（Android 17 / ColorOS，无线 adb，未充电，电量约 62%，电池温度约 39.5°C），Mingji 0.17.5（versionCode 47），用提交 `2672852` 本地 `assembleRelease` + `apksigner`（发布证书 SHA-256 `45e78766a5c9364392e4d67396fe50e850b2cf25f9d99b545f2b1cb7e02d25a8`）签名的包覆盖安装（`adb install -r`，数据保留）。采样时屏幕保持亮起、游戏在前台、明迹在后台，与 2026-12-23 详细档息屏采样的条件不同，数字只作同一台机器的走势对照。

排期与 `trace gap`（详细档，探针本次运行 964 秒；22:34:06 切到详细档，22:49:11 停止）：

- 22:34:37–22:46:17 的 700 秒里共 26 段完整 trace 会话，每段日志形如 `trace session ran=30094ms exit=94ms parse=589ms overlap=2093ms`：
  - `ran`（启动到进程 EOF）30048–30110 ms，均值 30076 ms；
  - `exit`（`duration_ms` 到期到 EOF）48–110 ms，均值 76 ms；
  - `parse`（EOF 到读入、解析、入库完成）305–589 ms，均值 412 ms；
  - `overlap`（下一段启动早于本段 EOF 的时间）2048–2110 ms，均值 2076 ms，26 段全部不短于 2 秒、没有空档，探针日志无 `trace gap failed` 行。
- 旧逻辑以 `finish()` 返回时刻为等待起点，`exit + parse` 约 0.5 秒的延迟会让重叠逐次减少约 0.5 秒；按启动时刻排期后重叠稳定在 2 秒附近，与 `parse` 0.3–0.6 秒的抖动无关。
- 停止监测时最后一段提前落盘：`trace session ran=28135ms exit=-1865ms parse=227ms`，随后 `monitor exit code=0 reason=shutdown requested`。

探针与 App 内存、CPU（详细档 22:35:11–22:46:00，23 点，约 30 秒间隔；PSS 取 `dumpsys meminfo` 的 `TOTAL PSS`；探针 CPU 取 `/proc/<pid>/stat` 的 utime+stime 增量）：

| 项 | 均值 | 范围 |
| --- | --- | --- |
| 探针 PSS | 116.7 MB | 90.3–132.7 MB |
| App PSS | 45.0 MB | 44.4–45.8 MB |
| 探针 CPU（单核） | 1.99% | 1.47%–2.77% |

- 探针 PSS 仍波动约 42 MB，`readTraceInto` 复用缓冲区没有消除波动；本轮条件（亮屏、游戏在前台）与 0.17.1 详细档息屏的 73.7–189.7 MB 不同，不能当作 A/B 结论，主要来源仍需堆分析（候选是解析阶段的 `BinderCalls` transactions / allSlices 与逐条切片对象）。
- 探针 CPU 1.99% 单核（约 1193 ms/分）高于 0.17.1 详细档息屏的 532 ms/分；本轮游戏在前台产生大量 Binder 调用，条件不同，不作归因。

功能面（同一轮）：

- 监测运行中从省电档切到详细档，探针不重启即生效：日志 `connection watch on, every 5000 ms`、`call tracing on, 84 methods, packet trace off`，`perfetto` 子进程启动。
- 监测页「本次」显示「应用 11 个 · 访问 209 次 · 内存 75 MB」「本次会话无中断，监测运行中」，能力卡「7 项正常 · 1 项未启用 · 1 项不可用」。
- 常驻通知为 `正在监测` / `22:33 开始`，flags `ONGOING_EVENT|ONLY_ALERT_ONCE|NO_CLEAR|FOREGROUND_SERVICE|SILENT`，通道 `monitoring`；`logcat -b crash` 无明迹记录。
- 停止监测后 `mingji_probe` 与 `perfetto` 均退出，探针日志 `monitor exit code=0 reason=shutdown requested`；随后把采集档位恢复为省电、设备保持未监测。
- 未读到或未验证：切到非「本次」范围时运行中卡片复用开放会话报告 60 秒（点击时设备被游戏切回前台，未取到该画面）；后台通知摘要与提醒 `summaryOnly` 路径的实际更新次数；`EventSpool.forEachLine` 分块与 `ProcNet.parse` 先取状态在真实负载下的收益（单测覆盖）；息屏 Doze 下按启动时刻排期的长时间稳定性（本轮屏幕常亮）。

### 第二轮：运行中卡片缓存与探针内存分解（23:12–23:23）

同一台设备、同一 `2672852` release 包，当晚第二轮补测：

- **运行中卡片 60 秒缓存（范围「今天」）**：省电档开始监测（23:12:34）后切到「今天」，以 6–9 秒间隔采样 71 秒：运行中卡片在 9–62 秒一直显示「应用 4 个 · 访问 4 次 · 内存 67 MB」（来自会话开始时的缓存），页面「总计」为 6,800 次；71 秒时卡片与总计一起更新为「访问 16 次」「总计 6,812 次」。本轮两次重建间隔约 60 秒（今日报告构建约 3 秒，前台重建门限为上次耗时的 19 倍），未能单独制造 60 秒内的二次重建来区分缓存命中与重建节流，缓存复用判定仍以 `MonitorFlowTest` / `MonitorRefreshRulesTest` 单测为准。
- **切换详细档**（23:14:10）：探针不重启即切换（`connection watch on, every 5000 ms`、`call tracing on, 84 methods, packet trace off`）。详细档持续到 23:23:18 停止，探针本次运行 645 秒；其中 17 段完整 trace 会话（448 秒）：`ran` 30050–30093 ms、`exit` 50–93 ms、`parse` 75–462 ms（均值 127 ms）、`overlap` 2048–2092 ms（均值 2075 ms），无 `trace gap`；停止时最后一段 `ran=16201ms exit=-13799ms parse=347ms`，随后 `monitor exit code=0 reason=shutdown requested`。
- **探针内存分解**（详细档 23:14:25–23:21:57，34 点，约 13–15 秒间隔，`dumpsys meminfo <probe pid>`；明迹在后台，亮屏）：

| 项 | 最小 | 最大 | 跨度 | 均值 | 与 TOTAL PSS 相关系数 |
| --- | --- | --- | --- | --- | --- |
| TOTAL PSS | 92.3 MB | 140.1 MB | 47.8 MB | 112.2 MB | — |
| Java Heap（App Summary） | 37.1 MB | 63.3 MB | 26.2 MB | 50.0 MB | 0.97 |
| Native Heap | 6.5 MB | 31.2 MB | 24.8 MB | 13.6 MB | 0.97 |
| Dalvik Heap | 8.2 MB | 34.4 MB | 26.2 MB | 21.1 MB | 0.97 |
| Code | 22.7 MB | 29.0 MB | 6.2 MB | 28.4 MB | 0.28 |
| Private Other | 5.75 MB | 5.92 MB | 0.18 MB | 5.9 MB | 0.32 |
| `art mmap` / `other mmap` / `Unknown` | — | — | ≤ 0.05 MB | — | ≤ 0.04 |

- 结论：探针 PSS 波动与 Java Heap、Native Heap 同步（r = 0.97），属分配驱动的堆增长与回收，而不是 trace 读入缓冲常驻（缓冲已跨段复用）；继续压探针内存应针对解析阶段的临时对象（`BinderCalls` 的 transactions map、allSlices 列表与逐条切片 String 等），完整 hprof 堆分析于 2026-12-30 用隔离测试包完成，见文末。本轮详细档 PSS 跨度 47.8 MB，与第一轮的 42 MB 接近。
- 测试结束后恢复省电档与未监测状态，设备回到桌面。

### 第三轮：运行中卡片 60 秒缓存命中与过期重建（23:50–23:53）

同一台设备、同一 `2672852` release 包，省电档（未切详细档），用一条设备端 shell 脚本按固定节奏点击并采样 `uiautomator dump`，避免手工点击被游戏切走：

- **60 秒内跨范围切换复用缓存**：23:50:53 开始监测后，脚本依次点「今天」「7天」「今天」，等 46 秒再点「7天」，23:51:00–23:52:14 五次采样（c1–c5）的运行中卡片都是「应用 5 个 · 访问 5 次 · 内存 95 MB」，而页面「总计」随范围变化：5 次（本次，c1）→ 7,013（今天，c2/c4）→ 41,723（7天，c3/c5）。每次切范围都重建了当前范围的报告，但没有重建会话报告。
- **缓存命中**：c5 的点击（约 23:52:10）距会话开始约 77 秒，已超过 `LIVE_CACHE_TTL_MS = 60_000`，这次重建刷新了缓存（卡片仍为 5 次是因为这 70 多秒里除明迹自身外没有新的访问记录）。23:52:46 用 `am start -a android.settings.SETTINGS` 打开系统设置约 4 秒后回到明迹，23:52:53 采样（距上次会话报告构建约 43 秒）卡片仍是「应用 5 个 · 访问 5 次」而「7天」总计已从 41,723 变成 41,724：新记录已入库、当前范围报告已重建，会话报告复用了缓存。
- **过期后重建**：23:53:10 再次打开系统设置约 4 秒后回到明迹并点「7天」，23:53:22 采样（距上次会话报告构建约 72 秒）卡片更新为「应用 5 个 · 访问 6 次」。
- 本轮未切详细档，未采 trace 会话日志与内存；结束时停止监测，探针日志 `monitor exit code=0 reason=shutdown requested`（本次运行 157 秒），设备回到桌面，临时 UI dump 已删除。

### 第四轮：息屏 Doze 排期稳定性与探针堆转储尝试（23:57–00:12）

同一台设备、同一 `2672852` release 包，详细档：23:57:44 开始监测，23:58:51 熄屏（`mWakefulness=Dozing`），之后每 30 秒采样一次（24 点全部为 `Dozing`），00:12:29 停止监测（探针本次运行 888 秒）。

- 息屏期间（23:58:51–00:11:22）共 17 段完整 trace 会话：`ran` 30036–30457 ms（均值 30169）、`exit` 36–457 ms（均值 169）、`parse` 38–1353 ms（均值 227，熄屏后首段 1353 ms）、`overlap` 1927–2319 ms（均值 2119），无 `trace gap` 与 `markIncomplete` 记录。最小 `overlap` 1927 ms 比 2000 ms 短 73 ms，仍在 `GAP_TOLERANCE_MS = 100` 容差内，余量比亮屏时小。
- 相邻会话日志的墙上时间平均间隔约 46 秒（对应 28 秒的 uptime 调度间隔），说明 `uptimeMillis` 排期不随休眠时钟漂移：会话时长和下一段排期用同一个时钟，段内与段间比例保持一致。采样本身每 30 秒经 adb 唤醒一次设备，且只覆盖 12.5 分钟，不代表长时间无触达的深度 Doze。
- 停止时最后一段 `ran=10334ms exit=-19666ms parse=331ms`，随后 `monitor exit code=0 reason=shutdown requested`。
- 探针内存与 CPU（24 点，`dumpsys meminfo` 与 `/proc/<pid>/stat`）：PSS 83,390–136,439 KB（81.4–133.2 MB，均值 103.9 MB），CPU 增量 429 ticks / 714 秒 ≈ 0.60% 单核。
- **堆转储尝试失败**：`am dumpheap <probe pid>` 与 `am dumpheap -n` 均返回 `java.lang.IllegalArgumentException: Unknown process`（探测进程运行在 shell 上下文，不在 ActivityManager 的应用进程表中），无法通过 `am dumpheap` 对 `mingji_probe` 做 Java/Native hprof；`dumpsys meminfo <pid> -d` 只给分类汇总，没有分配热点。`am dumpheap` 路径在本机不可行；2026-12-30 用探针进程内临时 `Debug.dumpHprofData` 完成 GC 后 hprof 与解析分配热点分析，见文末。
- 结束时已停止监测，采集档位恢复省电，设备回桌面，设备端临时文件清理完毕。

### 第五轮：通知摘要与提醒开关（00:16–00:51）

同一台设备、同一 `2672852` release 包。在「设置 → 通知」打开「显示监测摘要」与「需要关注提醒」（「常驻通知」原本开启），随后用省电档开始监测，期间因排查后台路径临时切到详细档又切回省电档。

- **摘要首屏与前台更新**：开始监测后常驻通知为 `正在监测` / `访问 0 次 · 后台 0 次`（`summaryOnly` 路径）；回到应用刷新后，通知数字与监测页「本次」一致并随记录增长（112→113、121→132 等）。
- **后台对照**：明迹退到桌面（亮屏）的几次窗口里，通知数字保持不变——详细档约 3 分钟停在 78 次（回到前台后监测页为 105 次）；省电档两次后台打开应用各 2–3 分钟停在 112、121 次（回到前台后为 113、132 次）。期间探针 spool 持续增长（每 30 秒 10–20 行），但没有观察到后台期间通知数字变化。仅凭这些窗口还不能区分是后台更新路径未生效，还是后台只读探针 spool（按设计不读系统访问历史）而新增的「访问」记录来自系统历史；要定论需要在 `updateNotices` 里加临时调试日志。
- **提醒**：窗口内没有出现 `notify` 类关注项，未观察到提醒通知；只验证到开关可正常打开/关闭、关闭后没有残留通知。
- 结束后关闭「显示监测摘要」与「需要关注提醒」恢复原设置，停止监测（`monitor exit code=0 reason=shutdown requested`，本次运行 2048 秒），设备回桌面并清理临时文件。

### 第六轮：后台通知更新追踪（01:02–01:12）

为定位第五轮「后台通知数字不变」，临时在 `updateNotices`、`followNotices` 循环、`setAppVisible`、`MonitorNotificationService.update`、`sessionReport`、`rebuild` 加了 `MingjiNotice` 日志（`Log.w`），用同版本 `2672852` 代码重新签名安装临时包，`adb logcat -v time -s MingjiNotice:W` 持续落盘（设备主日志缓冲只有 256 KiB，微信一开就会冲掉，不能事后 `logcat -d`）。省电档、摘要与提醒开启，会话开始于 00:57:53（`since=1798131473532`）。临时代码已撤销、未提交，设备已装回干净 release 包。

- **前台**：循环 tick 准点每 60 秒一次（01:02:05.105、01:03:05.246……）。00:58:53.870 的 tick：`visible=true changed=false due=true`（`builtSince=null`），`sessionReport` 命中刚重建的 ledger（age 29 秒），`summary accesses=6 background=1`，`notice update applied ... posted=true foreground=true`，通知文本随之为「访问 6 次 · 后台 1 次」。
- **后台冻结（根因）**：01:03:27 回到桌面后 `appVisible=false`，此后 3 分钟期望的 tick（01:04:05、01:05:05、01:06:05）一条都没有，而探针 spool 从 196 行涨到 272 行；期间 `mWakefulness=Awake`、`curProcState=4`、`mHasForegroundServices=true`，但 `/sys/fs/cgroup/apps/uid_10465/pid_32681/cgroup.freeze=1`、`cgroup.events` 为 `frozen 1`。回到桌面 +4 秒仍为 0、+12 秒变为 1（与系统 dumpsys 的 `freeze_debounce_timeout=10000` 一致）；系统日志有 `NativeFreezeManager: freezeForAppSwitchScene ... mFgAppPkgname com.libai4hao.mingji`，系统服务含厂商的 `oplus_freeze`（`IOplusHansFreezeManager`）。`cmd deviceidle whitelist +com.libai4hao.mingji` 后回桌面 15 秒仍被冻结（已撤销白名单）。
- **解冻后补跑（链路本身正常）**：把明迹切回前台即解冻，超时的 tick 立刻执行且当时 `visible=false`：01:07:59.790 与 01:09:28.065 都是 `visible=false changed=true due=true` → `pullLiveChanges(false)` 读到 spool 新事件 → `sessionReport(summaryOnly=true)` 新建耗时 106–137 ms → `notice update applied ... posted=true`（01:02:05 那次把通知从 6/1 更新为 19/2，01:09:28 汇总不变则 `notice update unchanged` 不重复发）。
- **提醒**：全程关注项只有 `[background]`（不提醒）；连续 12 次把微信切回前台也没有新增计入的访问记录（省电档下这类访问来自系统历史，不进后台汇总），`postAlert` 仍未在真机触发，只有单测覆盖。
- **会话收尾**：监测页「本次 19 次」与通知「访问 19 次 · 后台 2 次」一致；手动停止，`monitor exit code=0 reason=shutdown requested`，运行 839 秒；开关恢复（常驻开、摘要关、提醒关），采集档位省电，设备回桌面，临时文件清理。日志副本在 `code/build/notice-trace-6b6b98b.log`。
- **结论**：后台 `summaryOnly` 更新链路可用，解冻后约 0.1 秒完成；第五轮后台数字不变是因为本机（OnePlus PKG110 / ColorOS Android 17）在明迹离开屏幕约 10 秒后冻结其进程（即便持有常驻前台服务），冻结期间定时器不走。记录不丢：spool 持续累积，进程下次可运行时立即补上。**决定（按推荐）**：不引入 `AlarmManager`/JobScheduler 唤醒——1 分钟级闹钟在 Doze 下会被合并、需要精确闹钟权限，且与评审「不为省电之外的目的加耗电」的口径相悖；这条作为系统行为记录：设置页「通知」说明（中英文）补充「部分手机在明迹退到后台后会冻结它，这时摘要和提醒要等回到明迹或进程恢复运行时才补齐」，`ARCHITECTURE.md` 同步注明。

### 第七轮：深度 Doze 无触达排期（01:47–02:28）

同一台设备、HEAD `c8e0c95` 的干净 release 包（versionCode 47），详细档：01:47:11 开始监测，01:47:26 熄屏（`mWakefulness=Dozing`），随后 40 分钟不触达 adb（本地等待，不发任何命令）。

- **确实进入深度 Doze**：02:27:49 读取时为 `mState=IDLE`、`mWakefulness=Dozing`；`dumpsys deviceidle` 的 idling history 显示约 39 分钟前 `light-idle`、37 分钟前 `deep-idle`，唤醒（02:28:10）后才记为 `normal (unlocked)`——熄屏后约 2 分钟进入 light-idle、约 4 分钟进入 deep-idle，之后约 37 分钟一直处于深度 Doze。
- **排期无漂移、无漏段**：01:47:51–02:27:25 的 2374 秒里 49 段完整 trace 会话，`ran` 30037–30565 ms（均值 30168）、`exit` 37–565 ms（均值 168）、`parse` 40–804 ms（均值 222，最大为熄屏后首段 804 ms）、`overlap` 1773–2360 ms（均值 2110），无 `trace gap`；相邻会话日志间隔 36–58 秒（均值 49.5 秒），没有超过 60 秒的空档。唤醒后 02:28:14 还有一段 `ran=30090 exit=90 parse=470 overlap=2090`。
- **会话收尾**：期间「本次」累计 158 次访问；02:28:41 手动停止，`monitor exit code=0 reason=shutdown requested`，`supervisor: monitor exited rc=0 after 2491s`。最后一段 `ran=29251 exit=-749 parse=328 overlap=1250`，随后补记 `ran=1581 exit=-28419 parse=67`。
- **说明**：深度 Doze 下探针仍大约每 50 秒完成一轮（30 秒 trace + 退出与解析），tracing 期间 CPU 未长时间挂起；本轮验证的是深度 Doze 下按启动时刻的排期与 2 秒重叠保持正常、记录不断档，没有做电量或 CPU 功耗对照。期间未充电（`AC powered: false`，电量 93%→91%）。日志副本 `code/build/doze-deep-c8e0c95.log`。
- 结束后采集档位恢复省电，设备回桌面，设备端临时文件已删。

### 第八轮：提醒通知 postAlert 真机触发（02:34–02:39）

同一台设备，已安装的 `c8e0c95` 干净 release 包（versionCode 47），详细档（`call tracing on, 84 methods`，02:34:57 探针启动 `pid=14351`），仅在「设置 → 通知」打开「需要关注提醒」（常驻通知开、显示监测摘要关）。

- **制造剪贴板读取**：在系统设置搜索框输入 `mingji-copytest`，`Ctrl+A` 后 `KEYCODE_COPY` 复制（`cmd appops get com.android.settings WRITE_CLIPBOARD` 为 `allow; time=+5.5s`）。逐个试启动应用看谁会读剪贴板：拼多多（`READ_CLIPBOARD time=+3.5s`）与淘宝（`+0.6s`）启动时读；知乎、微信、Edge、Clipto 不读（最近一次分别在 15 天、4 天、36 天、279 天前）。
- **累计读取**：循环 12 次 HOME → 启动拼多多 → 等 4.2 秒，02:38:19 结束；期间输入法随应用启动弹出。
- **提醒已触发**：02:38:25 明迹切回前台，02:38:34 检查时通知栏已有提醒：`id=2003`、`tag=frequent`、`channel=attention`、`importance=3`，标题「短时间内反复读取」、正文「微信输入法」（`com.tencent.wetype`），与「正在监测」常驻通知在同一分组；监测页「需要关注 2 项」：`后台敏感行为 15 个应用`、`短时间内反复读取 1 个应用`（首次在真机出现 `frequent` 项）。截屏 `code/build/alert-page-c8e0c95.png`、`code/build/alert-shade-c8e0c95.png`。
- **说明**：提醒里的应用是微信输入法而不是拼多多（`cmd appops get com.tencent.wetype READ_CLIPBOARD` 最近一次在 2 分半前，拼多多最近一次在 1 分钟前），推测输入法在每次应用启动/输入时读剪贴板，累计超过剪贴板 10 次/小时的阈值。「同一应用同一项只提醒一次」本次只产生一条记录，未重复验证。
- **恢复**：02:39 手动停止监测（运行 265 秒，「本次」193 次访问，`monitor exit code=0 reason=shutdown requested`），关闭「需要关注提醒」，采集档位恢复省电，设备回桌面；测试写入的剪贴板文本（`mingji-copytest`）仍留在剪贴板，下次复制会被覆盖。测试时手机接 USB。

## 探针分配热点、完整 hprof 与 trace lost 真机复核（2026-12-30）

在 OnePlus PKG110（ColorOS Android 17 / API 37，无线 adb）上，用从 `f3f8232` 在临时 worktree 构建的隔离 debug 测试包（`applicationId` 追加 `.measure`，独立包名与 `/data/local/tmp` 数据目录；仅在临时工作树加 `MingjiMeasure` 埋点，未合入 main）完成；现有 `com.libai4hao.mingji` 0.17.6 及其数据未被改动。测试后隔离包已卸载、设备临时文件已删除。

### 分配热点与完整 hprof

- `am dumpheap` 仍因 shell 进程不在 AMS 进程表返回 `Unknown process`。设备 `perfetto --query` 虽列出 `android.heapprofd` 与 `android.java_hprof`，但对 shell UID 探针进程无法 attach：`java_hprof` 在 logcat 明确报 `va_hprof_producer.cc:85 <pid> (UID 2000) not profileable.`，heapprofd 每次只写出约 913 字节元数据 trace、无样本。完整 hprof 改由临时埋点在探针进程内调用 `Debug.dumpHprofData`（dump 前 `System.gc()` 两次）写出，经 `hprof-conv` 转换后做类直方图统计。
- 基线详细档配置（51 ops、84 methods、连接表 5 秒；单段 30 秒 trace 约 6.2–6.27 MB；共 11 个基线会话）解析分配（`Debug.getRuntimeStat("art.gc.bytes-allocated")`）：每段 `BinderCalls.parse` 42.0–64.6 MB（均值 56.0 MB），其中扫描阶段 23.5–27.0 MB；解析后的记录/桶阶段每段 0–32 KB；`readTraceInto` 首段 6.25 MB，后续复用 trace 缓冲为 0–32 KB。
- 定位到解析阶段最大热点：`PerfettoTracer.record` 的 `hostNames` 为 `HashMap<Int, String?>`，`getOrPut` 对 `null` 结果每次重新计算，导致非 ContentProvider 宿主的每个未匹配事务都重新读取 `/proc/<pid>/cmdline`。实测每段 `commandLine` 读取 582–1168 次而 `hostNames` 仅 14–44 个 pid，对应宿主判定阶段 18.3–37.8 MB 分配（压力会话总解析分配可到约 100 MB）。
- 改为 `HashMap<Int, String>` 与空串哨兵缓存未命中后：同配置单段 `BinderCalls.parse` 分配 24.7 MB（较基线均值降约 56%），宿主判定阶段 0.93 MB，`commandLine` 读取 15 次 = 15 个 pid；该修复已合入 main。
- GC 后 hprof 两次采样：session 1 堆使用 23.5 MB → GC 后 9.14 MB（PSS 152.3 → 116.1 MB），session 4 堆使用 32.1 MB → GC 后 9.13 MB（PSS 133.1 → 118.2 MB）；两次 dump 均约 38.05 MB、类直方图几乎相同（`[B` 11.82 MB、`[J` 1.40 MB、`String` 1.32 MB，主要为框架/资源与复用的 6.25 MB trace 缓冲），GC 后未保留 `BinderCalls$Transaction/Received/Slice` 或桶对象，探针自有常驻对象均为个位数/千字节级，未发现常驻泄漏。未 GC 的 hprof（49.5 MB）中约 8.2k Transaction、10.7k Received、5.6k Slice 是尚未回收的临时垃圾，不是泄漏。

### trace lost note 真实触发

- 用临时测试配置把内核 ftrace 缓冲设为 `buffer_size_kb: 64`、`drain_period_ms: 60000`（输出缓冲保持 6144 KB），其它与详细档一致；一段 30 秒会话真实产生内核 overrun：探针日志 `ftraceLost=1356383`、`trace lost failed: IllegalStateException`，spool 写入 `{"kind":"monitor","state":"trace","reason":"trace lost","t":...,"seq":80}`（无 `until`）。保留的 `.pftrace` 独立解析 `ftrace_stats` END 快照 field 3（overrun）8 CPU 合计 1,356,383，与探针计算一致。
- 对照说明：仅将 Perfetto 输出缓冲改为 64/512 KB 时 trace 被用户态缓冲截断但内核 overrun 字段仍为 0（`ftraceLost=0`），不能触发该 note；需要真实内核 ftrace 环形缓冲溢出。本次触发溢出使用了仅存在于临时测试包的 ftrace 配置参数，未合入 main；探针的 `FtraceStats` 统计、`markIncomplete("trace lost")` 与 spool note 链路均为 main 代码。
- `android.network_packets` 复核：当前 OnePlus PKG110 的 `perfetto --query` 仍未列出该数据源，详细档仍记 `packet trace off`；本机 SDK 仅有 android-30 系统镜像，无 Android 14+ 模拟器或第二台设备，逐包字节真机验证仍留待支持该数据源的机型。
