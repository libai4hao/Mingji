# `lintRelease` 基线

用于后续 code review 对照：先看本次改动是否新增 lint 问题或抬高既有计数，不把既有告警数量当成新问题。基线以 `:app:lintRelease` 为准，CI 也跑同一任务，本地与 CI 用同一份基线衡量增量。

## 当前基线

| 项 | 值 |
|---|---|
| 版本 / 提交 | `0.16.1` / `1f98abf`（2026-12-17 复验，`NewerVersionAvailable` 仍为 2） |
| 工具链 | Gradle `8.14.5`、AGP `8.13.2`、Kotlin `2.1.0`、JDK 17、`compileSdk = 35`、`targetSdk = 35` |
| 命令 | `cd code && ./gradlew :app:lintRelease`（Windows：`.\gradlew.bat :app:lintRelease`，需 `JAVA_HOME` 指向 JDK 17） |
| 结果 | **0 error / 62 warning / 3 hint**，构建成功（报告路径：`code/app/build/reports/lint-results-release.{txt,html,xml}`，构建产物不入库） |

按问题类型统计：

| Issue ID | 级别 | 数量 | 归类 / 说明 |
|---|---|---:|---|
| `UseKtx` | Warning | 28 | 代码风格：可用 KTX 扩展替代的调用 |
| `UnusedResources` | Warning | 17 | 未引用的字符串/资源，均为误报：`appop_*` 与 `access_group_*` 由 `getIdentifier("appop_${rule.label}", …)` / `getIdentifier("access_group_$key", …)` 动态取用（`ui/AppAccessScreen.kt`、`ui/AccessUi.kt`），不要按 lint 提示删除 |
| `NewerVersionAvailable` | Warning | 2 | 依赖有更新版本（依赖升级提示，非缺陷） |
| `PluralsCandidate` | Warning | 5 | 可改为 plurals 的字符串格式 |
| `TrustAllX509TrustManager` | Warning | 2 | 来自第三方依赖 jar（配对链路使用的库），非本仓库源码 |
| `UseOfNonLambdaOffsetOverload` | Warning | 3 | Compose `offset` 重载风格提示 |
| `AndroidGradlePluginVersion` | Warning | 1 | 工具链有更新版本（Gradle） |
| `ChromeOsAbiSupport` | Warning | 1 | 仅打包 `arm64-v8a`，不支持 ChromeOS x86 模拟环境 |
| `GradleDependency` | Warning | 1 | 依赖版本更新提示 |
| `ModifierParameter` | Warning | 1 | `ui/FastScroller.kt` 的 `Modifier` 参数风格提示 |
| `OldTargetApi` | Warning | 1 | 有比 `targetSdk = 35` 更新的平台版本可用 |
| `AutoboxingStateCreation` | Hint | 3 | 建议用 `mutableIntStateOf` 等替代装箱状态 |

以上 0 error；62 条 warning 中 54 条为代码/资源风格或 Compose 写法（`UseKtx`、`UnusedResources`、`PluralsCandidate`、`UseOfNonLambdaOffsetOverload`、`ModifierParameter`），6 条为工具链/依赖版本提示（`NewerVersionAvailable` 2、`AndroidGradlePluginVersion` 1、`GradleDependency` 1、`OldTargetApi` 1、`ChromeOsAbiSupport` 1），2 条来自第三方依赖 jar；另有 3 条 hint。合计 62 warning + 3 hint = 65 条。

## 使用与更新规则

- **对比增量**：改代码后重跑 `:app:lintRelease`，若出现新的 Issue ID，或某 ID 数量高于上表，视为本次新增问题，需修正或在 review 中说明理由。
- **允许下降**：数量下降时无需保留旧数字，可在本次提交或随后的文档提交中更新本表。
- **工具链/依赖升级导致漂移**：AGP、Gradle、Kotlin、Compose BOM 或依赖升级后，`NewerVersionAvailable`/`OldTargetApi` 等计数可能变化；在升级同一提交中重跑 lint，并把上表与版本行更新为新基线，写明原因。
- **不追求清零**：存量风格提示与版本升级提示不阻塞改动；新代码不应引入 `UseKtx`、`ModifierParameter`、`AutoboxingStateCreation` 等可避免的问题。
- **基线之外**：`lintRelease` 0 error 是发布前硬门槛；`check_repository.py`、三模块单测与真机验证要求见 [PRD](PRD.md) 第 9 节与 [CONTRIBUTING](../CONTRIBUTING.md)。