# 发布签名密钥：备份、恢复与轮换评估

- 状态：现行规程
- 适用范围：维护者；发布流程、密钥保管与将来可能的签名轮换
- 本文不记录任何密钥、密码、指纹原文或本机路径；实际值只在离线备份与 GitHub 仓库设置里

## 1. 签名身份现状

- 明迹（Mingji）使用独立包名 `com.libai4hao.mingji` 与一把自签证书签名，与上游 `ybblab/Jiumi` 及旧版 Jiumi 构建互不兼容（见 [ADR 0006](ADR/0006-update-distribution.md)）。
- 发布工作流只从 GitHub 仓库 `release` environment 读取签名材料：

| 名称 | 类型 | 用途 |
| --- | --- | --- |
| `SIGNING_KEYSTORE_BASE64` | secret | 签名 keystore（`.jks`）的 base64 |
| `SIGNING_ALIAS` | secret | keystore 内密钥别名 |
| `SIGNING_STORE_PASSWORD` | secret | keystore 库密码 |
| `SIGNING_KEY_PASSWORD` | secret | 密钥密码 |
| `SIGNING_CERT_SHA256` | variable | 发布证书 SHA-256 指纹（`release.py verify-apk` 用它核对签名结果） |

- `.github/workflows/release.yml` 只在签名步骤把 keystore 解码到 `$RUNNER_TEMP`、`chmod 600`，并在步骤退出时 `trap` 删除；`release.py verify-apk` 要求 `apksigner` 报告的 signer 证书指纹与 `SIGNING_CERT_SHA256` 一致，且 manifest 记录同一个指纹。

## 2. 密钥丢失的后果

Android 只允许同一签名（或 APK Signature Scheme v3 轮换链）的包覆盖安装：

- 私钥丢失且无备份 → 无法再发布能覆盖现有用户的升级包；所有用户只能卸载重装。卸载会丢失本机监测数据，并一并删除明迹保存的「已卸载应用安装包备份」（想保留的须先在「应用 › 已卸载」恢复，或提前导出记录）。
- 私钥泄露 → 任何持有者都能签出可覆盖安装的包，等同攻破更新链；处置同「丢失」，且需要公开提醒用户。
- 因此这把密钥的离线备份与恢复演练和代码本身同等重要。

## 3. 离线备份规程

1. **备份内容**：keystore 文件、`SIGNING_ALIAS`、`SIGNING_STORE_PASSWORD`、`SIGNING_KEY_PASSWORD`、证书 SHA-256 指纹（放置一份只写指纹不写密码的说明）。
2. **副本数量与位置**：至少两份离线副本，放在两处相互独立的位置（例如两块离线介质或一块离线介质加一份密封纸质记录）；开发机与 CI 不是备份。备份不进任何 git 仓库、不进云盘明文、不贴进聊天、issue 或日志。
3. **密码与密钥分离**：keystore 与两个密码不要放在同一处；备份清单只记存放位置代号、备份日期与保管人。
4. **恢复演练（至少每年一次，换机或改动 secrets 后再做一次）**：
   - 在隔离的临时目录解码 keystore，用 `keytool -list -v` 核对 alias 与证书 SHA-256；
   - 用该 keystore 对任一测试 APK 执行 `apksigner sign` 与 `apksigner verify --print-certs`，确认指纹与 `SIGNING_CERT_SHA256` 一致；
   - 演练完成后删除临时文件，把日期记入备份清单；不要把命令输出中的指纹以外的内容贴到公开处。
5. **GitHub 侧权限**：
   - `release` environment 的 secrets 只允许维护者触发/审批的工作流使用；
   - `Prepare release draft` 只能在 `main` 上手动触发（`workflow_dispatch`），且 tag 必须已在 `main` 历史中；
   - 定期检查仓库 Settings 的 Secrets、Variables、Environment 与 Deploy keys，移除不再需要的授权。
6. **更新 secrets**：重新上传 keystore 或改密码后，在同一轮里更新 `SIGNING_KEYSTORE_BASE64` / `SIGNING_ALIAS` / 两个密码，并确认 `SIGNING_CERT_SHA256` 仍与 keystore 指纹一致；下一次发布用 `verify-apk` 结果确认。

## 4. APK Signature Scheme v3 密钥轮换评估

