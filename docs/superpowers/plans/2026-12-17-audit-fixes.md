# 审计报告 10 项修复 Implementation Plan

> **历史快照（2026-12-17）**：本文是当时审计修复的执行计划，保留原始任务书与验收记录，不随代码演进维护。文中文件行号、测试文件名（如 `LogExportWriteTest.kt`，现拆分为 `LogExportAtomicTest.kt` 与 `LogExportSummaryTest.kt`）和勾选状态可能已过时；当前架构、测试口径与待办请以 `docs/CODE_MAP.md`、`docs/PRD.md`、`CHANGELOG.md` 为准。

> **For agentic workers:** REQUIRED SUB-SKILL: 使用 superpowers:executing-plans 逐任务执行。步骤用 `- [ ]` 跟踪。

**Goal:** 修复代码审计发现的 10 个问题（备份提交窗口/测试、更新 manifest 选取、断点续传清理、下载校验测试、导出临时文件、CI 摘要校验、篡改备份状态、DNS 快照原子性、requeue rcode），全部由单元测试锁定。

**Architecture:** 每个 finding 一项独立改动，按 6 个模块分组。凡涉及难测的 Android 运行时依赖（PackageManager、SAF Uri、网络）处，提取 internal 纯函数/可注入 lambda 做单测；能用 Robolectric 直接测的（AppBackups）就用真实文件系统。不引入新依赖，遵循仓库现有 Kotlin/JUnit/Robolectric 风格。

**Tech Stack:** Kotlin、JUnit4、Robolectric（`@RunWith(RobolectricTestRunner::class) @Config(sdk=[34])`）、Python 3 + unittest（check_repository.py）、Gradle wrapper `code/gradlew`。

**Spec:** 本会话审计报告（用户已确认全部 10 项）；原始发现与 Fix 摘要见下「审计发现清单」。

## Global Constraints

- 不新增任何依赖；Robolectric runtime jar 已由 `code/app/build.gradle.kts:66-99` 离线预置。
- 测试文件放在 `code/app/src/test/java/com/libai4hao/mingji/`，与被测包同路径；无特别说明均为纯 JUnit（`org.junit.Test` + `org.junit.Assert.*`）。
- 中文文档：本计划与后续说明用中文；代码标识符/注释遵循仓库既有风格（英文）。
- 不主动 git commit；改动完成后汇报，由用户决定是否提交。
- PowerShell 7：运行 gradle 用 `pwsh`，形如 `pwsh -Command "...\gradlew test --tests ..."`。

## Review Focus

- **备份读取的身份校验**：`create()` 先落盘目录后写 identity，崩溃窗口会留下「无身份」备份；任何人放入目录的文件夹也可能被当成有效备份。修复后 `list()`/`get()` 必须只返回通过 `matchesIdentity` 的备份（Task 1 测试）。
- **陈旧 CDN manifest**：jsDelivr `@release-assets` 镜像的 `release.json` 可能落后于 GitHub Release；`check()` 必须在多个源中取版本最新者，不能命中第一个就返回（Task 2 测试）。
- **断点续传的半成品文件**：下载中断后再次调用不能把已下载的 `target` 删掉；只能清理其它陈旧文件（Task 3 测试）。
- **安装前校验链**：digest 不符必须拒绝安装；这是当前无法单测的 PM 依赖路径，提取可注入 gate（Task 4 测试）。
- **导出到 SAF 的部分写入**：压缩过程抛异常时，目标 Uri 不能留下半个 zip；先写临时文件再复制（Task 5 测试）。
- **发布清单的摘要字段**：`docs/release.json` 的 `sha256`/`size_bytes` 若被手改且未与 CI 生成值比对，仓库检查发现不了（Task 6 测试）。
- **备份被篡改/伪造**：必须与「未验证」区分出独立状态，界面不得显示「恢复」（Task 7 测试）。
- **DNS 配置撕裂**：`choose()` 分两次写 upstream/servers，查询可能读到上游新、服务器旧的组合（Task 8a）。
- **Requeue 吞掉 rcode**：NODATA(NXDOMAIN→0) 重入队列后合并新应答时 rcode 丢失（Task 8b 测试）。

---

## 审计发现清单（范围来源）

