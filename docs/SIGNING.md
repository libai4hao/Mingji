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

1. **应用内更新校验会拒绝轮换包**：`Updates` 安装前用 `sameSigners(installed.signingInfo.apkContentsSigners, candidate.signingInfo.apkContentsSigners)` 比较当前 signer。轮换后的候选包当前 signer 是新证书，而设备上已安装的是旧证书 → 现有版本会拒绝把新包交给系统安装器（系统安装器本身认可 lineage，但明迹先挡下了）。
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

## 5. 相关文件

- `.github/workflows/release.yml`：构建、签名、`verify-apk`、创建草稿发布
- `.github/workflows/publish-release.yml`：草稿发布后刷新 `release-assets` 镜像与 `docs/release.json`
- `code/scripts/release.py`：发布工具（`identity`、`verify-apk`、`verify-published`、`sync-pages`）
- `CONTRIBUTING.md`「更新镜像」「构建与测试」
- `SECURITY.md`：漏洞与密钥泄露的报告方式