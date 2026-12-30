# 数据模型

本文描述明迹在本机保存的内容：数据库表、事件格式、时间与来源口径、保留与清理策略。实现位于 `code/app/.../data/MingjiStore.kt`（表结构）与 `code/core/probe/.../EventSpool.kt`（事件缓冲）；文件级代码导航见 [CODE_MAP](CODE_MAP.md)，需求口径与验收见 [PRD](PRD.md)。

## 1. 存储位置与版本

- 数据库：应用私有目录 `mingji.db`，当前版本 **22**（`MingjiStore.VERSION`）；v16 新增 `daily_agg` 长期汇总表，v17 新增 `day_coverage` 按天观测覆盖表，并给 `daily_agg` 加上系统历史部分的列（`system_count`、`system_background`），v18 给 `monitor_event` 加可空的 `until_t`（带起止的缺口）、给 `day_coverage` 加 `calls_gap_ms`（调用追踪中断时长，旧行默认 0），v19 新增 `hour_summary` 小时级分类汇总缓存、`hour_summary_built`、`hour_dirty` 与 `meta_text`（缓存所用规则/白名单/定位提供方版本），v20 给 `day_coverage` 加 `rule_version`（计算口径版本，已有行默认 1，新写行记当前 `DayCoverage.RULE_VERSION = 2`），v21 给 `access` 加部分索引 `access_span (uid, end_t) WHERE end_t > t`（只覆盖跨出起点的长记录，供回看窗口前仍跨入窗口的会话），v22 给 `hour_dirty` 加 `seq`（该小时写入序号，重建在事务外计算后用它校验计算期间是否又被写过，已存在行默认 0）。
- 事件缓冲：探针工作目录 `/data/local/tmp/<包名>` 下的分段文件（另有 `probe.log`、`probe.lock`、`reoffer` 与探针持久化的 `config.json`），目录 0700、文件 0600、属主 shell；App 读过即删，未读时保留（默认上限 256 MB）。任何以 shell 身份运行的程序都能读、改、删该目录（见 [SECURITY](../SECURITY.md) 残余风险）。App 在 Android Keystore 生成不可导出的 RSA-2048 密钥（`mingji-spool-key`，仅解密），经 `configure` 的 `spoolKey` 把公钥下发给探针；启用了加密的缓冲段里事件是 AES-256-GCM 密文，段密钥用该公钥 RSA-OAEP（SHA-256）包装后写在段头，见第 3 节。
- 临时缓冲的密钥：私钥不出 Android Keystore；App 重装或清除数据后新密钥解不开旧密文，这些事件按丢失计。
- 本地 ADB 密钥与配对状态：应用私有 `SharedPreferences` 与文件；私钥文件 `adb_key` 存的是由 Android Keystore 内 AES-256-GCM 密钥封装的密文（`MINGJI-ADB-KEY-V1` 头加 Base64），公钥在 `adb_key.pub`，旧版明文 PEM 首次加载时原地迁移。
- 卸载备份：为「恢复已卸载应用」保留的安装包，写在应用外部文件目录 `getExternalFilesDir/backups/<包名>/`（`AppBackups.kt`），因为恢复时要由 shell 身份的探针读取并安装；权威的恢复清单仍在应用私有目录。
- 其余数据不写入外部存储，不设云端备份（`allowBackup=false`）。

数据库以 WAL 模式打开（`MingjiStore` 构造时 `setWriteAheadLoggingEnabled(true)`），数据库旁通常有 `mingji.db-wal` 与 `mingji.db-shm`；它们与主库同属一份记录，降级保留或其他移动数据库的操作按伴生文件一起处理（见 `preserveNewerDatabase` / `moveDatabaseFiles`）。

版本规则：新增表或列时版本 + 1，写入 `onUpgrade` 的一步，并保持“新库从 1 逐级升到当前版本”的路径。旧版 App 打开新版数据库时不做表级兼容，也绝不在原位置重建或清表（`onDowngrade` 只抛 `NewerDatabaseException`）：打开前先把整个旧库文件（连同 `-wal`/`-shm`/`-journal`）改名为 `mingji.db.kept-v<旧版本>`（重名依次加 `.2`、`.3`）留在同一目录，再新建空库，避免每次读都失败，同时不丢弃 `user_action` 等任何已记录内容。改名在本进程内互斥，先写 `mingji.db.move` 移动日志再逐件移动，中途中断的移动在下次打开前补完；无法安全移开时抛 `DatabaseUnavailableException`，不删除任何文件，App 停止初始化并在界面说明无法打开本地记录。保留的旧库不自动清理，可在应用数据目录可访问时用 SQLite 工具读取或拷出。

## 2. 表