| # | 位置 | 问题 | Fix |
|---|---|---|---|
| F1 | `AppBackups.kt:179-186` | `read()` 无身份校验 | `read(dir,pkg)` 要求 `matchesIdentity`，更新 4 处调用 |
| F2 | `Updates.kt:136-162` | `check()` 命中第一个 manifest 就返回 | 收集所有源，选最新 |
| F3 | `LogExport.kt:36-126` | 直写 SAF Uri | 临时文件成功后复制 |
| F4 | `check_repository.py:261-293` | 不校验 sha256/size | 与 CI 生成 manifest 比对 |
| F5 | `Updates.kt:197-211` | 续传时删掉 target | 只删陈旧文件 |
| F6 | 无 `AppBackupsTest.kt` | 缺备份测试 | 新建 Robolectric 测试覆盖 F1 |
| F7 | `MonitorController.kt:515-529,631` | 篡改备份复用「未验证」状态 | 独立 `BACKUP_TAMPERED` 状态 + 文案 + UI |
| F8 | `DomainVpnService.kt:69-99,256-287` | upstream/servers 分开写 | 单一 `NetworkSnapshot` 原子替换 |
| F9 | `DomainVpnService.kt:487-493` | requeue 丢 rcode | copy 时带 `rcode = l.rcode` |
| F10 | `Updates.kt:267-280` | 校验链无可测入口 | 提取可注入 `isUpgrade` gate 单测 |

---

### Task 1: 备份读取强制身份校验（F1 + F6）

**Files:**
- Modify: `code/app/src/main/java/com/libai4hao/mingji/data/AppBackups.kt:34-47,104-114,151-152,179-186`
- Create: `code/app/src/test/java/com/libai4hao/mingji/data/AppBackupsTest.kt`

**Interfaces:**
- Produces: `AppBackups.read(dir: File, pkg: String): BackupInfo?` — 内部先 `matchesIdentity(dir,pkg)` 再解析 manifest；`list()`/`get()`/`create()`/`restorePrevious()` 均传 pkg。

- [ ] **Step 1: 写失败测试** — `AppBackupsTest.kt`（Robolectric）：用 `RuntimeEnvironment.getApplication()` 构造 AppBackups；在 `root` 下建目录 `com.bad` 写入合法 manifest + apk 但**不写** identity，断言 `list()` 与 `get("com.bad")` 返回空；再复制 `identities/com.bad.json`（内容来自合法 META）后断言能返回。
- [ ] **Step 2: 跑测试确认红** — `pwsh -Command "cd code; .\gradlew test --tests '*AppBackupsTest'"`；预期编译失败（read 签名不匹配）或断言失败。
- [ ] **Step 3: 实现** — 改 `read` 签名为 `(dir: File, pkg: String)`，开头 `if (!matchesIdentity(dir,pkg)) return null`；四处调用分别传 `it.name` / `pkg`。
- [ ] **Step 4: 跑测试确认绿** — 同 Step 2 命令；预期 PASS。
- [ ] **Step 5: 提交（可选）** — 由用户决定，本计划执行阶段不主动 commit。

### Task 2: 多源 manifest 取最新（F2）

**Files:**
- Modify: `code/app/src/main/java/com/libai4hao/mingji/update/Updates.kt:136-162`
- Test: `code/app/src/test/java/com/libai4hao/mingji/update/UpdateSourceSelectionTest.kt`

**Interfaces:**
- Produces: `internal fun pickNewestRelease(candidates: List<Pair<String, ReleaseInfo>>): Pair<String, ReleaseInfo>?` — 用 `VersionComparator.isNewer` 比较，空列表返回 null。

- [ ] **Step 1: 写失败测试** — 构造三个 ReleaseInfo（versionName "1.0"/"1.2"/"1.1"，versionCode 1/3/2），断言 `pickNewestRelease` 返回 "1.2" 那一对；空列表返回 null。
- [ ] **Step 2: 跑测试确认红** — `.\gradlew test --tests '*UpdateSourceSelectionTest'` 编译失败（函数不存在）。
- [ ] **Step 3: 实现** — 提取纯函数；改 `check()`：遍历 `sources`（URL 列表），逐个 try parse，收集成功者，最后调用 `pickNewestRelease` 并返回其 first/second；全部失败才抛异常。
- [ ] **Step 4: 跑测试确认绿** — 同 Step 2；预期 PASS。
- [ ] **Step 5: 提交（可选）**。

### Task 3: 续传不清空目标文件（F5）

**Files:**
- Modify: `code/app/src/main/java/com/libai4hao/mingji/update/Updates.kt:197-211`
- Test: `code/app/src/test/java/com/libai4hao/mingji/update/UpdateSourceSelectionTest.kt`（追加）

**Interfaces:**
- Produces: `internal fun staleUpdateFiles(files: List<File>, target: File): List<File>` — 返回除 target 外的全部文件。

