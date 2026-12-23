# 参与贡献 · Contributing

简体中文 | [English](#english)

感谢你愿意改进明迹。提交 Issue 或 Pull Request 前，请先读完下面几条。

## 明迹的原则

- **只观察，不干预。** 监测服务以 shell 身份运行，只读取系统已经产生的信号：不注入应用、不拦截或修改调用、不代理网络流量。会改变这一点的改动不会被接受。
- **宁可漏报，不误报。** 只写测到的事实，不推测动机。没把握判定的记录宁可不提醒。
- **规则写在配置里。** 类别、阈值、提醒和受保护应用都在 `code/app/src/main/assets/rules/*.json`，Kotlin 代码不按具体应用、厂商或包名硬编码判断。
- **数据只在本机。** 不新增任何上报、统计或网络请求；既有唯一例外是默认开启、可关闭、只读取更新清单（`release.json` 与其分离签名 `release.json.sig`，仅验签通过的 GitHub 或镜像来源）与包体（可经 jsDelivr 镜像）且不携带监测数据的更新检查。

## 报告问题

- 安全漏洞请**不要**公开提 Issue，按 [SECURITY.md](SECURITY.md) 私下报告。
- 其他问题请写明：手机品牌和型号、系统版本（如 HyperOS 3 / Android 15）、明迹版本、连接方式（无线调试、网络调试、Shizuku 或 Root），以及复现步骤。
- 误报或漏报请说明涉及的应用包名、类别和你期望的结果。附日志或导出文件前，先删掉你不想公开的内容（其他应用、地址、账号等）。

## 提交代码

### 构建与测试

需要 JDK 17、Android SDK、NDK 28.2.13676358 和 CMake 3.22.1。接受 SDK 许可证后，Gradle 可以自动下载构建工具。

```sh
cd code
./gradlew :app:assembleDebug
```

提交 PR 前运行与 CI 相同的检查：

```sh
cd code
./gradlew :core:adb:testDebugUnitTest :core:probe:testDebugUnitTest :core:util:testDebugUnitTest :app:testDebugUnitTest :app:lintRelease :app:assembleDebug :app:assembleRelease
./gradlew detekt
```

`detekt` 只跑吞异常与过宽捕获两个规则（配置与基线见 [docs/LINT_BASELINE.md](docs/LINT_BASELINE.md)）；新代码不要新增基线条目。

涉及监测行为的改动请在真机上验证，并在 PR 里写明机型、系统版本和连接方式；构建通过不等于功能可用。

协议与表版本、两语文案、规则文本、libadb 溯源这类构建看不到的约定，由 `code/scripts/check_repository.py` 与它的单测检查，CI 每次推送都会跑：

```sh
cd code
python3 -m unittest discover -s scripts -p 'test_*.py'
python3 scripts/check_repository.py --base origin/main
```

这两个脚本在 Windows 与 Linux 上都能跑：git 路径统一按 POSIX 处理，文件哈希比对时把 CRLF 归一成 LF，换行差异不算改动。

数据库与监测同步的单测跑在 Robolectric 提供的 Android 运行时上，首次运行需联网下载约 100 MB 的运行时，之后走本地缓存。

### 代码结构

| 目录 | 内容 |
|---|---|
| `code/app` | 应用：界面、数据库、判定、导出、更新 |
| `code/app/src/main/assets/rules` | 判定规则：类别（`access_categories.json`）、提醒（`attention.json`）、应用管理的保护名单（`manage.json`） |
| `code/core/probe` | 以 shell 身份运行的监测服务及其 AIDL 接口 |
| `code/core/adb` | 无线调试配对与连接 |
| `code/core/util` | 跨模块共享的小工具（尽力而为的 `ignoringFailure` 等） |
| `code/third_party/libadb` | 配对所用原生库的来源与构建记录 |

文件级代码地图见 [docs/CODE_MAP.md](docs/CODE_MAP.md)，产品需求见 [docs/PRD.md](docs/PRD.md)，架构与数据口径见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) 与 [docs/DATA_MODEL.md](docs/DATA_MODEL.md)。

### 规则与文案

- 新增类别、操作或被跟踪的方法时，同时在 `values/strings.xml`（英文）和 `values-zh/strings.xml`（中文）补齐名称与说明。
- 面向用户的文字一律放进字符串资源，中英文两份都要完整。
- `code/app/src/main/assets/rules/` 随包发布：`access_categories.json` 定义数据类别、AppOps/调用归属与分组，`app_ops.json` 定义权限页列出的 AppOps，`attention.json` 定义「需要关注」条目、阈值与低敏感类别，`manage.json` 定义应用管理的共享 UID、保护名单与提醒范围，`permission_groups.json` 定义权限概览分组。
- 规则是内部配置，不提供用户自定义规则（见 [ADR 0004](docs/ADR/0004-json-rules.md)）；修改后运行上文 `check_repository.py` 与单测，检查规则字段、规则文本与两语文案。