| 表 | 一行代表 | 唯一键 |
|---|---|---|
| `access` | 一次权限访问（或一段被合并的同类访问） | `(t, op, uid, pkg, attr, source)` |
| `call` | 一次系统服务／内容提供者调用 | `(t, uid, process, thread, iface, method)` |
| `connection` | 某应用与某地址端口的一段连接 | `(t, uid, proto, addr, port)` |
| `process_start` | 一次进程拉起 | `(t, pid)` |
| `dns` | 某应用对某域名的查询 | 无（按 `t`、`uid` 索引） |
| `op_history` | 系统给出的分时段访问计数 | `(span_from, uid, pkg, op)` |
| `session` | 一次监测：开始到停止 | 主键 `id` |
| `monitor_event` | 探针的 start / alive / stop / lost / epoch / trace / proc；App 写入的 profile（会话开始与监测运行中切换采集档位，`reason` 为档位 id）与 capability（`reason` 为本机能看见什么的能力快照 JSON）；带起止的 `trace`/`proc` 缺口另存结束时刻 `until_t`（可空） | `(t, state)` |
| `user_action` | 每次管理操作尝试（含失败与未执行），带结果、执行身份与范围 | 无（按 `pkg`、`t` 索引） |
| `package_event` | 从本应用冻结后又被系统恢复等事件 | 无（按 `pkg`、`t` 索引） |
| `app_expectation` | 按应用按关注项“标记为符合预期”（只降提醒，照常记录；键为包名，不用 uid） | 主键 `(pkg, item)` |
| `app_update_baseline` | 每个第三方应用上次采集的版本号、首次安装时间、更新时间与声明权限，用于判断更新与差异 | 主键 `pkg` |
| `app_update_note` | 每次更新的版本变化与新声明权限（页面上的新行为对比由记录实时计算） | 主键 `(pkg, updated_at)` |
| `daily_agg` | 某本地日期、应用与类别的访问汇总（长期趋势，保留 180 天；`count`/`background` 含系统历史补入的部分，另两列单记） | 主键 `(day, uid, pkg, category)` |
| `day_coverage` | 某本地日期的观测覆盖：监测覆盖时长、开启调用追踪与逐包字节的时长、调用追踪中断时长、当天记下的缺口次数（保留 180 天） | 主键 `day` |
| `hour_summary` | 某自然小时、应用与类别的分类汇总（摘要读取路径用：放行/拒绝/后台次数、调用次数、最近结束时刻、精确事件时间与计数/后台/调用标记，规则或白名单变化即整批重建） | 主键 `(hour, uid, pkg, category)` |
| `hour_summary_built` | 已构建（含显式空）的小时，避免空小时反复重算 | 主键 `hour` |
| `hour_dirty` | 写入或关闭会话后待重建的小时（写入按记录起点与终点两侧各 65 秒覆盖的小时标脏，关闭会话覆盖整段会话跨度；重复写入被忽略的调用不标；同步分页在事务内先收集，提交前批量写入一次，未提交则丢弃；`seq` 每次标脏递增，重建事务外计算后只在其未变时落库并清脏） | 主键 `hour`，`seq` 写入序号 |
| `meta_text` | 文本型内部状态；当前只存 `hour_summary_version`（规则、白名单与定位提供方派生的缓存版本） | 主键 `key` |
| `meta` | 同步游标、已读时间等内部状态 | 主键 `key` |

### access

| 字段 | 含义 |
|---|---|
| `t`, `end_t` | 访问开始与结束（毫秒）；合并过的一段访问 `end_t > t` |
| `op` | 操作标识，取自规则文件中的类别定义（如读联系人、读剪贴板） |
| `uid`, `pkg` | 发起访问的进程；`pkg` 可能为空（无包名的系统进程） |
| `attr` | 归属标签（如 `proxy`、`datasource`），用于区分来源路径 |
| `count` | 合并后的次数 |
| `state`, `screen` | 访问时应用的前后台状态与屏幕状态 |
| `result` | 系统给出的结果：0 允许、1 忽略、2 出错、3 由权限决定、4 仅前台 |
| `proxied` | 是否由代理组件代为访问 |
| `source` | `live` 探针实时读到；`active` 周期扫描补正；`system` 系统自带的逐条历史 |

索引：`access_identity`（唯一键）、`access_time(t)` 与 `access_uid(uid, t)` 供明细读取、窗口计数与按 uid 读取；v21 的 `access_span(uid, end_t) WHERE end_t > t` 只索引 `end_t > t` 的长记录（关闭的 `active` 会话等），回看上下文时用 `INDEXED BY access_span` 命中它，只取起点早于窗口但仍跨入窗口的长记录，不再从窗口前 24 小时起读整段历史。

### user_action

每次从应用里的管理操作（停用、启用、卸载、恢复、整机卸载等）都会写一行，无论成功、失败还是未执行；高风险的整机卸载因此事后可查。

