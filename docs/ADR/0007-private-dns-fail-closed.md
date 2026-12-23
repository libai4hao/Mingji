# ADR 0007：域名记录遵守 Android Private DNS，无法加密时 fail closed

- 状态：Accepted（2026-12-20；2026-12-21 修订网络选择：以系统默认网络为准，候选冲突时暂停）
- 平台依据：[Android LinkProperties API](https://developer.android.com/reference/android/net/LinkProperties)
- 范围：可选域名记录的 DNS-only VPN 与上游转发

## 背景

域名记录通过 `VpnService` 接收 DNS 查询，并自行向选定网络的 DNS 服务器发送 UDP/TCP 53。Android `LinkProperties` 明确区分：

- `isPrivateDnsActive() == true`：Private DNS 正在使用；如果 `privateDnsServerName == null`，属于 opportunistic 模式，应用仍必须加密发送到 `getDnsServers()` 返回的服务器。
- `privateDnsServerName != null`：strict 模式，所有 DNS 查询必须加密发送到指定主机名，并验证证书。

因此，仅检测 `privateDnsServerName` 会漏掉 active 的 opportunistic 模式；继续向 53 端口转发会违背系统 DNS 隐私策略。

## 决策

1. 网络选择以 Android 当前默认网络（`ConnectivityManager.activeNetwork`）为准，并监听默认网络切换、能力与 `LinkProperties` 变化后重新判定。只在系统给不出默认网络时，才在可用候选中按 validated / Wi‑Fi / 系统顺序兜底；若多个可用候选网络的 DNS 隐私状态不一致（有的要求加密、有的允许明文），视为无法确认默认网络并暂停记录。先选网络，再检查该网络的 DNS 隐私状态。不得因默认网络要求加密而退回另一个网络的明文 DNS。
2. `isPrivateDnsActive()` 为真，或 `privateDnsServerName != null` 时，暂停域名记录并关闭 DNS-only VPN TUN，由 Android 系统 resolver 接管查询。
3. 不在本次改动中自建 DoT 客户端。只有当上述条件均不成立时，才允许现有 UDP/TCP 53 转发。
4. 前台服务与网络 callback 在暂停时保持运行；策略允许后重新建立 TUN。通知栏和设置页明确显示暂停原因，且用户仍可停止记录。默认网络没有给出 DNS 服务器时标为等待网络；候选冲突时标为暂停。网络 callback 是策略变化的主路径；兜底复查按屏幕状态调整间隔：亮屏每 5 秒、息屏每 30 秒重读默认网络与隐私策略，回调延迟或丢失时策略变化最迟延后一个复查间隔生效，不降级为明文。
5. 网络策略发布与 UDP 初次发送/重发、TCP DNS payload 写入通过同一把锁串行化，避免策略状态更新后仍从旧 snapshot 继续发送明文查询。

## 后果

- 优点：不削弱 Strict 或 active Opportunistic Private DNS；不引入证书校验和 DoT 实现的额外攻击面；网络策略恢复后可自动继续记录。
- 代价：Private DNS active/strict 期间没有域名记录；前台服务仍需显示暂停状态。
- 限制：应用内 DoH 等加密 DNS 仍不可见；网络回调到达之前已发出的查询无法追溯撤回。

## 验收

- 单元测试覆盖 strict、active opportunistic、inactive opportunistic、同一网络策略状态变化后的重新判定、默认网络优先于 validated/Wi‑Fi 排序、默认网络没有 DNS 时等待、无默认网络时候选隐私状态冲突直接暂停，以及默认网络要求加密时不回退到其他网络。
- 真机抓包验证：Private DNS active/strict 时没有 Mingji 发出的 UDP/TCP 53 DNS payload；Android 系统 DNS 能正常工作；策略解除后 TUN 自动恢复。
- 真机验证停止通知在暂停期间仍可用，且关闭开关后 service 与 TUN 均退出。
