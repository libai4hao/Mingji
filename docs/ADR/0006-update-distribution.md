# ADR 0006：更新分发与镜像策略

- 状态：接受
- 日期：2026-12-16
- 影响范围：`Updates`/`Mirrors`、`docs/release.json`、`docs/download-pages.json`、发布工作流、README

## 背景

更新分发同时受四个条件约束：

- 隐私口径：应用除可关闭的更新检查与用户主动下载更新包外不发起网络请求；不引入统计或账号。
- 网络可达性：`github.com` 在部分网络可访问，但 Release 资产域名可能不可达；国内用户需要手动下载入口。
- 分发身份：本仓是个人分支，已改名明迹 Mingji，使用独立包名 `com.libai4hao.mingji` 与独立自签证书，与上游 `ybblab/Jiumi` 及旧版 Jiumi 构建的包名、签名均不同，不能互相覆盖安装。
- 可信校验：更新包必须可验证版本、包名、大小、SHA-256 与签名证书。

## 决策

1. **只读静态清单，清单只认本仓发布**：更新检查不调用 GitHub API，只读取 `release.json`。在清单没有独立签名之前，清单**只从本仓 GitHub Release 读取**（`releases/latest/download/release.json`）；来源与顺序写在 `assets/update/mirrors.json`，不写死在代码。镜像（`mirrors.json` 的 `direct` 条目）只提供包体，必须带 `apk` 地址；`manifest` 字段自 2026-12-23 起不再被 App 读取，仅为旧配置保留解析。`release-assets` 分支只保存每次发布通过 `verify-apk` 的 APK 与描述它的 `release.json`，由 `Publish release mirror` 工作流在草稿发布后放进同一次提交并一起刷新 jsDelivr 缓存；镜像分支与 `docs/release.json` 快照上的 `release.json` 仅随工作流同步、供发布与镜像工具使用，App 不读。理由：清单决定下哪份包、校验哪个摘要，能改清单的人就能把检查指向自己的包。
   - 修订记录：2026-12-16 初版为「jsDelivr 清单 + 包体 → GitHub 兜底」；2026-12-23 修订为上面的「清单只认 GitHub、镜像只供包体」，旧顺序作废。若将来给清单加独立签名，镜像才可重新成为清单来源（见 PRD UPD-01）。
2. **白名单与拒绝策略**：`Mirrors.PROVIDERS = {"github", "direct"}`；未知 provider、缺 https 地址或清单字段不合法（tag/包名/APK 名/大小/SHA-256/双语说明）时整份拒绝并退回仅 GitHub，不猜测可用性。
3. **手动下载页与镜像分离**：需要浏览器执行的分享页不放进 `mirrors`，而是作为 `download_pages` 单独承载。唯一人工维护处是 `docs/download-pages.json`；2026-12-17 蓝奏云入口失效后改为列出 jsDelivr 镜像页。发布时由 `release.py verify-apk` 并入 `release.json`，换包后由 `release.py sync-pages` 回填 `docs/release.json`，覆盖 release 资产后触发 `Publish release mirror` 刷新镜像分支与 jsDelivr 缓存。
4. **发布说明固定提示**：发布工作流用 `release.py notice` 把当前手动下载链接、个人构建签名不兼容、以及“切换版本前先导出记录，卸载会丢失本机数据”的提示固定追加到 GitHub Releases 说明；README 同时给出 jsDelivr 镜像下载链接，不再要求读者打开 JSON 查找。
5. **断点续传与校验**：同一次下载的重试之间保留中断前已接收的部分文件，下一次重试用 `Range` 从已有字节继续；服务端忽略 Range 时从头重下；全部来源与重试都失败则清除部分文件。完整文件仍须通过大小、SHA-256、包名、版本号与签名校验，校验失败立即丢弃并切换来源/重试。
6. **隐私披露**：更新检查（默认开启、可关闭）与用户主动下载更新包会连接 jsDelivr CDN 或 GitHub，可能暴露 IP 与请求时间；请求不携带监测记录或统计信息。README、PRD、SECURITY 统一这一口径。
7. **个人构建独立签名**：发布使用仓库 secrets 中的自签证书，`release.py verify-apk` 校验签名证书 SHA-256；不尝试伪装成上游官方包，不提供跨签名覆盖安装。

## 放弃的方案

| 方案 | 为什么不用 |
|---|---|
| GitHub API 查询最新 Release | 需要 API 配额、请求特征更明显，且同样受网络可达性影响 |
| 在 APK 内写死单个版本的下载链接 | 换包即过期；只能由已发布清单携带，或指向随发布刷新的稳定镜像地址 |
| 把需要浏览器脚本的分享页放进 `mirrors` 自动下载 | 应用无法直接解析直链，会把“打不开”伪装成可用镜像 |
| 继续依赖蓝奏云手动下载页 | 2026-12-17 起用户侧已不可用，改由 jsDelivr 镜像页承接手动下载 |
| 启用 `pan123` 占位作为自动镜像 | 尚无解析器与平台凭证/流量权益，贸然启用会导致检查失败 |
| 自建更新服务器 | 需要长期运维、证书与费用，超出个人分支范围 |

## 后果

- 新增镜像或下载页必须同时改配置、文档与契约测试；`check_repository.py` 校验 `docs/release.json` 的 `download_pages` 与 `docs/download-pages.json` 一致。
- 自动下载优先走 jsDelivr 镜像，失败后回退 GitHub；镜像缓存未刷新或内容被篡改都会被大小/SHA-256/签名校验拒绝，不影响回退路径。
- 每次换包后需要更新 `docs/download-pages.json` 并运行 `release.py sync-pages`；发布草稿公开后，`Publish release mirror` 工作流把 `mingji.apk` 与 `release.json` 作为一个提交刷新到 `release-assets` 分支，自动提交 `docs/release.json`，并用 `--generated` 跑一遍仓库契约校验；README 中的镜像链接无需随版本改动。
- 更新链路保持可审计：应用只信任通过大小、SHA-256、包名与签名校验的包，任何校验失败都不进入系统安装器。