| 字段 | 含义 |
|---|---|
| `t`, `uid`, `pkg`, `action` | 时间、应用 UID/包名与实际生效的动作；整机卸载被系统收窄为当前用户时 `action` 按当前用户卸载记录，原始请求见 `requested`。除包管理动作外，`appAccess`、`background` 与联网管理（含失败、未执行和退回读取的拒绝）也写一行，动作取 `permissionOff`、`permissionOn`、`permissionAllOff`、`permissionRestoreAll`、`opOff`、`opOn`、`bucketRestrict`、`bucketRestore`、`batteryRemove`、`batteryRestore`、`forceStop`、`networkDeny`、`networkAllow` |
| `requested` | 用户请求的动作标识；与 `action` 不同时（整机卸载被收窄为当前用户）说明原本的请求 |
| `ok` | 1 已生效，0 未生效或未执行（版本 12 之前的旧行只有成功操作，读取为 1）；权限、app-op、待机分组、省电豁免、联网与强行停止的行只在探针回读显示改动确已生效时为 1，监视器未运行时为 0、`result` 为 `NOT_APPLIED`，没有答复为 `UNVERIFIED` |
| `result` | 结束状态名（`ManageStatus`，如 `DONE`、`VENDOR_BLOCKED`、`NO_MONITOR`、`FAILED`） |
| `identity` | 执行身份：`shell` 或 `root`；只记录了曾尝试执行的记录（未执行时为为空），答复丢失的尝试只可能来自 shell 通道，仍记为 `shell` |
| `scope` | 影响范围：`user` 仅当前用户，`phone` 所有用户与工作资料 |
| `keep_data`, `reset_updates` | 操作时选择的选项：是否保留数据、是否先移除更新（适用于卸载／移除；旧行为空） |
| `detail` | 手机返回的原文或厂商拒绝证据（最多 4,000 字），为空表示没有；权限与 app-op 的审计行存目标名（权限全名或 op 名，如 `android.permission.CAMERA`、`RUN_IN_BACKGROUND`），供「处理之后」按对象匹配 |
| `auto` | 1 表示不是用户在此处发起、而是应用自行重试的操作（冻结失效后的自动重冻）；旧行为空，按 0 读取。这类尝试也写入审计并照常标记成败，但不进入 `userActions()` 时间线，避免把自动重冻当成用户刚做的冻结 |

`userActions()` 只返回 `ok = 1`、且 `auto` 为 0（或空）的行供冻结/恢复/时间线等既有逻辑使用；`managementLog()` 返回全部尝试（升序），供导出 `raw/user_actions.csv` 使用；`managementLogPage(limit, offset)` 按时间与 rowid 倒序分页返回，供设置 › 应用管理 ›「管理操作日志」每次加载 50 条。版本 14 增加 `auto` 列（权限、app-op、后台与联网的审计行不增表也不加列，沿用现有字段）。这些审计行即使 `auto` 为空（按 0 读取）也只进管理操作日志、时间线与导出，不改写「我改过的」由探针回读决定的列表；改动时间以 `t` 为准（`ownedChanges` 不携带时间）。「处理之后」只取 `ok = 1` 的审计行，按动作族取仍生效的最后一次限制（后续的恢复/允许或同族新改动覆盖前一次），旧版本没有审计行的改动不显示效果。`latestUnconfirmedUnfreeze(pkg)` 返回该应用最近一次结果为 `UNVERIFIED`（可能已生效）的解冻尝试时间，供冻结巡检在自动重冻前确认不会撤销用户刚做的解冻。

### call / connection / process_start

- `call`：`iface`/`method` 是系统服务或内容提供者的调用名，`count` 为合并次数，`thread` 用于区分同名方法的调用线程。调用结果不可见，界面会标注“仅观察到调用”。
- `connection`：`proto` 为传输协议，`addr`/`port` 为目标；`sent`/`received` 仅在系统支持按连接统计流量时有值；`sent_unattended` 是其中的子集，只累计应用在后台（非前台状态）或息屏时发出的字节，用于「后台上传」关注项与详情/导出的「在后台上传」；`received` 不区分前后台，没有对应的 `received_unattended`。
- `process_start`：`reason`、`component` 取自事件日志，说明进程为何被拉起。

### dns

| 字段 | 含义 |
|---|---|
| `t`, `end_t` | 查询发生的时间 |
| `domain`, `qtype` | 查询的域名与记录类型 |
| `answers` | 系统返回的地址，逗号分隔 |
| `rcode` | DNS 结果码：0 有结果、3 无此域名、-1 无应答 |
| `count` | 合并的查询次数 |

### op_history 与系统计数

`op_history` 保存系统自己的长时段计数：每个应用、每个操作、每个时间槽一行，区分前台、后台与各自被拒的次数。时间槽的粒度随新旧变化（近期约 15 分钟，较早的为天或周），因此**只有时段，没有具体时刻**；界面按槽的中点把它放进曲线上，并标注“来自系统记录”。

覆盖范围是最近 31 天（`MingjiSync.COUNT_DAYS`），每次读取整窗重读并替换；读取失败时保留已有内容并上报问题。允许名单里被隐藏的应用，其槽位在刷新时保留。

### app_expectation、app_update_baseline 与 app_update_note

版本 15 新增三张表，均不随 30 天窗口清理，导出为 `raw/expectations.csv` 与 `raw/app_updates.csv`：前者导出当前全部标记，不按导出时间窗口过滤；后者只含窗口内的更新；单应用导出时两者都按包名过滤。

- `app_expectation(pkg, item, created_at)`：`item` 取关注项 id（`background`、`sent_in_background`、`frequent`、`frequent_denied`、`frequent_low`）。重复标记保留原 `created_at`，取消标记删除该行；标记后该应用的这项行为不再进入 `Report.attention`、首屏关注卡、热力图与提醒，但仍计入 `Report.expected` 并在关注项明细与「我改过的」式入口单独列出，时间线、排行、应用详情与导出照常保留。它与监测白名单（MON-06）无关：后者停止记录并隐藏历史。
- `app_update_baseline(pkg, version_code, updated_at, permissions, captured_at, first_install_time)`：`permissions` 为逗号分隔的权限名（权限名不含逗号）；采集时机为监测启动后与 App 到前台刷新时，限频 10 分钟，批量读 `getInstalledPackages(GET_PERMISSIONS)`，只保留第三方且未被监测排除的包；系统包与明迹自身跳过。
- `app_update_note(pkg, from_version, to_version, updated_at, added_permissions, captured_at)`：`version_code` 变大且首次安装时间不变记为更新（`updated_at` 取系统的 `lastUpdateTime`）；变小记为降级（`from_version > to_version`）；首次安装时间变化视为重装，只重置基线不记更新；首次见到的包只写基线。行为对比（新类别、新后台行为、新域名）不落表：由 `UpdateWatch.observe` 在应用详情打开时比较 `updated_at` 前 30 天与之后的记录，更新前无覆盖或无记录时标“基线不足”。