**结论**：技术上可行（`minSdk 30`，全部目标设备支持 v3 轮换），但成本与风险都不低；**当前不做轮换**，先把第 3 节备份与演练落实。若将来确需轮换，按下面的前置条件与步骤单独排期。

### 4.1 机制

- APK Signature Scheme v3 允许用旧签名者给新签名者签发 `proof-of-rotation` 链（lineage）。用新密钥并附带 lineage 签出的 APK，在 Android 9+ 上可覆盖安装旧签名的版本。
- lineage 是后续每一次轮换的根：丢失后无法再延续该签名链。

### 4.2 明迹自身的约束（轮换前必须先解决）

1. **应用内更新校验会拒绝轮换包**：`Updates` 安装前用 `sameSigners(installed.signingInfo.apkContentsSigners, candidate.signingInfo.apkContentsSigners)` 比较当前 signer。轮换后的候选包当前 signer 是新证书，而设备上已安装的是旧证书 → 现有版本会拒绝把新包交给系统安装器（系统安装器本身认可 lineage，但明迹先挡下了）。具体位置与可用 API 见 4.5。
   - 前置改动：先用旧密钥发布一版「识别 `signingInfo.signingCertificateHistory`（past signing certificates）与 lineage」的校验更新；
   - 只装了更早版本的用户，仍无法通过应用内更新跨到轮换版（需要系统安装器直接安装）；因此轮换前要留出足够时间让用户升到兼容版本。
2. **发布工具与清单字段**：`release.py verify-apk` 目前要求 `apksigner verify --print-certs` 输出单一 signer 且等于 `SIGNING_CERT_SHA256`；轮换产物在 `apksigner` 中的 signer 展示、`release.json` 的 `signing_certificate_sha256` 字段以及 `check_repository.py` 的契约都要先实测确认并更新。
3. **文档与界面**：关于页、README 与 SECURITY 中「独立自签证书」的表述与指纹展示需要同步。
4. **真机验收**：旧版 → 轮换版分别走「应用内更新」和「系统安装器」两条路径，各在至少 Android 15 与 Android 16/17 机型上验证一次。

### 4.3 轮换步骤草案（不要直接执行）

1. 发一版支持 lineage 的旧签名 APK，并让用户跨过这一版；
2. 生成新 keystore，用 `apksigner rotate` 生成由旧签名者签发给新签名者的 lineage 文件；
3. 立即按第 3 节备份新 keystore、两个新密码、alias、新指纹与 lineage 文件；
4. 用新密钥加 `--lineage` 签名，`apksigner verify --print-certs` 与真机安装确认；把 `SIGNING_*` secrets 换成新密钥，`SIGNING_CERT_SHA256` 换成新指纹；
5. 旧 keystore 与 lineage 长期归档（只要还想继续轮换就不能丢）；
6. 回退边界：发布前可弃用新密钥；轮换版一旦发出，无法退回到旧密钥覆盖已升级设备。

### 4.4 风险清单

- 未带 lineage 直接用新密钥签名 = 与丢失密钥相同，所有用户需卸载重装；
- lineage 未归档 → 下一次轮换断链；
- 轮换与包名变更、数据库降级等同时进行 → 用户必然重装且难以定位原因；
- 轮换期间忘记更新 `SIGNING_CERT_SHA256` → 发布验证失败（可在 CI 阶段拦截，不会发出错包）。

### 4.5 代码级兼容性核对（2026-12-21）

本轮逐处核对了仓库内所有使用 APK 签名身份的地方，并用临时测试密钥与带 lineage 的测试 APK 在本机 build-tools 37.0.0 与 Android 17 真机上核对了 `apksigner` 输出和归档 history 语义。**除应用内更新外，其余链路无需修改即可处理 v3 轮换产物；前置改动集中在 `Updates.kt`、发布脚本和发布清单的信任锚上。** 以下为核对结果，多签名者与损坏 lineage 的拒绝路径仍未实测（见 4.5.1）。