- [ ] **Step 1: 写失败测试** — 三个 File 列表，target 为其中一个，断言返回另外两个（顺序无关）。
- [ ] **Step 2: 跑测试确认红** — 同 Task 2 测试类，编译失败。
- [ ] **Step 3: 实现** — 提取纯函数；`download()` 开头用 `staleUpdateFiles(updateDir.listFiles().orEmpty().toList(), target)` 删除，不再删 target。保留方法内重试逻辑。
- [ ] **Step 4: 跑测试确认绿**。
- [ ] **Step 5: 提交（可选）**。

### Task 4: 下载校验 gate 可测（F10）

**Files:**
- Modify: `code/app/src/main/java/com/libai4hao/mingji/update/Updates.kt:267-280`
- Test: `code/app/src/test/java/com/libai4hao/mingji/update/UpdateVerifyTest.kt`

**Interfaces:**
- Produces: `internal fun verifyDownload(file: File, info: ReleaseInfo, isUpgrade: (File) -> Boolean): Boolean` — size 不符、sha256 不符、isUpgrade 为 false 任一即返回 false；全通过 true。`verifyDownload(file, info)` 公开重载仍用 PM 版 `isUpgradeOfThisApp()`。

- [ ] **Step 1: 写失败测试** — 临时文件写 "abc"，构造 ReleaseInfo(size_bytes=3, sha256=正确值, versionCode=42...)；断言：正确值 true；size 改 4 → false；sha 改错 → false；isUpgrade 返回 false → false。用 `@Rule TemporaryFolder`。
- [ ] **Step 2: 跑测试确认红** — 编译失败/断言失败。
- [ ] **Step 3: 实现** — 重载签名加 `isUpgrade` 参数；原无参版本委托并传 `::isUpgradeOfThisApp`；digest 用 `sha256()`（已有）。
- [ ] **Step 4: 跑测试确认绿**。
- [ ] **Step 5: 提交（可选）**。

### Task 5: 导出临时文件原子落盘（F3）

**Files:**
- Modify: `code/app/src/main/java/com/libai4hao/mingji/data/LogExport.kt:36-126`
- Test: `code/app/src/test/java/com/libai4hao/mingji/data/LogExportWriteTest.kt`

**Interfaces:**
- Produces: `internal fun writeZip(out: OutputStream, store: MingjiStore, device: String?, from: Long, to: Long, tz: TimeZone)` — 原写入逻辑搬到这里；`write(out,...)` 先写 temp 再复制，finally 删除 temp。

- [ ] **Step 1: 写失败测试** — Robolectric；构造一个 `OutputStream` 包装记录写入字节；让 `store.forEachAccess` 抛异常（构造最小 fake store 或用 Mockito——若无 Mockito 则改用真实空 store + 预置一个会失败的 access）；断言 `write()` 抛异常时目标流字节数为 0。
- [ ] **Step 2: 跑测试确认红** — 当前实现会边写边抛，目标流已有字节。
- [ ] **Step 3: 实现** — `write()` 内创建 `context.filesDir/export-tmp-<random>.zip`，用 `writeZip(FileOutputStream(temp), ...)`，成功后 `FileInputStream(temp).copyTo(out)`，finally `temp.delete()`。
- [ ] **Step 4: 跑测试确认绿**。
- [ ] **Step 5: 提交（可选）**。

### Task 6: CI 摘要字段校验（F4）

**Files:**
- Modify: `code/scripts/check_repository.py:261-293,317-343`
- Test: `code/scripts/test_check_repository.py`（如不存在则新建）

**Interfaces:**
- Produces: `published_manifest_errors(published: dict, generated: dict) -> list[str]` — 比对 `sha256` 与 `size_bytes` 是否相等；`manifest_errors()` 新增可选参数 `generated: dict|None`。

- [ ] **Step 1: 写失败测试** — 两个 dict：sha/size 一致 → 空列表；sha 不同 → 含 "sha256"；size 不同 → 含 "size_bytes"。
- [ ] **Step 2: 跑测试确认红** — `pwsh -Command "cd code; python -m unittest scripts.test_check_repository -v"` 失败。
- [ ] **Step 3: 实现** — 加纯函数与 CLI：新增子命令 `check-published --published docs/release.json --generated <path>`，或在 `manifest_errors` 内比对由 `release.py` 生成的 `identity.json`（CI 里路径为 `$RUNNER_TEMP/release/identity.json`）。本地仓库无生成产物时校验退化为格式检查（64 hex / 正整数）+ 与 `docs/release.json` 中自身 commit 字段一致性。
- [ ] **Step 4: 跑测试确认绿**。
- [ ] **Step 5: 提交（可选）**。

### Task 7: 篡改备份独立状态（F7）