### session 与 monitor_event

- `session` 从用户点“开始监测”到停止；期间探针重启、连接中断都不新开 session。
- `monitor_event.state` 取 `start`、`alive`、`stop`、`lost`、`epoch`、`trace`、`proc`，以及 App 写入的 `profile` 与 `capability`；`reason` 说明原因。心跳每 5 分钟一次，相邻两条间隔超过 7.5 分钟视为中断；同一次 session 内出现的 `start` 也按同一个间隔判，7.5 分钟以内的算重启（APK 被替换、supervisor 拉起崩溃的探针），不打断这段监测。`profile` 的 `reason` 为 `saver`、`standard` 或 `full`，只说明从该时刻起监测采集哪些数据（窗口内是否缺调用跟踪/逐包字节以它为准，没有比窗口更早的 `profile` 时按 `full`），与 `epoch` 一样不参与覆盖与中断判定。`capability` 的 `reason` 是 JSON `{"items":[{"id","status"}]}`，状态取 `ok`、`degraded`、`off`、`unavailable`、`unknown`，项为监视的各项来源（访问记录、使用中状态、系统历史、系统计数、调用跟踪、逐包数据源、网络连接、进程启动、域名记录）；它在会话开始、探针交接或重连、切档、域名记录状态变化且值不同时写一条，同样不参与覆盖与中断判定，导出 `summary.md` 取窗口结束前最近一条。
- `monitor_event.until_t`（v18 新增，可空）：协议 42 起，有起点的 `trace`/`proc` 缺口在 `t` 记录开始、`until_t` 记录结束，一段中断只有一行（探针在重试期间把同类失败合并成一段，详情见 [ARCHITECTURE](ARCHITECTURE.md) 第 3 节）；没有起点的缺口（`trace lost`、`trace write`、`trace kill`、`trace drain`）与旧版探针写的行 `until_t` 为空。同步 `MingjiSync` 只在 `t < until` 时存入，否则置空。
- `trace` 的 `reason` 记下缺口怎么来的：`trace start`、`trace read`、`trace gap`（相邻两段跟踪实际出现空档，下一段的启动时刻晚于上一段退出时刻超过 100 ms 容差）带起止；`trace kill`、`trace drain`、`trace write` 是停止时不能收尾或写入失败，与内核 ftrace 环形缓冲丢事件（`trace lost`，由 `FtraceStats` 从 `ftrace_stats` 的 overrun、commit_overrun、dropped_events 检出）一样不带起止。有起止的缺口在那一段里调用追踪（及逐包字节）没记到，无起止的缺口只说明丢了数据或某一步失败（丢事件时已记录的调用保留）；两者都不说明探针没在跑，所以既不算中断也不扣监测时长，App 单独计「调用记录中断」。
- `proc` 表示进程启动的事件日志读取中断（子进程意外结束或异常，`reason` 为异常类名或 `event log ended`），探针等待 30 秒后重启读取：协议 42 起记下开始时刻，重启后事件日志稳定建立起来（读满 0.5 秒）时把 `until_t` 封在重新接入的时刻，再次失败则延长同一行，所以这期间（以及与事件日志一起退出到重新接入之间）的进程启动没有记录；旧行没有 `until_t`，只计次数。它同样不计中断、不扣监测时长，只单独计数；计划内退出不写缺口。`start`/`stop` 等其它行不带 `until_t`。
- `alive` 的 `reason` 为 `slept` 时，表示上一条通知以来的间隔里设备在休眠、探针仍存活，这段间隔计入监测时长，不算中断。
- `lost` 的 `reason` 记录丢失的条数，来自事件缓冲的序号缺口；只有上一次读到的位置属于同一个缓冲（epoch 相同）时才计。
- `epoch` 的 `reason` 为 `changed` 时，表示事件缓冲换了一个（缓冲文件被替换，或应用数据被清空）：此前的记录无法与它对照，所以记下这件事，不计丢失。

### daily_agg

v16 新增，v17 加上系统历史的两列。按天汇总访问记录，用途是保留超出 30 天明细窗口的长期趋势（首页「更早趋势（按天汇总）」卡与导出 `raw/daily_counts.csv`），不存时间点、不存单条记录、不存证据档位。聚合 `access` 中 `pkg` 非空且规则认得类别的全部记录（`call` 不聚合）：通知识别到的、会话开始/停止识别到的，以及**系统逐条访问历史（`source='system'`）补入的**。读路径（`forEachAccess`）会丢掉被探针记录覆盖的系统行（`SystemRecord.Repeats`），写入 `daily_agg` 时不去重，所以监测运行期间同一次访问会在 `count` 里占两次（探针一行 + 系统历史一行）；`system_count`、`system_background` 单记系统历史那部分，`count − system_count` 才是监测自己看到的次数。