| 位置 | 现状 | 轮换影响 | 处理 |
| --- | --- | --- | --- |
| `code/app/.../update/Updates.kt`：`isUpgradeOfThisApp` / `sameSigners` | 比较已安装与候选 APK 的 `apkContentsSigners` 指纹集合，要求完全相等且非空；`sameSigners` 目前没有直接单测（`UpdateFlowTest` 注入 `verifyDownloaded` 绕过该判定） | 旧版本拒绝已轮换的新包（轮换后 `apkContentsSigners` 是新证书）；这是 4.2 第 1 条的具体位置 | 轮换前必须发一版兼容校验，规则见 4.5.1；把判定抽成可用 JVM 单测覆盖的纯函数 |
| `PackageManager.hasSigningCertificate(pkg, cert, CERT_INPUT_SHA256)` | 未使用 | 只能查询**已安装包**的签名历史，不能直接检查下载下来的候选 APK，无法替代候选包判定 | 不用于候选包；可用于安装后回读或诊断「已安装包是否包含旧证书」 |
| `code/core/probe/.../BackupIntegrity.kt`、`ProbeService.reinstall`、`AppBackups.kt` | 备份清单记录已安装包的 `apkContentsSigners` 指纹；恢复前校验归档 APK 的 `apkContentsSigners` 指纹，安装后回读的也是 `apkContentsSigners`；三处针对同一组 APK 的当前签名者 | v3 轮换 APK 的 `apkContentsSigners` 是当前（最新）证书，三处一致，不会因第三方应用轮换而失配 | 不需要改动；保持只记 `apkContentsSigners`，不要把历史证书混进 `signerSha256` |
| `code/app/.../data/AppProfile.kt`：`signers()` | 单签名者时读取 `signingCertificateHistory`，多签名者时读取 `apkContentsSigners` | 已展示当前证书与历史证书，轮换后不丢信息 | 不需要改动 |
| `code/scripts/release.py verify_apk` | `apksigner verify --verbose --print-certs` 后要求 `Signer #N certificate SHA-256 digest` 恰好一条且等于 `SIGNING_CERT_SHA256` | 2026-12-21 用 build-tools 37.0.0 实测带 `--lineage` 的轮换测试 APK：`verify --verbose --print-certs` 报 `Number of signers: 1`，但证书行是 `V3.1 Signer: (minSdkVersion=33…)`（新证书）与 `V3.0 Signer: (minSdkVersion=24…32)`（旧证书），**没有** `Signer #N certificate SHA-256 digest` 行；`verify_apk` 的正则匹配到 0 条，确定会拒绝轮换包 | 轮换前改造 `verify_apk`：按 `V3.* Signer` 行取 SDK 33+ 的当前证书（新指纹）与低版本旧证书，并用 `apksigner lineage --in <apk> --print-certs` 显式核对旧→新证书链（`Signer #1 in lineage` 为旧、`Signer #2` 为新）；在 `release.json` 记录新证书指纹与 lineage 摘要。不要只按 `Number of signers: 1` 放行 |
| `.github/workflows/release.yml`：签名步骤 | `apksigner sign --ks ... --ks-key-alias ...`，无 `--lineage`；secrets 只有 keystore、alias、两个密码，`SIGNING_CERT_SHA256` 在 repository variable | 没有 lineage 直接用新密钥签名等于丢失密钥；需为轮换引入 lineage 文件 secret 与 `--lineage` 参数 | 轮换前新增 lineage 的 secret（如 `SIGNING_LINEAGE_BASE64`）与签名参数；在此之前继续禁止用新密钥直接发布 |
| `code/scripts/release.py verify_published` + `.github/workflows/publish-release.yml` | 发布后校验用 main 上已有的 `docs/release.json`（`--trusted`）钉住 `package` 与 `signing_certificate_sha256`；`check_repository.py` 校验清单与 `docs/download-pages.json` | 轮换版 `release.json` 的 `signing_certificate_sha256` 是新证书，与 main 上旧清单不同 → `verify-published` 会拒绝；这是阻止「换签名身份」的锚，也必须在轮换时显式放行一次 | 轮换前设计显式轮换锚（例如在清单或仓库中记录由旧证书签发的新指纹/lineage 摘要，`verify_published` 校验新指纹等于该锚），不能简单删掉 `--trusted` |
| `Updates.ReleaseManifest.parse` | 只校验 `release.json` 的 tag、版本、包名、APK 名、大小、SHA-256 与两语说明，不校验 `signing_certificate_sha256` 字段 | 清单里的指纹字段仅供发布工具和信任锚使用；应用内真正比对的是 APK 自身签名 | 轮换兼容判定不依赖清单字段；保留字段供发布链与审计 |
| `docs/ARCHITECTURE.md` / `SECURITY.md` | 更新包校验描述为「包名与签名校验」 | 轮换后需补充「签名身份（含 v3 lineage）」的准确表述 | 与兼容版同批更新 |

