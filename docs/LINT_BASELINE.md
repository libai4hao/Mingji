# `lintRelease` 基线

用于后续 code review 对照：先看本次改动是否新增 lint 问题或抬高既有计数，不把既有告警数量当成新问题。基线以 `:app:lintRelease` 为准，CI 也跑同一任务，本地与 CI 用同一份基线衡量增量。

## 当前基线

| 项 | 值 |
|---|---|
| 版本 / 提交 | `0.17.6`（2026-12-25 在 0.17.5 上复核：`UseKtx` 由 28 增至 30，其余计数不变；2026-12-29 复核当前 `main`：`MingjiStore` 两处事务改用 `SQLiteDatabase.transaction`，计数保持 0 error / 61 warning / 3 hint，`UseKtx` 30；2026-12-30 架构收尾（`writeBatch`、`HourSummaryCache`、`AppFacts`/`assemble`、连接会话缓存）后 `UseKtx` 由 30 降至 28，其余计数不变，0 error / 59 warning / 3 hint） |
| 工具链 | Gradle `9.9.4`、AGP `9.5.3`（内置 Kotlin）、Kotlin `2.5.0`（Compose 编译器插件）、JDK 17、`compileSdk = 37`（minor 2）、`targetSdk = 36`、build-tools `37.0.0` |
| 依赖 | Compose BOM `2026.12.00`、coroutines `1.11.0`、lifecycle `2.11.1`、core-ktx `1.20.0`、activity-compose `1.13.1`、appcompat `1.8.0`、org.json `20261213`（仅测试）、Robolectric `4.18.1`（测试固定 SDK 34 与对应 runtime jar） |
| 命令 | `cd code && ./gradlew :app:lintRelease`（Windows：`.\gradlew.bat :app:lintRelease`，需 `JAVA_HOME` 指向 JDK 17） |
| 结果 | **0 error / 59 warning / 3 hint**，构建成功（报告路径：`code/app/build/reports/lint-results-release.{txt,html,xml}`，构建产物不入库） |

按问题类型统计：

| Issue ID | 级别 | 数量 | 归类 / 说明 |
|---|---|---:|---|
| `UseKtx` | Warning | 28 | 代码风格：可用 KTX 扩展替代的调用 |
| `UnusedResources` | Warning | 17 | 未引用的字符串/资源，均为误报：`appop_*` 与 `access_group_*` 由 `getIdentifier("appop_${rule.label}", …)` / `getIdentifier("access_group_$key", …)` 动态取用（`ui/AppAccessScreen.kt`、`ui/AccessUi.kt`），不要按 lint 提示删除 |
| `PluralsCandidate` | Warning | 5 | 可改为 plurals 的字符串格式 |
| `TrustAllX509TrustManager` | Warning | 2 | 来自第三方依赖 jar（配对链路使用的库），非本仓库源码 |
| `UseOfNonLambdaOffsetOverload` | Warning | 3 | Compose `offset` 重载风格提示 |
| `ChromeOsAbiSupport` | Warning | 1 | 仅打包 `arm64-v8a`，不支持 ChromeOS x86 模拟环境 |
| `ModifierParameter` | Warning | 1 | `ui/FastScroller.kt` 的 `Modifier` 参数风格提示 |
| `OldTargetApi` | Warning | 1 | `targetSdk = 36` 低于 `compileSdk = 37` 是刻意选择：先验证 Android 16，再评估 Android 17 行为 |
| `NotShrinkingResources` | Warning | 1 | `isMinifyEnabled = true` 未同时开 `isShrinkResources`：规则文案由 `getIdentifier` 动态读取，贸然开资源压缩会误删 |
| `AutoboxingStateCreation` | Hint | 3 | 建议用 `mutableIntStateOf` 等替代装箱状态 |

以上 0 error；59 条 warning 中 54 条为代码/资源风格或 Compose 写法（`UseKtx` 28、`UnusedResources` 17、`PluralsCandidate` 5、`UseOfNonLambdaOffsetOverload` 3、`ModifierParameter` 1），3 条为工具链/配置提示（`OldTargetApi` 1、`ChromeOsAbiSupport` 1、`NotShrinkingResources` 1），2 条来自第三方依赖 jar；另有 3 条 hint。合计 59 warning + 3 hint = 62 条。

## detekt 吞异常规则

除 Android Lint 外，CI 还通过根工程的 `detekt` 任务运行两个异常处理规则，范围是 `app` 与 `core:*` 的主源码：

| 项 | 值 |
|---|---|
| 工具 | detekt CLI `1.23.8`（由 `code/build.gradle.kts` 的 `detektCli` 配置解析；不使用 Gradle 插件，避免插件支持的 Gradle 版本滞后于本项目的 Gradle 9.9.4 / AGP 9.5.3） |
| 规则 | 仅 `exceptions` 下的 `SwallowedException` 与 `TooGenericExceptionCaught`，其余规则集全部关闭（配置：`code/config/detekt-swallowed.yml`） |
| 命令 | `cd code && ./gradlew detekt`（Windows：`.\gradlew.bat detekt`） |
| 基线 | `code/config/detekt-baseline.xml`，26 条签名（按 `规则:文件:类:异常变量` 去重，覆盖 39 处既有捕获，均为边界处的尽力而为或系统调用防御） |
| 结果 | 当前构建成功，0 条新增问题；报告写入 `code/build/reports/detekt/swallowed.xml`（不入库） |

规则使用方式：

- **新增代码不再引入**：新写的 `catch (e: Exception)` / `catch (e: Throwable)` 或吞掉原始异常的捕获会让 `detekt` 失败；请捕获具体异常，或改用 `ignoringFailure` 等明确表达“尽力而为”的辅助函数。
- **确属边界防御**：若必须保留宽泛捕获（例如探针/回调边界），在该处加 `@Suppress("TooGenericExceptionCaught")` 或 `@Suppress("SwallowedException")` 并在注释里写明原因，不要修改基线文件。
- **存量已冻结**：基线按签名匹配，不随行号移动；`MonitorController` 拆分或方法移动不会让基线失效。只有确实修掉了存量问题，才同步删去对应基线条目。

## 使用与更新规则

- **对比增量**：改代码后重跑 `:app:lintRelease`，若出现新的 Issue ID，或某 ID 数量高于上表，视为本次新增问题，需修正或在 review 中说明理由。
- **允许下降**：数量下降时无需保留旧数字，可在本次提交或随后的文档提交中更新本表。
- **工具链/依赖升级导致漂移**：AGP、Gradle、Kotlin、Compose BOM 或依赖升级后，`NewerVersionAvailable`/`OldTargetApi` 等计数可能变化；在升级同一提交中重跑 lint，并把上表与版本行更新为新基线，写明原因。
- **不追求清零**：存量风格提示与版本升级提示不阻塞改动；新代码不应引入 `UseKtx`、`ModifierParameter`、`AutoboxingStateCreation` 等可避免的问题。
- **基线之外**：`lintRelease` 0 error 是发布前硬门槛；`detekt` 吞异常规则、`check_repository.py`、四模块单测与真机验证要求见 [PRD](PRD.md) 第 9 节与 [CONTRIBUTING](../CONTRIBUTING.md)。