| 字段 | 含义 |
|---|---|
| `day` | 访问开始时间 `t` 按本机时区的本地日历日，`YYYY-MM-DD`（不是 UTC 日界） |
| `uid`、`pkg`、`category` | 应用与规则类别 |
| `count` | 放行（未拒绝）的访问次数，含系统历史补入的部分 |
| `denied` | 被拒绝的次数（`result` 为 1 或 2） |
| `background` | 放行且不在使用中（`DailyAgg.unattended`：非常驻状态为 `fgsvc/bg/cch/gone` 或息屏）的次数，含系统历史补入的部分 |
| `last_t` | 该组最近一次访问的开始时间 |
| `system_count` | v17 新增；`count` 中来自 `access.source='system'` 行的次数（系统历史行总是放行） |
| `system_background` | v17 新增；`system_count` 中按同一 `unattended` 口径算作后台/息屏的次数 |

- 写入：`MingjiStore.insertAccess` 仅在真正插入一行 `access` 后同事务累加，先 UPDATE 命中行、没有再 INSERT OR IGNORE；重复同步同一事件不重复计数。`recordDaily` 接收 `source`，`source='system'` 的行同时累加 `system_count`/`system_background`。
- 回填：`onUpgrade` 升到 16 时建表与索引 `daily_agg_uid(uid, day)`，并从现存 `access`（`pkg IS NOT NULL`）按同一口径回填（新库从 v1 逐级升上来走同一步，建表语句已含 v17 的两列）。已有 v16 库升到 17 时，`addDailySystemColumns` 用 `ALTER TABLE` 加两列，只从现存 `source='system'` 的 `access` 行累加这两列（v16 上线仅数日，现存行都在 30 天明细内，回填是精确值）；`count` 等旧列不改。
- 保留：**180 天**（`DailyAgg.KEEP_DAYS`），随每小时清理按本地日 `day < 今天−179 天` 删除；不随 30 天明细窗口删除。
- 读取口径：首页「更早趋势（按天汇总）」卡显示 `DailyAgg.Total.monitoredCount`（`count − systemCount`，监测期间观测到的次数），文案已注明不含系统历史补入的记录。`raw/daily_counts.csv` 同时给全部列，保留 `count` 含系统历史部分的原义。
- 导出：完整归档与可分享版都含 `raw/daily_counts.csv`（`day,uid,package,category,count,denied,background,last_time,system_count,system_background`，按导出用户/应用范围过滤）；`summary.md` 给出按天合计说明，写明 `count − system_count` 为监测自己看到的次数。

### day_coverage

v17 新增，v18 加 `calls_gap_ms`，v20 加 `rule_version`，按本地日期记录观测覆盖，和 `daily_agg` 一样保留 180 天，用来在 30 天明细窗口之后仍能区分“那天应用变安静了”与“那天没监测/没采到”。不存具体缺口时刻，只存调用追踪中断的时长合计；`proc` 缺口与未知时长的 `trace` 缺口仍只有次数。

| 字段 | 含义 |
|---|---|
| `day` | 本机时区本地日历日，`YYYY-MM-DD` |
| `covered_ms` | 当天监测实际覆盖的时长（各会话 `Coverage.compute` 的 `spans` 按日界切分累加，含休眠但探针存活的时间，不含中断）：即 `ObservationQuality` 里 `ACCESS` 源为 `OK` 的时长 |
| `calls_ms` | `covered_ms` 中采集档位开启调用追踪（`CollectionProfile.callTracing`）的时长：`ObservationQuality` 里 `CALLS` 源为 `OK` 的时长（覆盖区间与 `profile` 通知分段求交；没有更早 `profile` 通知时按 `full`） |
| `bytes_ms` | `covered_ms` 中开启逐包字节（`CollectionProfile.packets`）的时长：`ObservationQuality` 里 `BYTES` 源为 `OK` 的时长，口径同上 |
| `calls_gap_ms` | v18 新增；`ObservationQuality` 给出的调用追踪缺口区间（`traceGapSpans`：带 `until_t` 的 `trace` 缺口，裁剪到档位采了调用追踪或逐包字节的覆盖时段内）按本地日界切分累加的时长；落在未监测、档位未采调用追踪/逐包字节或窗口外的断点不计；旧库行默认 0；不带 `until_t` 的缺口（`trace lost`、写入/停止失败、旧版探针）不计时长 |
| `trace_gaps` | 当天（按通知时间 `t` 的本地日）记下的 `trace` 通知条数：调用追踪断过几次（有起止的一段算一次，时长看 `calls_gap_ms`，无起止的只计次数） |
| `proc_gaps` | 当天记下的 `proc` 通知条数：进程启动监听断过几次；只有次数 |
| `lost_events` | 当天记下的 `lost` 通知里丢失的条数之和；通知时间在中间缺口时是缺口后首条事件的时间，尾部丢失/解密失败时是发现时刻，所以按“发现日”归日 |
| `computed_at` | 这一行最近一次由汇总写入的时间 |
| `rule_version` | v20 新增；计算这一行时的口径版本：已有/旧库行默认 1，当前 `DayCoverage.RULE_VERSION = 2`；用于在算法变化后区分冻结旧行与新口径行 |