### 更新镜像

- 更新从哪里找，写在 `code/app/src/main/assets/update/mirrors.json`，不在代码里：顺序即优先级，第一条答不上来才试下一条。
- 每一条给出 `provider`、`manifest`、`apk` 与可选的 `code`（提取码）。`provider` 决定怎么把它变成直链：`github` 指本仓库的 latest 发布，`direct` 视作现成直链。只有这两类：`mirrors` 里放的都是 App 自己能取回文件的地方。
- 填分享链接而不是直链：网盘的直链约一小时就失效，配置里留不住。
- 只有浏览器能取回的网盘（蓝奏云即如此：它的分享页要跑一段脚本算出 `acw_sc__v2` 才放行，纯 HTTP 请求只会拿到挑战页）不写进 `mirrors`，写进给人点的下载页：App 在「关于」页列出、在更新弹窗里给一条「或从蓝奏云下载」的入口，由浏览器完成下载。把它写进 `mirrors` 等于承诺一个永远不会成功的自动下载。
- 下载页的地址来自**已发布的清单**，不是发行版里写死的：`docs/download-pages.json` 是唯一人工维护处，发布时由 `code/scripts/release.py` 的 `verify-apk` 并进 `release.json` 的 `download_pages`，App 读到就用清单里的地址，读不到才退回 `assets/update/mirrors.json` 的 `downloadPages`（出厂兜底，同样支持 `enabled`）。兜底里不放任何一个包的链接——它到下次构建就过期了——只放本仓库的发布页，那个地址不会失效；清单里另起 id 的平台页与它并列显示。
- 分享链接和那一个文件绑定，换包就是换链接：蓝奏云网页端没有“替换文件”，`自定义外链`（保持同一后缀）只对会员开放。所以换包后执行：把新链接写进 `docs/download-pages.json` → `python code/scripts/release.py sync-pages --key <离线私钥 PEM>`（回填并重签 `docs/release.json.sig`；存在 `.sig` 时脚本要求带 `--key`） → 提交 `docs/` → `gh release upload vX.Y.Z docs/release.json docs/release.json.sig --clobber` 覆盖当次的 release 资产 → `gh workflow run publish-release.yml -f tag=vX.Y.Z` 让 `Publish release mirror` 把验签通过的 `mingji.apk`、更新后的 `release.json` 与 `release.json.sig` 写回 `release-assets` 分支并清理 jsDelivr 缓存。不用为此发新版，App 下次检查更新就会拿到新地址；旧包不必删，历史版本还能下。`github` 兜底读的是 `releases/latest/download/release.json`，而那份文件在打包那一刻就固定了，不覆盖的话，在 jsDelivr 不通、只剩 GitHub 兜底的网络里，下载页给的还是上一版包的链接。`check_repository.py` 会拒收与 `docs/download-pages.json` 不一致的清单（提示 `sync-pages`）、缺签名或验签失败的 `docs/release.json`，核对清单的 `tag` 与它自己声明的 `apk` 名，并检查 `README.md` 与 `docs/readme/README.en.md` 中的手动下载链接是否与 `docs/download-pages.json` 一致，漏回填或忘改 README 在提交检查时就红，不用等到用户点下载。回填发生在 tag 之后的独立提交里，所以不要直接对已回填的 tag 重跑 `release.yml`：tag 树的 `docs/download-pages.json` 仍是旧链接，重新生成的 `release.json` 会带回旧地址；若确实重跑，需要再次执行 `gh release upload vX.Y.Z docs/release.json docs/release.json.sig --clobber` 覆盖资产并触发 `publish-release.yml`。
- `download_pages`（或 `downloadPages`）里坏掉的一条只是不显示，不会牵连其他条目：页面是便利入口，不是更新本身。
- 新增一个能自动取回的平台：在 `Mirrors.PROVIDERS` 加一个名字，新建一个解析类，其余不动。名字未在白名单、或缺 `https` 地址的条目会让整份配置被拒，退回只走 GitHub——宁可不启用，也不悄悄换个来源。反过来说，把占位的 `pan123` 直接改成 `true` 也会被整份拒绝：它要先有解析器和平台凭证。
- `release-assets` 分支是 jsDelivr 镜像的来源：`Publish release mirror` 在草稿公开后（或手动带 tag 触发）把 `mingji.apk`、`release.json` 与 `release.json.sig` 放进同一次提交、一次推送，然后清理 jsDelivr 上 `@release-assets/mingji.apk`、`@release-assets/release.json`、`@release-assets/release.json.sig` 与 `@main/docs/release.json`、`@main/docs/release.json.sig` 的缓存，并把同一份清单与签名提交到 `docs/release.json` / `.sig` 后用 `check_repository.py --generated` 校验。App 从本仓 GitHub Release 与带 `https` `manifest` 的 `direct` 镜像读清单，但**任何来源都必须通过内置公钥验签**（`assets/update/manifest_keys.json`，签名格式与轮换步骤见 [docs/SIGNING.md](docs/SIGNING.md) 第 5 节）；镜像分支上的 `release.json` / `.sig` 由工作流保持同步，供发布、镜像工具及配置了该清单地址的镜像使用；`docs/release.json` 是仓库内的清单快照（供查看与契约检查），不再需要手工提交；草稿未公开前不会出现在镜像分支上，用户不会提前看到新版。发布需要仓库 secret `MANIFEST_SIGNING_KEY_PKCS8_B64`（离线清单签名私钥 PKCS#8 PEM 的 Base64），可选 variable `MANIFEST_SIGNING_KEY_ID`（默认 `mingji-2026-12`）。
- 关掉某一条用 `"enabled": false`，不要留下空的 `https` 地址。
- 发布签名密钥的离线备份、恢复演练与 APK Signature Scheme v3 轮换评估见 [docs/SIGNING.md](docs/SIGNING.md)。