**Files:**
- Modify: `code/app/src/main/java/com/libai4hao/mingji/MonitorController.kt:515-529,600-640`
- Modify: `code/app/src/main/java/com/libai4hao/mingji/ui/AppManagePanel.kt:125-150`
- Modify: `code/app/src/main/java/com/libai4hao/mingji/ui/ManageLogScreen.kt:153-168`
- Modify: `code/app/src/main/res/values/strings.xml:576-579`、`code/app/src/main/res/values-zh/strings.xml:568-571`
- Test: `code/app/src/test/java/com/libai4hao/mingji/ManageStatusTest.kt`

**Interfaces:**
- Produces: `ManageStatus.BACKUP_TAMPERED`；`internal fun manageStatusFor(failure: String?): ManageStatus` — null → OK；含 "backup" 且身份/摘要失败 → TAMPERED；其它 → 原逻辑。

- [ ] **Step 1: 写失败测试** — 断言各 failure 字符串映射到预期状态；TAMPERED 分支必须能命中。
- [ ] **Step 2: 跑测试确认红**。
- [ ] **Step 3: 实现** — 加枚举项 + 纯函数；在两个 UI 的 `when` 加分支（`R.string.manage_backup_tampered(_explanation)`）；en/zh strings 各加两条；`MonitorController` 映射失败时优先走 TAMPERED。
- [ ] **Step 4: 跑测试确认绿 + 编译通过**（`.\gradlew test`）。
- [ ] **Step 5: 提交（可选）**。

### Task 8a: DNS 快照原子性（F8）

**Files:**
- Modify: `code/app/src/main/java/com/libai4hao/mingji/dns/DomainVpnService.kt:69-99,250-290`

**Interfaces:**
- Produces: `private data class NetworkSnapshot(val network: Network?, val servers: List<InetAddress>, val privateDns: Boolean)`；单一 `@Volatile private var snapshot: NetworkSnapshot`；`choose()` 一次赋值；`answerTcpQuery()`/`forward()` 各读一次到本地 val。

- [ ] **Step 1: 验证方法** — 本项偏并发正确性，纯单测难以稳定复现撕裂；用 `grep`/`read` 核对改动后只有一处 `@Volatile` 保存点、读取点各一次。不新增不稳定测试。
- [ ] **Step 2: 实现** — 合并字段，改写入/读取点。
- [ ] **Step 3: 编译与现有 DNS 测试通过** — `.\gradlew test --tests '*Domain*'`。

### Task 8b: Requeue 保留 rcode（F9）

**Files:**
- Modify: `code/app/src/main/java/com/libai4hao/mingji/dns/DomainVpnService.kt:487-493`
- Test: `code/app/src/test/java/com/libai4hao/mingji/dns/DomainRecorderTest.kt`（追加）

**Interfaces:**
- Produces: `DomainRecorder.requeue()` 的 copy 增加 `rcode = l.rcode`。

- [ ] **Step 1: 写失败测试** — `ask(q, rcode=3)` → `answer(..., rcode=3)` → `answer(..., rcode=0)` → requeue 合并后 `record.rcode == 0` 且 answers 为两条；当前实现保留首次的 NXDOMAIN(3)，断言失败。
- [ ] **Step 2: 跑测试确认红**。
- [ ] **Step 3: 实现** — requeue 的 `seen.copy(...)` 加 `rcode = l.rcode`。
- [ ] **Step 4: 跑测试确认绿**。
- [ ] **Step 5: 提交（可选）**。

---

## 执行顺序与回滚

- 顺序：Task 1 → 2 → 3 → 4 → 5 → 6 → 7 → 8a → 8b。每项独立可回退（`git checkout -- <file>` 单文件）。
- 验证：每 task 跑对应测试；全部完成后跑一次全量 `.\gradlew test` + `python -m unittest discover code/scripts`。
- 风险：Task 5/7 涉及 UI 与 SAF，需保证编译通过；Task 6 若 CI 无生成 manifest，退化为格式校验（已在接口中写明）。

## 执行记录（2026-12-17）

Task 1–7、8a 全部按计划实现并验证通过；Task 8b 经实测判定为非缺陷，未改实现代码（详见下）。