- 计算：`DayCoverage.compute` 是纯函数，输入为保留的 `session`、一次读出的 `monitor_event`（自最早会话开始前 7.5 分钟至 `now` 或最晚结束）与该窗口前最近一条 `profile` 通知，对整段作一次 `ObservationQuality` 观测质量推导（数据源 × 时间段 × 状态，不落表；`UNKNOWN` 的未知档位时段不计入 `calls_ms`/`bytes_ms`，带起止的缺口在那段里让 `CALLS`/`BYTES`/`PROCESS_STARTS` 成为 `GAP`），再按本地日界切分三源 `OK` 时段得 `covered_ms`/`calls_ms`/`bytes_ms`、切分 `traceGapSpans` 得 `calls_gap_ms`，`trace`/`proc`/`lost` 通知按通知时刻本地日计数，输出各天一行；`MonitorReportFlow.summariseCoverage` 在每小时清理里调用。旧行（v17 或旧探针数据）`calls_gap_ms` 为 0，`calls_ms`/`bytes_ms` 在旧缺口所在时段按原口径计为 `OK`。
- 写入规则（`DayCoverage.dueRows` + `MingjiStore.saveDayCoverage`）：`cutoffDay = dayOf(daysEndingToday(now, 30))`，即 30 天清理保留的最早一天（本地零点）。**晚于 `cutoffDay` 的日期**（明细仍在）每次都重算并覆盖（`INSERT OR REPLACE`），从第一个算出活动的日子到今天逐日写，没监测的日子写 0 行（表示“监测了 0 时长”，不是未知）；**不晚于 `cutoffDay` 的日期**已冻结：已有行不重算、不覆盖，没有行但现存记录还能算出活动的补插一次（`INSERT OR IGNORE`，长期没开 App、事件滞留探针缓冲而偏少），两者都没有的日期不写行（表示未知，不是 0）。`prune` 删的是 `t < cutoffDay 零点`，所以 `cutoffDay` 当天的通知其实完整，只有跨零点会话开始前最多 7.5 分钟的衔接通知可能已删，冻结它是保守做法。
- 时机：在 `MonitorReportFlow.rebuild` 的每小时清理块里**先汇总、再 `prune` / `pruneDaily`**；汇总抛异常时本轮不删任何明细，只经 `note` 写进诊断日志（`diagnostics/monitor.txt`），`prunedAt` 照常推进，下小时重试（避免每几秒一次的重建都重复失败）。
- 保留：与 `daily_agg` 同界（180 天），由 `pruneDaily` 一起按 `day < beforeDay` 删除。
- 导出：完整归档与可分享版都含 `raw/day_coverage.csv`（`day,covered_ms,calls_ms,bytes_ms,calls_gap_ms,trace_gaps,proc_gaps,lost_events,computed_at,rule_version`，整机级，不按用户/应用过滤，单应用导出时也仍为整机覆盖，按导出窗口对应的 180 天范围取行）；`raw/monitor_events.csv` 列为 `time,time_ms,until,until_ms,state,reason`（`until` 为空表示该行没有起止）；`summary.md` 与 `export_readme` 说明各列含义、`rule_version`、单应用导出时 `day_coverage` 仍为整机覆盖、带起止的缺口不计入已记录时长，以及未知时长的缺口只计次数。首页「更早趋势」卡读同范围的 `day_coverage`：有覆盖记为「访问 N 次 · 覆盖时长」，无覆盖（无行或 `covered_ms=0`）且监测次数为 0 的日子标「未监测」。

### hour_summary

v19 新增，供 `ReportBuilder.report(..., summaryOnly = true)` 的摘要读取路径使用：对窗口内完整的自然小时直接读此表，只有窗口首尾不满一小时的部分（或不足一小时的窗口）才现从明细分类；通知数字、关注提醒与系统计数补充由此得到与全量报告一致的结果，不再扫描整段 `access`/`call`。此表是**可丢弃的缓存**：权威数据始终是 `access`/`call` 与规则文件，规则、白名单（`MonitoringExclusions`）或系统定位提供方清单变化都会改变版本并重建。

| 字段 | 含义 |
|---|---|
| `hour` | 自然小时起点（毫秒，按 UTC 整点取整，与本地时区无关） |
| `uid`, `pkg` | 应用；`pkg` 为空时写空串（主键列不存 NULL），读回还原为 `null` |
| `category` | 规则类别 id |
| `accesses` | 放行访问次数（不含被拒绝） |
| `denied` | 被拒绝次数 |
| `background` | 不在使用中的放行访问与调用次数（与 `unattended` 同口径） |
| `calls` | 未被访问吸收的调用次数 |
| `last_t` | 本类别本次访问/调用中最大的 `max(t, end_t)` |
| `events` | 非拒绝记录的事件串 `t:count:flags;...`：`flags` 位 1 表示后台/息屏，位 2 表示调用；用于重算峰值 60 分钟与 `SystemShare` 槽位规则 |
| `denied_events` | 被拒绝访问的事件串 `t:count;...`，用于重算拒绝频次 |