#### 4.5.1 若将来做轮换：应用内候选包判定建议

- 已安装侧读取 `installed.signingInfo`，候选侧读取 `candidate.signingInfo`（`getPackageArchiveInfo(..., GET_SIGNING_CERTIFICATES)`）。
- 维持现有严格路径：`candidate.hasMultipleSigners() == false` 且 `installed.apkContentsSigners` 与 `candidate.apkContentsSigners` 完全相等 → 接受（未轮换时行为不变）。
- 仅当候选包满足 `candidate.hasPastSigningCertificates() == true`、`!candidate.hasMultipleSigners()`，且 `candidate.signingCertificateHistory`（最旧→最新，最后一个元素为当前证书）包含已安装的当前签名者、最后一个元素等于 `candidate.apkContentsSigners` 时，才接受轮换；版本号仍需单调递增、包名仍需一致。
- **归档 APK 的 history 实测（2026-12-21，Android 17 / API 37，OnePlus PKG110）**：用临时 JKS（旧→新，`apksigner rotate` 生成 lineage）对测试 APK 以 `apksigner sign`（v2/v3 开启、v1 关闭，提供旧+新 signer 与 `--lineage`）签出轮换包；设备端以 `PackageManager.getPackageArchiveInfo(path, GET_SIGNING_CERTIFICATES)` 读取归档，返回 `hasMultipleSigners=false`、`hasPastSigningCertificates=true`，`apkContentsSigners` 只有新证书，`signingCertificateHistory` 为 `[旧证书, 新证书]`（**最旧→最新，当前证书在末位**）。因此单签名者 v3 lineage 的归档 history 由系统解析返回且可直接用于候选判定：判定应要求 history 包含已安装签名者，且**最后一个元素**等于 `apkContentsSigners`（当前新证书），不要沿用「当前在前」的假设；多签名者组合 v3.1 lineage、伪造或断裂 lineage 的拒绝行为仍未实测，仍按 fail closed 处理。
- 多签名者组合的 v3.1 lineage、以及伪造或断裂 lineage 的归档拒绝行为，仍须在 Android 15–17 设备上用带 `apksigner --lineage` 的测试包实测确认；未确认前一律按拒绝处理（fail closed）。即使应用内判定偏宽，系统安装器仍会在安装时复核 v3 lineage；应用内校验只是提前拒绝并避免误把不匹配的包交给安装器。
- 把判定写成不依赖 Android 类的纯函数并补单测（当前 `sameSigners` 没有直接单测），覆盖：未轮换同证书接受、不同证书拒绝、空签名拒绝、候选带合法历史接受、历史不含已安装证书拒绝、多签名者拒绝。

#### 4.5.2 结论与触发条件

- **现在不做轮换实现**：当前 `minSdk 30` 与单一自签密钥下，正常升级不依赖轮换；轮换的收益只在「计划换密钥」或「旧密钥泄露后仍想保住覆盖安装」时才体现，而一旦执行就必须先发兼容版本并守住 lineage，步骤不可逆。
- **先做（维持现状即可）**：第 3 节离线备份与年度恢复演练；`SIGNING_CERT_SHA256` 只放在 GitHub repository variable，不写进代码或清单模板。
- **真要轮换时按顺序做**：① 把 4.5.1 的纯函数判定与单测合入，用旧密钥发布至少一个版本并等待用户升级覆盖；② 用 `apksigner rotate` 生成 lineage 文件并离线备份；③ 改造 `release.yml` / `verify_apk` 支持 `--lineage` 与 lineage 显式校验；④ 设计并落地 `verify_published` 的显式轮换锚；⑤ 真机走通「旧版应用内更新 → 轮换版」「系统安装器覆盖安装」「备份恢复回读」三条路径。
- **不建议做的捷径**：直接删掉 `sameSigners` 或 `verify_published` 的证书固定、只用 `hasSigningCertificate` 替代候选包校验、或未带 lineage 直接换密钥。