- 验证命令与结果：`.\gradlew test` BUILD SUCCESSFUL（全量单测，debug/release 变体）；`python -m unittest discover code/scripts` 18 项 OK；`python code/scripts/check_repository.py` 无输出（干净）。
- 执行中修正的两处计划偏差：
  - Task 6：新增的 `digest_format_errors` 让既有 `test_the_published_manifest_matches_the_hand_edited_pages` 变红（夹具 manifest 没有 `sha256`/`size_bytes`），已把这两个字段补进夹具 `agreed`；`test_check_repository.py` 原用 `from scripts import check_repository`，在 `unittest discover` 下 ImportError，改为与 `test_repository.py` 一致的 `from check_repository import ...`。
  - Task 7：计划接口写的是「failure 名含 backup 且身份/摘要失败 → TAMPERED」的模糊匹配，实际 probe 只可能报 `BACKUP_UNVERIFIED`，故实现为 `manageStatusFor(failure)` 精确枚举映射，`else -> FAILED` 保留给未知/缺失名；原 `UNINSTALL && !ok && stillInstalled != true -> UNVERIFIED` 特例留在调用处。
### 独立代码审查与复审（同日）

对工作树 diff 做了一次独立审查（并行子代理，对照计划逐条核对），结论「可以合并」，无 [严重] 项；据此又修了四处真问题并重跑全量验证（`.\gradlew test` BUILD SUCCESSFUL 25s；python 18 项 OK；`check_repository.py` exit 0）：

- `update/Updates.kt`：多源读取改为**整次检查共用一个 12s 预算**（`deadline` + 每源剩余时间作为读超时），避免 3 个源各 12s 累计约 36s 的转圈；`pickNewestRelease` 的「按最高版本选源」保持计划口径（`apkUrl` 仍须通过 `verifyDownload` 的 size/SHA 与签名校验）。
- `core/probe/.../ProbeService.kt:725`：失败文案由 "predates identity verification or has been changed" 改为 "identity is missing or does not match its bytes"，消除与 UI 侧「早于检查 / 已被改动」两类文案的矛盾。
- `dns/DomainVpnService.kt`：删掉 `NetworkSnapshot.privateDns` 死字段（消费方只有 `_strictPrivateDns`）。
- `data/LogExport.kt`：修正 `writeAtomically` 的 KDoc——只有「生成 scratch 失败」时 `out` 才为空；复制中途失败时 `out` 会留下前缀，靠调用方失败路径丢弃。

第二轮复审（同上独立审查者，只读）结论：无 [严重]；提出 3 条 [建议]、2 条 [可选]，据此再修三处并留两条说明：

- `update/Updates.kt`：预算按「剩余源数」分摊（`share = left / (sources.size - index)`），`left < 1` 时置 `SocketTimeoutException` 并 break（不再落入 `NoRelease` 清缓存）；`get()` 新增 `connectMs` 参数并接进 `connectTimeout`，把连接超时也纳入预算——否则前置镜像“连得上读不动”会吃光预算、让排在最后的权威源 GitHub 从未被请求而整次检查 `Failed`。
- `data/AppBackups.kt`：`delete(pkg)` 改为按路径删除 `root/pkg` 与 `root/.previous-pkg` 并清身份文件，不再经 `get(pkg)`；否则“身份与 meta 不一致”的备份被 `list()/get()` 隐藏后既看不见也删不掉，会在 external files 永久残留。新增用例 `delete removes a backup that list and get no longer show`，并实测红→绿（临时回退 `get(pkg)?.dir` 后该测试失败，恢复后 4 项全过）。
- `data/LogExport.kt`：KDoc 二次收窄为“构建失败 → out 为空；复制中途失败 → out 留前缀，由调用方负责不让它被当成导出”。
- 未改：`left.toInt()` 的时钟回拨边界（概率极低）、耗尽预算时若尚无错误归为 `NoRelease` 的语义（已被 `SocketTimeoutException` 分支堵住）。

审查提出、本次**不改**的两项及理由：

- `code/scripts/check_repository.py --generated` 还没接进 CI：`release.yml` 把生成的 `release.json` 直接发到 release 资产，仓库内 `docs/release.json` 由发布后的手工提交更新，若在签名步骤后立刻比对，每次发布都会红。接线时机属于发布流程决策，留给用户定。
- `AppBackupsTest` 端到端覆盖 `create()`/`delete()`：现有测试已覆盖身份匹配/篡改两条主路径，补端到端属于增量收益，按需再加。

- Task 8b（F9）结论：**未复现**。`DomainRecorder.add()` 合并同名 lookup 时已写 `rcode = rcode`（新值胜出）；`requeue()` 的 `seen.copy(...)` 不写 rcode 即保留 `seen.rcode`，而 `seen` 必然是 flush 之后才进 pending 的更新条目，合并结果总是较新的 rcode。新增的 `DomainRecorderTest.theLaterAnswerDecidesTheRcodeOfAMergedRow` 在当前实现上直接通过（红→绿不成立），留作回归护栏。若按原计划加 `rcode = l.rcode`，反而会让较旧的 rcode 覆盖较新的，必须不做。