### 协议与数据库

- 修改 AIDL 或探针启动参数时，把 `ProbeProtocol.VERSION` 加 1。
- 修改表结构时，把数据库版本加 1，并在 `onUpgrade` 写迁移，保留已有记录。
- 用旧版本覆盖安装新版本时，不要清表：`onDowngrade` 只抛异常，新版库文件连同 WAL 等改名为 `mingji.db.kept-v<版本>` 保留，旧版本以空库启动；无法安全移开时停止初始化并在界面说明，不删除任何记录。
- 普通改动不修改 `versionName` / `versionCode`，发布时由维护者统一调整。

### 提交与 PR

- 一个 PR 只做一件事；无关改动分开提交。
- 提交标题用简短英文写成一句完整的话，描述这次改动做了什么，首字母大写、句末不加句号，如 `Stream an app's APKs through the monitor, never by path`。主语是被改的东西，不写 `fix:`/`feat:` 之类的前缀；发布提交写 `Release 0.15.5`。
- 用户能感知的变化，请在 `CHANGELOG.md` 的待发布条目里补一行。
- 新增依赖要说明用途，并在 [NOTICE](NOTICE) 补充许可信息。
- 不要提交截图、录屏、导出的 ZIP、探针日志、数据库副本或任何来自真实设备的个人数据。

## 许可

你提交的贡献按 [Apache License 2.0](LICENSE) 授权，与本项目一致。

---

<a id="english"></a>

## English

Thanks for helping improve Mingji. Please read the following before opening an issue or pull request.

### Principles

- **Observe, never interfere.** The monitor runs as the shell user and only reads signals the system already produces: no injection into apps, no intercepting or changing calls, no proxying of traffic. Changes that break this will not be accepted.
- **Rather miss than misreport.** Record only what was measured, never guess at motives. When a judgement is uncertain, leave it unraised.
- **Rules live in configuration.** Categories, thresholds, attention items and protected apps are in `code/app/src/main/assets/rules/*.json`; Kotlin code does not hard-code judgements for particular apps, makers or packages.
- **Data stays on the phone.** No reporting, analytics or network requests beyond the one existing exception: the on-by-default, opt-out update check that reads the update manifest (`release.json` and its detached `release.json.sig`, only from GitHub or a mirror whose signature verifies) and the package (which may come from the jsDelivr mirror), and never carries monitoring data.

### Reporting problems

- Do **not** file security vulnerabilities as public issues; report them privately as described in [SECURITY.md](SECURITY.md).
- For other issues, include the phone model, system version (such as HyperOS 3 / Android 15), Mingji version, how the monitor was started (Wireless debugging, network debugging, Shizuku or root) and the steps to reproduce.
- For a false or missed report, give the package name, the category and what you expected. Before attaching logs or exports, remove anything you do not want public (other apps, addresses, accounts).

### Building and testing