- 计算：`ReportBuilder` 对某个小时读两侧各 65 秒的上下文（`PAD_MS`）一起分类后只保留起点落在该小时的记录，保证跨小时的调用配对、吸收与 `recordedAs` 判定和全量报告一致；单小时重建一次读出跨界会话（`forEachAccessSpanningBefore`）、窗口访问与调用，再在内存按 uid 分组逐个 `classify`（固定 4 条查询，不再按 uid 各查一遍）；起点早于上下文、但仍跨入上下文的长会话经 `forEachAccessSpanningBefore`（走 `access_span`）作为只参与匹配、不参与计数的上下文加入（全量报告对起点早于窗口 `from`、仍跨入 `from - PAD_MS` 之后的会话按同一口径补上下文）。写入 `insertAccess`、`insertCall` 或 `closeSession` 改动某小时时往 `hour_dirty` 记范围：`insertAccess` 标 `t - PAD_MS` 到 `max(t, end_t) + PAD_MS` 覆盖的小时，`insertCall` 只在真正插入一行（未被 `INSERT OR IGNORE` 忽略）后标同样范围，`closeSession` 从会话起点标到新结束时刻（含两侧余量）；同步的离散历史页与事件页经 `MingjiStorage.writeBatch(db) { ... }` 在同一事务内由 `HourDirtyBatch` 收集小时，提交前用多值 `INSERT OR IGNORE` 一次写入（每 200 小时一段）并 `UPDATE hour_dirty SET seq = seq + 1`，失败或未提交则随事务回滚并丢弃，单条写入仍立即标脏。下次摘要只重建脏小时与缺失小时。每个小时的“读明细、算摘要”在 `MingjiStore.rebuildHourSummary` 的事务外完成，随后在短写事务核对 `hour_dirty.seq`：序号未变才写缓存、标已建并清脏标记，计算期间又被写入则放弃写入并保留脏标记等下次重建（返回 false，摘要走原始记录）。`uids()` 只问窗口内的调用方（`forEachAccess` 只输出起点落在窗口内的行，窗口前的行仅作系统记录去重上下文），摘要按 uid 读取时只在窗口开始处回看一次仍跨入窗口的长记录。`MingjiStore.hourSummaryRows` 委托独立出来的 `HourSummaryCache` 按整点在内存缓存未变脏小时的已解码行；记录标脏、替换或重建该小时、整批重置时失效对应缓存（`prune` 清空缓存），并发读通过 epoch 避免把旧结果写回缓存；`prune` 按表统计删除行数，只有删了 `access`/`call`/`hour_summary` 行才清解码小时缓存，删了 `connection`/`dns` 行才递增对应修订号，删了任意行才递增 `dataRevision`；`hour_summary_built` 空小时标记与 `hour_dirty` 脏批次的写入都由 `MingjiStore` 管理，`HourDirtyBatch` 与修改修订号的批内标记按打开 `writeBatch` 的线程归属（别的线程的写入不算该批次、直接落库并立即递增）；`connectionsRevision` 在含连接写入的 `writeBatch` 提交后（批外单独写入时立即）与 `prune` 删了 `connection` 行后递增，`dnsRevision` 只在 `prune` 删了 `dns` 行（可能重排 rowid）时递增、追加不加，供报告域名索引按修订号与窗口起点缓存并按 rowid 增量读（`forEachLookupAfter` 只把 `rcode = 0` 的正向应答交给索引，负应答只推进游标）；`latestConnectionTime()` 取 `connection` 最新 `t`（空表 `Long.MIN_VALUE`，接口默认 `Long.MAX_VALUE`），供报告构建按起始时刻缓存合并会话并判断缓存是否已覆盖最新连接；`connectionsRevision`、`dailyRevision`、`dataRevision` 与 `dnsRevision` 均为 `TableRevisions` 里的原子计数，`dataRevision()` 随访问、调用、连接、进程、通知、会话、审计、期望、更新记录、系统计数与逐日汇总的写入/更新/清理递增，批内写入延迟到提交成功后递增、回滚不递增，别的线程写入立即递增（接口默认 `Long.MIN_VALUE` 表示未知，刷新按有变化处理），供刷新判断是否无需重建；嵌套 `writeBatch` 在取得事务后被拒绝且不扰动外层批次。
- 失效与重建：`HourSummaryRow.version` 对规则类别/操作/调用/`recordedAs`、`checkedOps`、`activeOnlyOps`、`callConfirmedOps`、白名单 JSON 与定位提供方清单做 SHA-256（v21 起摘要计算口径版本升为 `v20`，旧缓存版本不一致时整批清空重建）；版本与 `meta_text` 不一致时清空全部小时并整体重建。白名单本身也在读取明细时过滤，因此缓存只保存过滤后的结果；"符合预期"标记仍在读取时由 `SplitAttention` 过滤，不需要重建。
- 清理：`prune(before)` 删除起点早于 `before` 的小时及其 built/dirty 标记（包含含被裁记录的整点）。首页卡片与总览曲线、关注项、应用页摘要、`By app` / `By type` 与关注详情读小时摘要；时间线、分组页、记录详情、应用页明细列表与导出仍读明细记录，详见 [PRD](PRD.md) 4-D。

## 3. 事件缓冲格式

探针把观察到的事件追加为 JSON 行，一行一条，按序号写入分段文件：

| 字段 | 含义 |
|---|---|
| `seq` | 单调递增序号，跨重启保持；缺口即丢失 |
| `epoch` | 探针实例代号，App 用它判断游标是否仍有效 |
| `kind` | `access`、`active`、`call`、`net`、`proc_start`、`monitor`、`history` |
| 其余 | 随 `kind` 变化，字段与对应表一致 |

