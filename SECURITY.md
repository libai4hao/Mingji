# 安全政策 · Security Policy

简体中文 | [English](#english)

## 报告漏洞

**请不要在公开的 Issue、讨论或 Pull Request 里报告安全漏洞。**

请通过 GitHub 的私密漏洞报告提交：打开本仓库的 [Security → Report a vulnerability](https://github.com/libai4hao/Mingji/security/advisories/new)，只有维护者能看到报告内容。

报告中请尽量写明：

- 受影响的明迹版本，手机型号和系统版本；
- 漏洞的类型和影响（谁能利用、能拿到什么、能做什么）；
- 复现步骤或概念验证；
- 你认为可行的修复方式（如有）。

我们会尽量在 7 天内确认收到，并在调查期间告知进展。修复发布前请不要公开细节；修复发布后，如你愿意，我们会在发布说明里致谢。

## 支持的版本

只有最新发布的版本会收到安全修复。请先更新到[最新版本](https://github.com/libai4hao/Mingji/releases/latest)再确认问题是否仍然存在。

## 信任边界与设计

完整的组件与生命周期见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

**要保护的东西**：监测记录与数据库、事件缓冲、配对密钥、导出文件，以及“以 shell 身份执行应用管理”这项能力。

**信任假设**：

- shell 身份来自系统本身，视为可信；明迹不额外提权，也不保存 root 凭据。
- 系统命令的“成功”不可信：状态一律回读确认，读不到就报“无法确认”（见 [ADR 0002](docs/ADR/0002-readback-or-report.md)）。
- 应用自己的进程可信，其他应用不可信：探针只接受启动它的明迹调用。

**边界**：

- 探针的 Binder 需要发送方持有 `DUMP` 权限（shell）并匹配来源与协议版本；由于 `DUMP` 也能被授予第三方应用，App 不会仅凭广播就采用 Binder：它以单向 `attach(token)` 把一个一次性令牌交给对方，只有收到从 shell UID 发起、调用该令牌的问候（`TOKEN_HELLO`）后才采用这个 Binder 并继续调用。调用方 UID 由内核随 Binder 事务记录，普通应用投递的假 Binder 拿不到这个回调；能以 shell 身份发起 Binder 调用的应用（例如已获授权的 Shizuku 客户端）与探针同等可信，不在这一层防护范围内；同等可信也意味着它能读、改、删 `/data/local/tmp/<包名>` 下的未读事件缓冲（见下文残余风险）。探针侧除 `protocolVersion` 外的接口（含 `attach`）都校验调用方 UID，只接受启动它的明迹。
- 配对端口与调试端口在连接建立后向系统查询对端套接字的属主 UID：属于普通应用（UID ≥ 10000，且不是明迹自己）时拒绝继续，不把调试或配对通道交给冒充的本地服务（配对本身走 TLS + SPAKE2，配对码从不明文发送）。本机地址只说明"连的是这台手机"，不能说明对端是系统的调试服务，所以需要这一步；系统无法回答时不拒绝：首次配对前尚未获得「使用情况访问」权限，且部分系统即使已授权，对回环连接也一律答不出（实测见 `docs/ARCHITECTURE.md`），这一层只是尽力而为。
- 监测路径不注入、不 hook、不改写其他应用的代码或调用路径；应用管理动作由用户主动发起并确认，或由用户开启的「重新启用时自动停用」设置在巡检时对明迹停用过的应用执行（见 [ADR 0005](docs/ADR/0005-app-management-boundaries.md)）；策略由 App 判定，探针独立拒绝 `ProbeProtocol.NEVER_CHANGE_PACKAGES` 中的核心包，App 以 root 直接执行管理命令前也先检查同一名单并回退 shell 通道；自动重冻的每次尝试都写入管理审计；DNS 走本地 VPN 时只处理 DNS 查询，仅在 Android 允许未加密 DNS 时原样转发给系统当前默认网络的 DNS 服务器；私人 DNS 要求加密、或候选网络的隐私状态冲突而无法确认默认网络时，撤下 DNS VPN，交由系统解析。
- 本地 ADB 私钥（PKCS#8）由 Android Keystore 内不可导出的 AES-256-GCM 密钥封装后存放在应用私有目录（旧版明文 PEM 首次加载时原地迁移）；把该文件复制出应用沙箱得不到可用密钥，`allowBackup=false` 与数据提取规则也禁止随备份或换机迁移。密钥在 ADB 连接期间会解密到进程内存，这一层只保护静态文件。
- 记录只在本机：`allowBackup=false`，不上传、无账号、无统计；应用发起的网络请求只有可关闭的更新检查与用户主动触发的更新包下载，均不携带监测记录或统计信息。
- 导出的 zip 由用户自行保管；诊断文件只含版本、手机型号、启动方式（含配对状态）、报告与控制器构建耗时和日志，不含记录内容。导出分「完整归档」与「可分享」两种：可分享版清空域名、连接地址、`timeline.csv` 的 destination/address 与 `user_actions.csv` 的 detail，`raw/dns.csv` 的域名写 `(redacted)`，去掉 `app/profile.json` 的同签名与同 UID 应用列表，诊断只留不含型号、端口、路径与原始日志的状态摘要；它适合发给他人求助，但仍含应用名、包名、时间与计数，发之前请自行确认。
- 事件缓冲放在 `/data/local/tmp/<包名>`：启动命令先 `umask 077` 再建目录并 `chmod 700`，目录与文件只对 shell 身份（UID 2000）可读；**任何以 shell 身份运行的程序都能读、改、删**，包括用户自己打开的 `adb shell`、已获授权的 Shizuku 客户端及其他借 shell 执行命令的工具，不只明迹的探针。缓冲里的事件内容本身经 App 下发的公钥加密（见残余风险），被动读到的只是密文；明迹不直接读磁盘上的这些文件，而是经探针 Binder 分页取走。

**残余风险**（已在文档与界面说明）：

- 用户用 `adb tcpip` 等方式开放的调试端口，同网设备也可能访问，明迹不会替你开启或关闭端口；
- Root 或 Shizuku 授权本身带来的风险；
- Android「私人 DNS」正在加密解析（含自动模式已启用）或指定了服务商（严格模式）时，以及多个候选网络的隐私状态冲突、无法确认默认网络时，域名记录暂停并撤下 DNS VPN，交由系统解析；应用自带的 DoH 等加密 DNS 仍不在记录范围；
- 更新检查（默认开启、可关闭）与更新包下载会连接 jsDelivr CDN 或 GitHub，这些网络服务可能看到你的 IP 与请求时间（请求不包含监测记录或统计信息）；
- 未读的事件缓冲（默认上限 256 MB，设置 › 日志 ›「缓冲上限」可调，0 为不限）、探针日志、`reoffer`、`probe.lock` 与探针配置 `config.json` 留在 `/data/local/tmp/<包名>`，在明迹读走或探针下次清理前一直存在；这期间任何 shell 身份程序或已授权 Shizuku 应用都能**读、改、删**这些文件（包括伪造、抹掉或延迟记录），而不只是明迹的探针。缓冲里的事件由 App 在 Android Keystore 中不可导出的 RSA-2048 密钥（`mingji-spool-key`）加密：探针用 `configure` 下发的公钥为每段随机 AES-256 段密钥做 RSA-OAEP（SHA-256）包装，每条事件用 AES-256-GCM 加密，普通应用与被动读取的 shell 身份程序只能看到 `seq` 与密文；但同身份程序能改写 `config.json` 去掉公钥让后续缓冲回到明文，也能替换公钥、删改密文或让密钥失效，因此加密只保护静态保密性，不防篡改、不防删除与可用性，`seq`、`epoch` 与文件大小等元数据仍是明文。App 重装或清除数据后新密钥解不开旧密文，这些未读事件按丢失计（同步时按丢失上报）；
- 如果 CDN、镜像或 GitHub 被攻破或不可用时，可以阻止或延迟更新，或返回旧清单；安装前的大小、SHA-256、包名、签名一致与版本号递增校验保证不会因此装上恶意包或降级包，App 也会保留缓存中较新的清单，但更新仍可能滞后（镜像与 GitHub 都是候选清单来源，镜像不可用或签名无效时回退 GitHub）；
- 更新清单（`release.json`）带独立于 APK 签名的分离签名（ECDSA P-256，`release.json.sig` 覆盖清单原始字节，公钥内置在 App 资源里），签名缺失或无效的来源整份跳过，所以镜像也能安全分发清单而 GitHub 不可达时仍可能收到更新提示。签名只防篡改与来源冒充：离线私钥泄露后攻击者可签出任意清单，但安装前仍校验包名与本应用签名证书一致、版本号递增，没有本应用签名证书仍装不上恶意包。签名不防回放一份更早的有效清单（没有时间戳、计数器或透明日志，离线客户端无法区分新旧；“保留较新缓存清单”只保护已见过新版的客户端）；若所有清单来源都不可达，仍收不到更新提示；
- 被导出的文件离开手机后不再受明迹保护。

## 关注范围

明迹的监测服务以 shell 身份运行，能读取很多敏感信号，所以下面这些问题我们特别重视：

- 明迹以外的应用能调用监测服务的接口，或读到它记录的数据、事件缓冲、数据库或导出文件；
- 配对密钥或调试连接被其他应用获取或滥用；
- 监测服务或应用管理功能在用户未确认时修改、停用或删除应用；
- 更新检查或安装绕过大小、SHA-256、包名或签名校验；
- 「记录访问的域名」的本地 VPN 泄露、篡改或转发了 DNS 查询以外的流量；
- 任何数据在用户未主动导出的情况下离开手机。

下列情况一般不视为安全漏洞，请按普通 Issue 提交：

- 漏报或误报某个应用的行为（请见 [CONTRIBUTING.md](CONTRIBUTING.md)）；
- 需要攻击者事先已拿到 Root、shell 权限或解锁后的手机实体才能实现的问题；
- 系统或厂商本身的限制。

---

<a id="english"></a>

## English

### Reporting a vulnerability

**Please do not report security vulnerabilities in public issues, discussions or pull requests.**

Report them privately through GitHub: open [Security → Report a vulnerability](https://github.com/libai4hao/Mingji/security/advisories/new) on this repository. Only the maintainers can see the report.

Please include, where you can:

- the affected Mingji version, phone model and system version;
- the kind of vulnerability and its impact (who can exploit it, what they can read or do);
- steps to reproduce or a proof of concept;
- a suggested fix, if you have one.

We aim to acknowledge reports within 7 days and to keep you informed while we investigate. Please keep the details private until a fix is released; with your permission, we will credit you in the release notes.

### Supported versions

Only the latest release receives security fixes. Please update to the [latest release](https://github.com/libai4hao/Mingji/releases/latest) and check that the problem remains.

### Trust boundaries and design

The components and their lifecycle are described in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

**What is protected**: records and the database, the event buffer, the pairing key, exports, and the ability to manage apps as the shell user.

**Assumptions**:

- the shell identity comes from the system and is trusted; Mingji never asks for more privilege and keeps no root credentials;
- a command's "success" is not trusted: the state is read back, and a read that fails is reported as unconfirmed (see [ADR 0002](docs/ADR/0002-readback-or-report.md));
- this app's own process is trusted, other apps are not: the monitor only accepts calls from the Mingji that started it.

**Boundaries**:

- the monitor's binder requires the sender to hold `DUMP` (shell) and match the source and protocol version; because `DUMP` can also be granted to third-party apps, the app does not adopt a broadcast binder on that basis alone: it hands the offered binder a one-time token in a one-way `attach(token)` and adopts it only after the token is greeted with `TOKEN_HELLO` from the shell UID, which the kernel records on the binder transaction. A fake binder from an ordinary app cannot produce that call; an app that can make binder calls as the shell (such as an authorised Shizuku client) is as trusted as the monitor itself and is outside this layer, which also means it can read, alter or delete the unread event buffer under `/data/local/tmp/<package>` (see the residual risks below). Every call except `protocolVersion` (including `attach`) checks the calling UID and accepts only the Mingji that started the monitor;
- once a pairing or debugging connection is open, the UID that owns the socket on the far side is asked of the system: when it is an ordinary app (UID 10000 or more, and not Mingji itself) the connection is refused rather than handed the debugging or pairing channel (pairing itself is TLS with SPAKE2, and the pairing code is never sent in plaintext). A local address only says the connection stays on this phone, not that the other end is the system's debugging service, which is why this step is needed; when the system cannot tell, the connection is not refused: before the first pairing usage access is not granted yet, and on some systems a loopback connection gets no answer even when it is (measurements in `docs/ARCHITECTURE.md`), so this check is best-effort;
- the monitoring path does not inject, hook or alter the code or call path of other apps; app management runs when the user starts and confirms it, or from the user-enabled “Disable again when re-enabled” setting for apps Mingji disabled (see [ADR 0005](docs/ADR/0005-app-management-boundaries.md)); the app decides the policy, the monitor independently refuses the core packages in `ProbeProtocol.NEVER_CHANGE_PACKAGES`, and the app's root path checks the same list before running anything and falls back to the shell path; every automatic refreeze attempt is written to the management audit; the local VPN handles DNS queries only, and forwards them unchanged to the active default network's DNS server only when Android permits cleartext DNS; when Private DNS requires encryption, or the candidate networks disagree on Private DNS so the default network cannot be confirmed, it removes the VPN and leaves resolution to the system;
- the local ADB private key (PKCS#8) is stored in app-private storage sealed by a non-exportable AES-256-GCM key held by Android Keystore (an existing plaintext PEM key is migrated in place on first load); copying the file out of the app sandbox does not yield a usable key, and `allowBackup=false` plus the data extraction rules keep it out of backups and device transfers. The key is unsealed into process memory while an ADB connection is in use, so this layer protects the file at rest only;
- records stay on the phone: `allowBackup=false`, no account, no upload, no analytics; the app's only network requests are the update check, which can be turned off, and a package download the user asks for, neither of which carries monitoring records or analytics;
- the exported zip is the user's to keep; the diagnostics file holds the app version, the phone model, how the monitor was started (including pairing state), how long a report and the app's own controller took to build, and the log, never records. Export comes in two modes, a complete archive and a shareable copy: the shareable copy empties domains, connection addresses, `destination`/`address` in `timeline.csv` and `detail` in `raw/user_actions.csv`, writes `(redacted)` for domains in `raw/dns.csv`, drops the same-signer and shared-uid package lists from `app/profile.json`, and replaces diagnostics with state summaries that hold no model, port, path or raw log. It is meant to be sent for help, but still holds app names, packages, times and counts; check it before sending;
- the event buffer sits in `/data/local/tmp/<package>`: the start command sets `umask 077` before creating the directory and then `chmod 700`, so the directory and files are readable only by the shell identity (UID 2000); **any program running as shell can read, alter or delete them**, including an `adb shell` the user opens, an authorised Shizuku client and other tools that run commands through shell, not only Mingji's monitor. The event contents themselves are encrypted with a public key the app hands to the monitor (see the residual risks), so a passive reader sees ciphertext only; the app never reads them from disk and pages through the monitor's binder instead.

**Residual risks** (stated in the documentation and the UI):

- a debugging port the user opened with `adb tcpip` is reachable from the same network; Mingji neither opens nor closes it;
- what root or Shizuku access itself allows;
- when Android Private DNS is encrypting queries (including Automatic mode active) or a provider is set (Strict mode), and when candidate networks disagree on Private DNS so the default network cannot be confirmed, domain recording pauses and removes its DNS VPN so the system resolver can handle queries; encrypted DNS inside an app (such as DoH) remains outside the recorder;
- the update check (on by default, can be turned off) and a package download contact the jsDelivr CDN or GitHub, so those services may see your IP address and request time (the requests carry no monitoring records or analytics);
- unread event buffer segments (default cap 256 MB, adjustable in Settings › Logs › Buffer limit, 0 means no limit), the monitor's `probe.log`, `reoffer`, `probe.lock` and its `config.json` stay in `/data/local/tmp/<package>` until the app reads them or the monitor next cleans them up; until then any program running as shell, or an authorised Shizuku app, can **read, alter or delete** them (including forging, wiping or delaying records), not only Mingji's monitor. Ordinary apps and unauthorised apps cannot reach them. Event contents are encrypted with a non-exportable RSA-2048 key held by Android Keystore (`mingji-spool-key`): the monitor wraps a random AES-256 segment key with the public key sent in `configure` using RSA-OAEP (SHA-256) and encrypts each event with AES-256-GCM, so a passive shell-identity reader sees only `seq` and ciphertext. A program of that identity can still rewrite `config.json` to drop the public key so later buffering falls back to plaintext, swap the key, or alter or delete ciphertext: encryption protects confidentiality at rest only, not integrity, deletion or availability, and `seq`, `epoch` and file sizes stay in plaintext. After a reinstall or data clear the new key cannot open old ciphertext, and those unread events are reported as lost;
- if the CDN, a mirror or GitHub behind updates is compromised or unavailable, it can block or delay updates or serve an older manifest; the size, SHA-256, package, signer-match and version-increase checks before installation mean this cannot cause a malicious or downgraded package to be installed, and the app keeps a newer cached manifest over an older one, but updates may still lag (mirrors and GitHub are candidate manifest sources, with GitHub as fallback when a mirror is unreachable or its signature is invalid);
- the update manifest (`release.json`) carries a detached signature independent of the APK signing key (ECDSA P-256, `release.json.sig` over the manifest's raw bytes, with the public key built into the app), so a source whose signature is missing or invalid is skipped and a mirror can carry the manifest safely; update notices may still arrive when GitHub is unreachable. The signature stops tampering and source impersonation only: if the offline private key leaks, an attacker can sign any manifest, but installation still checks the package name, signer match with this app's certificate and a higher version, so a malicious package cannot be installed without this app's signing certificate. The signature does not stop replay of an older valid manifest (there is no timestamp, counter or transparency log, so an offline client cannot tell fresh from stale; the preference for a newer cached manifest only protects clients that have seen a newer version). If no manifest source is reachable, no update notice arrives;
- an exported file is outside Mingji's protection once it leaves the phone.

### Scope

Mingji's monitor runs as the shell user and can read many sensitive signals, so we take these especially seriously:

- an app other than Mingji calling the monitor's interface, or reading its records, event buffer, database or exports;
- the pairing key or debugging connection being obtained or misused by another app;
- the monitor or app management changing, disabling or removing apps without the user's confirmation;
- update checks or installs bypassing the size, SHA-256, package or signature checks;
- the local VPN behind Record domains leaking, altering or forwarding anything other than DNS queries;
- any data leaving the phone without the user exporting it.

These are usually not security vulnerabilities; please file them as ordinary issues:

- missed or false reports of an app's behaviour (see [CONTRIBUTING.md](CONTRIBUTING.md));
- problems that need an attacker to already have root, shell access or the unlocked phone in hand;
- limits of Android or of a phone maker's system.