Requires JDK 17, the Android SDK, NDK 28.2.13676358, and CMake 3.22.1. Gradle can download the build tools after you accept the SDK licenses.

```sh
cd code
./gradlew :app:assembleDebug
```

Before opening a pull request, run the same checks as CI:

```sh
cd code
./gradlew :core:adb:testDebugUnitTest :core:probe:testDebugUnitTest :core:util:testDebugUnitTest :app:testDebugUnitTest :app:lintRelease :app:assembleDebug :app:assembleRelease
./gradlew detekt
```

`detekt` runs only the swallowed-exception and overly-generic-catch rules (configuration and baseline in [docs/LINT_BASELINE.md](docs/LINT_BASELINE.md)); new code must not add baseline entries.

Changes to monitoring behaviour should be tried on a real phone; say which model, system version and connection method in the pull request. A passing build alone does not show that a feature works.

Contracts a build cannot see — protocol and database versions, both languages' text, rule text, the libadb provenance — are checked by `code/scripts/check_repository.py` and its tests, which CI runs on every push:

```sh
cd code
python3 -m unittest discover -s scripts -p 'test_*.py'
python3 scripts/check_repository.py --base origin/main
```

Both scripts run on Windows as well as Linux: git paths are compared in POSIX form and file hashes after normalizing CRLF to LF, so a checkout's line endings are not reported as a change.

The database and spool-sync tests run on the Android runtime Robolectric provides, which is about 100 MB to download on the first run and cached afterwards.

### Layout

| Path | Contents |
|---|---|
| `code/app` | The app: UI, database, judgements, export, updates |
| `code/app/src/main/assets/rules` | Rules: categories (`access_categories.json`), attention items (`attention.json`), apps protected from management (`manage.json`) |
| `code/core/probe` | The monitor that runs as the shell user, and its AIDL interface |
| `code/core/adb` | Wireless debugging pairing and connection |
| `code/core/util` | Small shared helpers (best-effort `ignoringFailure` and the like) |
| `code/third_party/libadb` | Source and build records for the native pairing library |

The file-by-file code map is [docs/CODE_MAP.md](docs/CODE_MAP.md), the product requirements are in [docs/PRD.md](docs/PRD.md), and the architecture and data model are in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and [docs/DATA_MODEL.md](docs/DATA_MODEL.md).

### Rules and wording

- When adding a category, operation or traced method, add its names and descriptions to both `values/strings.xml` (English) and `values-zh/strings.xml` (Chinese).
- All user-facing text goes in string resources, complete in both languages.

### Update mirrors