## 5. 更新清单独立签名密钥（2026-12-24 启用）

更新清单 `release.json` 用一把独立于 APK 签名证书的 ECDSA P-256 密钥签名，签名文件 `release.json.sig` 是文本三行：

```
mingji-manifest-v1
mingji-2026-12
<Base64 的 DER 签名（SHA256withECDSA，覆盖 release.json 按 LF 规范化后的字节）>
```

- **私钥位置与备份**：离线私钥在仓库外保管，当前本机副本为 `D:\keys\mingji\update-manifest\manifest-signing-key.pem`（PKCS#8 PEM，权限仅本人可读）；公钥为同目录 `manifest-signing-key.pub.pem` / `.pub.der`。按第 3 节同样规则离线备份；丢失后不能吊销已发布的公钥，只能换一把新 key id 并在 App 中内置新公钥后发版（旧版本会拒收新清单，但仍可用 GitHub 上未过期的旧清单）。这把钥匙与 APK 签名 keystore 分开保管；泄露后攻击者可伪造清单，但装不上没有本应用 APK 签名证书的包。
- **内置公钥**：`code/app/src/main/assets/update/manifest_keys.json` 的 `keys` 数组，每项 `{ "id": "<key id>", "public_key": "<Base64 X.509 SPKI>" }`。当前内置 `mingji-2026-12`。App 只接受签名里 `key id` 与内置公钥之一匹配且验签通过的清单（GitHub 来源同样必须验签），缺失、格式错、未知 key id 或签名不匹配的来源整份跳过，不回退到未签名信任。
- **发布 secret**：GitHub 仓库 secret `MANIFEST_SIGNING_KEY_PKCS8_B64` = PKCS#8 PEM 文件的 Base64（单行，无换行），由 `release.yml` 解码到 `$RUNNER_TEMP/manifest-key.pem` 后立即 `sign-manifest`，再 `verify-manifest` 校验，步骤结束删除临时文件；可选 variable `MANIFEST_SIGNING_KEY_ID` 覆盖默认 `mingji-2026-12`。`publish-release.yml` 下载 `release.json.sig`、用仓库内公钥验签，并把清单与签名一起放进 `release-assets` 分支和 `docs/`。
- **本地工具**：
  - `release.py sign-manifest --manifest <path> --key <pem> [--signature <path>] [--key-id <id>]`：写 `<manifest>.sig`。签名与验签前都把 manifest 的 `\r\n` 规范化为 `\n`：仓库内的 LF 字节才是签名对象，Windows 工作区 `core.autocrlf=true` 检出的 CRLF 文件与 CI、发布资产、App 收到的 LF 清单共用同一份签名；不要手改签名文件或用原始 CRLF 字节重新签名。
  - `release.py verify-manifest --manifest <path> --signature <path> [--keys <manifest_keys.json>]`：按内置公钥验签。
  - `release.py sync-pages` 会改写 `docs/release.json`，改后必须带 `--key <pem>` 重新签名，否则脚本在存在 `.sig` 时直接报错；`check_repository.py` 也会校验 `docs/release.json.sig` 存在且验签通过。
- **轮换**：保留旧公钥，先随一个版本内置新公钥（`keys` 数组加新项，新 key id 如 `mingji-2027-06`），再切换发布 secret 为新私钥并用新 key id 签名；等仍在使用旧版本的客户端完成更新后，才可移除旧公钥并换 key id 前缀发版。
- **边界**：签名只防篡改与来源冒充，不防回放更早的有效清单，见 `SECURITY.md` 残余风险。

## 6. 相关文件

- `.github/workflows/release.yml`：构建、签名、`verify-apk`、`sign-manifest`、创建草稿发布
- `.github/workflows/publish-release.yml`：草稿发布后验签清单、刷新 `release-assets` 镜像与 `docs/release.json` / `.sig`
- `code/scripts/release.py`：发布工具（`identity`、`verify-apk`、`verify-published`、`sync-pages`、`sign-manifest`、`verify-manifest`）
- `code/app/src/main/assets/update/manifest_keys.json`：App 内置的清单验签公钥
- `CONTRIBUTING.md`「更新镜像」「构建与测试」
- `SECURITY.md`：漏洞与密钥泄露的报告方式