启用加密（探针 `config.json` 里有 App 下发的 `spoolKey` 即启用）后，格式为：

- 新段第一行是段头：`{"spool":1,"key":"<Base64 的 RSA-OAEP(SHA-256, MGF1-SHA-1) 包装后的 AES-256 段密钥>"}`。
- 之后每条事件一行：`{"seq":N,"seg":<段首 seq>,"enc":"<Base64 的 12 字节 IV ‖ AES-256-GCM 密文与 16 字节 tag>"}`；GCM 附加认证数据为 `mingji-spool-v1:<段首 seq>`；`seq` 保留明文以支持分页与缺口检测。
- 明文字段所在行为未加密事件（旧探针或未配置公钥时产生）。明文段与密文段可同时存在于同一缓冲目录（不同分段文件），但同一段内不混写：换钥、启用或停用加密都会关闭当前段，下一条事件开新段，升级前留下的明文尾段不会被续写成密文，密文尾段也不会续写成明文。
- `readEvents` 分页结果新增 `keys` 对象（仅含本页发送了密文的段的包装密钥，按段首 `seq` 为键）；App 用 Keystore 私钥解出段密钥（缓存最近 16 段）。缺包装密钥、密钥不匹配或解密失败时，该条按丢失计 1 并继续，不阻塞同页其余事件。

分段文件以首条序号命名；App 读完后删除已读分段。分页读取时每段记住上次消费到的序号与字节偏移，下一页从该偏移继续，只有游标回退、文件变短或分段被删时才从头重扫。缓冲超过上限（默认按设置，0 为不限）或空间不足时丢弃最旧分段。

## 4. 系统记录的读取格式

- **逐条访问历史**：`readDiscreteHistory` 返回一页 `{events:[{t,end,…}], next, more}`，`next` 是增量游标；读到末页才算读完，页中条数少不代表结束。
- **分时段计数**：`readHistoricalOps(since, skip, max)` 返回 `[{from, to, ops:[{pkg,uid,op,fg,bg,fgRejected,bgRejected,durationMs}]}]`；读到末页即为完整报告，空结果表示该窗口已无计数。读取失败会抛出（见 [ADR 0002](ADR/0002-readback-or-report.md)）。

## 5. 保留与清理

- 监测记录保留 **30 天**（`MonitorReportFlow.KEPT_DAYS`），每小时清理一次，顺序是先由现存明细汇总 `day_coverage`（失败则本轮不清理，下小时重试），再：`access`、`call`、`connection`、`dns`、`process_start`、`monitor_event` 删除早于窗口的行；`op_history` 删除整段早于窗口的槽位（`span_to` 不晚于截止时间）；`session` 删除已结束且早于窗口的；`hour_summary` 及其 `hour_summary_built`/`hour_dirty` 删除起点早于截止时刻的小时（缓存是可重建的）。
- `user_action` 与 `package_event` 不随窗口删除：它们体积小，且构成应用的管理历史。
- `daily_agg` 与 `day_coverage` 保留 **180 天**（`DailyAgg.KEEP_DAYS` / `DayCoverage.KEEP_DAYS`），由同一每小时清理经 `pruneDaily` 按本地日删除更早的行；`app_expectation`、`app_update_baseline` 与 `app_update_note` 同样不随 30 天窗口删除。
- 导出、概览、排行都只覆盖保留窗口内的数据；一次监测超过 30 天时，“本次”概览和通知摘要只统计仍在保留期内的最近 30 天。首页「更早趋势（按天汇总）」卡只读选中窗口之前的整日 `daily_agg` 监测口径合计（`count − system_count`），不读已过期的明细；处理之后、更新后变化等对比仍按各自时间窗读取明细。`raw/daily_counts.csv` 同样来自 `daily_agg`（两列都给），按导出用户与应用范围过滤；`raw/day_coverage.csv` 来自 `day_coverage`，整机级、按导出窗口的 180 天范围取行。

## 6. 证据分级

导出的"## How these numbers were seen"表与界面的标签用同一套四档，取值来自 `data/Evidence.kt`：

| 档 | 含义 | 典型记录 |
| --- | --- | --- |
| `reported` | 系统自己说的 | AppOps 访问记录、事件日志的进程启动、用户在本应用里做的操作 |
| `inferred` | 由多个信号凑出来的 | 连接归属（socket 表按 uid 读取） |
| `partial` | 知道一部分、缺一部分 | Binder 追踪到的调用（只有请求、没有结果）、按时段合并的系统计数、本地转发的 DNS（Private DNS 要求加密时暂停记录，应用内加密 DNS 不可见） |
| `unobserved` | 系统没有信号，记录无法显示 | 文件读取、加密 DNS 的域名 |

写入位置：导出在 `## How these numbers were seen` 表里逐项规定；界面在时间线每条记录下方（`TimelineItem.evidence()`）、应用详情的"系统计数"与"网络活动"分节标题、排行榜数值旁用 `EvidenceBadge` 标出。

## 7. 时间与显示

所有时间戳是毫秒级 Unix 时间。导出时按导出时的本地时区写成本地时间与 `time_ms` 两列；曲线按本地日历分桶，跨夏令时的一天是 23 或 25 小时。