- Where an update is looked for lives in `code/app/src/main/assets/update/mirrors.json`, not in code: the order is the priority, and the next entry is tried only when the one before it cannot answer.
- Each entry names a `provider`, a `manifest`, an `apk` and an optional `code` (share code). The provider decides how those become direct links: `github` reads this repository's latest release, `direct` takes the address as written. Only those two: everything under `mirrors` is a place the app can fetch a file from by itself.
- Put the share link in the file, not a direct link: a netdisk's direct link expires within about an hour and cannot be kept in a configuration file.
- A netdisk only a browser can fetch from (Lanzou is one: its share page runs a script that computes `acw_sc__v2` before it serves anything, and a plain HTTP request gets the challenge page instead) does not belong under `mirrors`; it belongs among the download pages. Those are addresses a person opens: About lists them, the update sheet offers "Or download from Lanzou", and the browser does the fetching. Writing such a page into `mirrors` would promise an automatic download that never succeeds.
- A download page's address comes from **the published manifest**, not from the build: `docs/download-pages.json` is the one place a person edits, `verify-apk` copies it into `download_pages` in `release.json`, and the app uses the address it reads there, falling back to `downloadPages` in `assets/update/mirrors.json` (a floor only) when it has no manifest yet. The floor holds no package address, since one would be out of date by the next build; it holds this repository's releases page, which cannot go stale, and a platform page the manifest names under an id of its own is listed beside it.
- A share link belongs to one file, so a new package means a new link: the Lanzou web page has no "replace file", and `自定义外链` (keeping one suffix across uploads) is a paid feature. After uploading a package: put the new link into `docs/download-pages.json`, run `python code/scripts/release.py sync-pages --key <offline private key PEM>` (fills the pages in and re-signs `docs/release.json.sig`; the script requires `--key` when a `.sig` exists), commit `docs/`, overwrite the release assets with `gh release upload vX.Y.Z docs/release.json docs/release.json.sig --clobber`, then run `gh workflow run publish-release.yml -f tag=vX.Y.Z` so `Publish release mirror` writes the verified `mingji.apk`, the updated `release.json` and `release.json.sig` back to the `release-assets` branch and purges the jsDelivr entries. No release is needed for a link change — the next check picks it up — and the old package can stay for anyone who wants a previous version. The `github` fallback reads `releases/latest/download/release.json`, a file fixed when the package was built, so without the overwrite a network that cannot reach jsDelivr is handed the previous package's link. `check_repository.py` refuses a manifest whose `download_pages` differ from `docs/download-pages.json` (naming `sync-pages`) or whose `docs/release.json.sig` is missing or fails verification, checks the manifest's own `tag` against the `apk` it names, and checks that the manual download links in `README.md` and `docs/readme/README.en.md` match `docs/download-pages.json`, so a skipped fill-in or a forgotten README link fails the commit check instead of a person's download. Because the fill-in commit comes after the tag, do not rerun `release.yml` on an already backfilled tag: the tag tree still has the old link in `docs/download-pages.json`, so a new `release.json` would carry the old address; if you do rerun it, repeat `gh release upload vX.Y.Z docs/release.json docs/release.json.sig --clobber` and trigger `publish-release.yml` again.
- An unusable entry under `download_pages` (or `downloadPages`) is only left out, never takes the others with it: a page is a convenience, not the update itself.
- Adding a platform the app can fetch from: one name in `Mirrors.PROVIDERS`, one resolver class, nothing else. An unknown name, or an entry without an `https` address, makes the whole file refused and falls back to GitHub alone — better to leave a mirror off than to change where updates come from without saying so. Flipping the `pan123` placeholder to `true` is refused for the same reason: it needs a resolver and platform credentials first.
- The `release-assets` branch is the source of the jsDelivr mirror: `Publish release mirror` runs when a draft is published (or on demand with a tag), puts `mingji.apk`, `release.json` and `release.json.sig` into one commit and one push, purges the jsDelivr entries for `@release-assets/mingji.apk`, `@release-assets/release.json`, `@release-assets/release.json.sig`, `@main/docs/release.json` and `@main/docs/release.json.sig`, commits the same manifest and signature to `docs/release.json` / `.sig`, and checks the repository contracts with `check_repository.py --generated`. The app reads the manifest from this repository's GitHub release and from `direct` mirrors that name an `https` manifest, but every source must pass signature verification against the public keys built into the app (`assets/update/manifest_keys.json`; format and rotation in [docs/SIGNING.md](docs/SIGNING.md) section 5); the `release.json` / `.sig` on the mirror branch are kept in step by the workflow for release and mirror tooling and for a mirror configured with that manifest address. `docs/release.json` is the repository snapshot of the manifest (for reading and contract checks) and no longer needs a hand commit; nothing reaches the mirror branch before the draft is published, so users do not see a release early. Releasing needs the repository secret `MANIFEST_SIGNING_KEY_PKCS8_B64` (Base64 of the offline manifest signing key's PKCS#8 PEM) and optionally the variable `MANIFEST_SIGNING_KEY_ID` (default `mingji-2026-12`).
- Turn an entry off with `"enabled": false` instead of leaving an empty `https` address.
- Offline backup of the release signing key, recovery drills and the APK Signature Scheme v3 rotation assessment are in [docs/SIGNING.md](docs/SIGNING.md).

### Protocol and database

- Changing the AIDL or the monitor's launch arguments: increase `ProbeProtocol.VERSION` by one.
- Changing the schema: increase the database version by one and add a migration in `onUpgrade` that keeps existing records.
- Installing an older build over a newer one never drops tables: `onDowngrade` just throws, the newer file with its WAL companions is moved aside to `mingji.db.kept-v<version>` and the older build starts with an empty database; when it cannot be moved aside safely, startup stops and the screen explains, deleting nothing.
- Ordinary changes leave `versionName` / `versionCode` alone; maintainers set them when releasing.

### Commits and pull requests

- One pull request, one change; keep unrelated changes apart.
- Commit titles are one short English sentence saying what the change does, capitalised and with no full stop, such as `Stream an app's APKs through the monitor, never by path`. The subject is the thing changed; no `fix:`/`feat:` prefixes. A release commit reads `Release 0.15.5`.
- For changes users will notice, add a line to the unreleased entry in `CHANGELOG.md`.
- Explain any new dependency and add its license to [NOTICE](NOTICE).
- Never commit screenshots, recordings, exported ZIPs, monitor logs, database copies or other personal data from a real device.

### License

Contributions are licensed under the [Apache License 2.0](LICENSE), the same as the project.
