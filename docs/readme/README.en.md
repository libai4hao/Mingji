<div align="center">

<img src="../images/mingji-icon.png" alt="Mingji icon" width="80" />

# Mingji 明迹

See what apps do in the foreground and background, then decide to keep, restrict, disable or uninstall them.
<br>For Android users willing to complete a one-time wireless debugging setup: no root or computer needed, records stay on your phone.

**[Download APK](https://github.com/libai4hao/Mingji/releases/latest)**

<sub>Android 11 and later · ARM64 · APK about 6 MB · <a href="../../LICENSE">Apache 2.0</a></sub>

[简体中文](../../README.md) · **English** · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · [Deutsch](README.de.md) · [Français](README.fr.md) · [हिन्दी](README.hi.md) · [Bahasa Indonesia](README.id.md) · [Português (Brasil)](README.pt-BR.md) · [Русский](README.ru.md)

<sub>README translations; the app interface supports Chinese and English only.</sub>

</div>

> **This repository is a personal build.** It is a personal fork of [ybblab/Jiumi](https://github.com/ybblab/Jiumi), renamed Mingji, with its own package name `com.libai4hao.mingji` and a self-generated signing certificate. It shares neither package name nor signing key with the upstream Jiumi or earlier builds, so none of them can be installed over or upgraded to another. The “Download APK” link above points to [this repository’s releases](https://github.com/libai4hao/Mingji/releases/latest). Before switching from an earlier build, export your records in the app: uninstalling loses local monitoring data and the install-file backups of apps deleted from Mingji (restore any you still want under Apps › Uninstalled first), while exported files stay where you saved them.

**Three steps to start:** ① follow the setup to turn on wireless debugging and enter the 6-digit pairing code → ② tap Start monitoring on the Monitor page → ③ review Attention and the ranking by app, then decide whether to restrict, disable or uninstall.

**Why trust it:** every record carries its source and an evidence level (missing a record beats a false alarm); management actions are read back from the system and reported as unconfirmed when that fails; apart from the update check, which can be turned off, nothing is uploaded and no other network request is made.

## A quick look at the app

<p align="center">
  <a href="../images/monitor.en.png"><img src="../images/monitor.en.png" width="196" alt="30 days of activity with an attention heatmap" /></a>&nbsp;
  <a href="../images/monitor-week.en.png"><img src="../images/monitor-week.en.png" width="196" alt="7 day trend with an attention heatmap" /></a>&nbsp;
  <a href="../images/by-app.en.png"><img src="../images/by-app.en.png" width="196" alt="Apps ranked by accesses and background activity" /></a>&nbsp;
  <a href="../images/app-detail.en.png"><img src="../images/app-detail.en.png" width="196" alt="An app’s 30 day activity curve" /></a>
</p>

<p align="center">
  <a href="../images/timeline.en.png"><img src="../images/timeline.en.png" width="196" alt="Timeline of app activity and status" /></a>&nbsp;
  <a href="../images/by-type.en.png"><img src="../images/by-type.en.png" width="196" alt="Activity grouped by type with app and record counts" /></a>&nbsp;
  <a href="../images/apps.en.png"><img src="../images/apps.en.png" width="196" alt="App list grouped by installation source" /></a>&nbsp;
  <a href="../images/connection.en.png"><img src="../images/connection.en.png" width="196" alt="Four ways to start: wireless debugging, network debugging, Shizuku and root" /></a>
</p>

<p align="center"><sub>These screens use sample data. The apps and addresses are invented. Tap an image to enlarge it.</sub></p>

## Features

### Understand activity

| Feature | What you can do |
| --- | --- |
| Activity overview | See the total, trend, average, peak and background count for the **session, today, 7 days or 30 days**. Tap or slide along the curve to read a time span. Time spans with no monitoring and no records are marked No records. |
| Needs attention | Use the **heatmap** to see which days and hours stand out, and review data sent in the background, sensitive activity in the background, repeated reads in a short time and repeated attempts after a refusal. Repeated reads of lower-sensitivity data such as the app list and usage records are folded apart: they are not alerted and do not colour the heatmap. |
| Ranking by app | Find the most active apps by all or background accesses and compare the data they reached. Routine system activity is folded into its own section. |
| App details | Follow a single app on the same curve. Tap a kind of data to show only that kind in the curve and timeline. Its app profile lists what the phone reports about the app. |
| Activity records | Browse **56 types of access in 12 groups**, including location, clipboard and device identifiers. View records by time, app or type, and filter for background activity. |
| Network activity | See connection addresses and available traffic measurements by app. With domain recording on, a connection can also show the domain it reached. |
| System history | Open an app's details to see the permission access records and totals Android retains, including some activity from before monitoring began. |
| App profile | Open an app's details to see what the phone reports about it: version and SDK levels, APK size and splits, cleartext HTTP and debuggable, shared user ID, signing certificate fingerprints (tap to copy), apps sharing its UID or its signer, native libraries by architecture, and its declared components of all four kinds. Only what the phone reports; long lists show the first 20 until you ask for more. |
| Background limits | In an app's details, see whether it is running now and force-stop it when needed; put it in the system's Restricted standby bucket or undo that; cancel or restore its battery exemption. Each change asks for confirmation first and is read back from the system afterwards, and only limits Mingji set can be undone here. |
| App order | In Settings › App management › App order, sort by name, or by install, disable or uninstall time within each group, newest or oldest first. An app whose time is unknown is listed last. |
| Export one app | From an app's details, export that app's records: the same archive as Settings › Logs › Export logs, plus `summary.md` (the window's totals, with a table by kind of data and a table of process start reasons) and `app/profile.json` (what the phone reports about the app). |

### Monitoring and records

| Feature | What you can do |
| --- | --- |
| Monitoring allowlist | Choose apps not to monitor under Settings › Monitoring › Monitoring allowlist. Mingji makes no new records for them and hides saved ones. Removing an app shows its records again. Activity while excluded is never backfilled. |
| Notifications | While monitoring, a notification shows how long it has run, with a stop button; turn it off in Settings › Notifications. Stopping waits for the monitor to finish, and if that is not confirmed within 30 seconds the card says so and offers End anyway. With Show summary on, it shows the session’s **accesses and how many were in the background**, naming no app. With Attention alerts on, you are notified when an app newly raises an item that needs attention, once per app and item in a session. With domain recording on, a separate domain recording notification shows its current state (recording or paused) and can stop it; the switch here does not affect it. |
| Log export | In Settings › Logs › Export logs, save records for a selected time range as a ZIP: the records one by one, each monitoring session, the raw tables, and a `summary.md` of totals with the reasons processes were started. |

## Manage apps

Apps are grouped by source. Open an app's details to review its activity and decide whether to make a change. App management actions start with you. After each change, Mingji reads the state back from Android to confirm it took effect, and shows the reason if Android refuses.

<p align="center">
  <a href="../images/app-disable.en.png"><img src="../images/app-disable.en.png" width="250" alt="Website demo showing the confirmation to disable an app" /></a>&nbsp;
  <a href="../images/app-delete.en.png"><img src="../images/app-delete.en.png" width="250" alt="Website demo showing the uninstall confirmation and backup notice" /></a>&nbsp;
  <a href="../images/app-restore.en.png"><img src="../images/app-restore.en.png" width="250" alt="Website demo showing Restore and Discard backup for an uninstalled app" /></a>
</p>

| Action | What happens |
| --- | --- |
| Permissions | Turn permissions off or on one at a time under Permissions in the app's details. The Manageable permissions master switch turns them all off at once; turning it back on restores only the permissions Mingji turned off. Permissions the system locks are shown as read only. A permission the system grants along with another (granting precise location also grants approximate location) is marked Granted through its group; the switch on that row only changes the explicit grant. The switches below under System switches turn app operations off or back on one by one; some systems do not let the shell change these operations, and the switch then reports that it could not turn it off. |
| Permission overview | Settings › App management › Permission overview lists, by permission group, which permissions the apps on this phone declare and how many of them are granted. It is read only; open an app to change permissions on that app's own page. |
| Special access | Settings › App management › Special access lists, for display over other apps, modify system settings, all files access and usage access, the apps set explicitly: the allowed ones one by one, the refused or ignored ones counted. It is read only — these are changed in the system’s own settings — and an item the phone does not report is called out separately. |
| Changes made here | Settings › App management › Changes made here lists what Mingji changed and the system still reports as in effect: permissions turned off, special access turned off, a restricted standby bucket and a removed battery exemption, one row each, with Restore putting one back. Network rules are restored under Network access. |
| Network access | On supported devices, block or restore network access for a single app with Android's own firewall, without using the VPN slot. The switch is locked with a reason when the app shares a UID with other apps, the rule was set by another tool, or Mingji cannot confirm that only this app is affected. |
| Disable or enable | Disabling applies to the current user and keeps the app and its data. Enable it again under Apps › Disabled. Disabled apps carry a snowflake badge. |
| Re-enabled | When Mingji finds an app it disabled has been enabled again, it marks the app Re-enabled in the list and its details. The timeline records when Mingji detected the change. Turn on Settings › App management › Disable again when re-enabled to have Mingji disable it again. |
| Uninstall an app you installed | Enter the full package name to confirm. Mingji backs up the base APK and any split APKs before uninstalling. You can try to reinstall the app from Apps › Uninstalled. Each backup records the package, version, signing certificate and SHA-256 of every APK; a restore checks them all, and a backup from an older Mingji, or one that changed since, is not installed. **Uninstalling clears app data. The backup contains only the installation files.** |
| Uninstall a preinstalled app | Turn on Allow uninstalling preinstalled apps in Settings › App management to uninstall supported preinstalled apps for the current user. The factory copy and app data are kept. You can try to restore the app from Apps › Uninstalled. Uninstalled apps carry a trash badge. If this setting is off, tapping Uninstall explains it and takes you to App management. Only when both Allow uninstalling preinstalled apps and Expert mode are on does "Uninstall for all users…" appear at the bottom of the page: the shared package is deleted through the system installer, so the current user, the work profile and secondary users all lose it, and its data is cleared with it. This step cannot be undone on the phone (the backup covers the current user only, so the app cannot be reinstalled; only a system update or a factory reset brings it back), so the confirmation shows its scope and asks for the package name. When the app has been updated, you can also remove the updates for all users first, which returns it to the factory version, and delete it then. |

Runs as in Settings › App management shows which identity carries out these actions. With root, or Shizuku started with root, disabling and enabling apps and uninstalling and restoring preinstalled apps run as root, so Mingji can change system apps the phone does not let the shell change. With wireless or network debugging they run as the shell, and the phone does not let it change some system apps; Mingji shows the reason. The shell uninstalls and restores apps you installed. Uninstalling affects only the current user and keeps copies in a work profile or second space.

Core system components are protected by default. Changing a component the phone depends on can affect system features. Mingji displays a warning before such changes.

## How does Mingji see background activity without root?

Android provides permission access records, connection tables, system traces and event logs as apps run. The Mingji monitor reads available system signals as the **shell user**. The app organizes them by rules and stores them in a database on your phone. Monitoring does not inject code into other apps. Actions such as disabling or uninstalling apps, turning off permissions or blocking network access require you to start them yourself in app management.

<p align="center"><img src="../images/how-it-works.en.png" alt="Apps generate Android system signals. The Mingji monitor reads them as the shell user, and the app organizes and stores the records on the phone. Optional domain recording takes DNS queries through a local VPN." width="900" /></p>

| Signal source | What Mingji can see |
| --- | --- |
| Permission access records (AppOps) | Which app used a permission and when, along with the history Android retains. |
| Connection tables | Which addresses apps connected to, sampled every five seconds by default. |
| System traces (Perfetto) | Identifiable system service calls and per-connection traffic where the system supports it. |
| Event logs | When a process started and the reason Android recorded. |

### Four ways to connect

| Method | Best for | First setup | After a phone restart |
| --- | --- | --- | --- |
| **Wireless debugging** (recommended) | Most phones, with no root or computer | Connect to Wi-Fi and enter a pairing code once on the phone | Pairing is kept. Wi-Fi and wireless debugging must be on |
| **Network debugging** | Phones with an ADB port already open | Find or enter the port and authorize in Android’s prompt if asked. No pairing code | The phone must open the port again |
| **Shizuku** | People who already use Shizuku | Start Shizuku and allow Mingji | Shizuku must be running |
| **Root** | Rooted phones | Allow Mingji in your root manager | Works while the grant remains |

All four run the monitor as the shell user. Only root, or Shizuku started with root, runs the app management actions listed above as root.

> **Network debugging safety:** Mingji connects only to the phone’s own address and never opens a port for you. A port opened with `adb tcpip` or similar is usually reachable by other devices on the same network. Use it only on networks you trust, never allow a debugging request you don’t recognize, and close the port when you don’t need it.

**Optional domain recording** uses a local VPN to receive DNS queries and forwards them unchanged to the current network's DNS servers only when Android permits cleartext DNS. Other traffic goes directly to its destination. Domain recording occupies the system VPN slot. If Android Private DNS is encrypting queries (including when Automatic mode has activated) or a provider is set (Strict mode), Mingji removes its DNS VPN and leaves queries to Android's system resolver rather than downgrading them to cleartext DNS; recording resumes when the current network no longer requires encryption. Encrypted DNS inside an app (such as DoH) is outside its visibility. While it is on, the notification shows the current state and a stop button. It is set up again after a restart of the phone or an update, where the system lets Mingji start on boot (ColorOS and similar keep a per-app setting for it); not when the VPN permission has been revoked or another app holds the VPN slot.

## Download and start monitoring

1. On an ARM64 phone running Android 11 or later, download and install the APK from [GitHub Releases](https://github.com/libai4hao/Mingji/releases/latest). If GitHub is slow from your network, fetch the current package from the [jsDelivr mirror](https://cdn.jsdelivr.net/gh/libai4hao/Mingji@release-assets/mingji.apk) (a stable address refreshed with every release; the old Lanzou entry was retired on 2026-12-17).
2. Choose a launch method on first opening Mingji. For wireless debugging, the recommended method, connect to Wi-Fi and follow the setup to allow notifications, turn on Developer options and enter the six-digit system pairing code in Mingji's notification. If the notification can’t be used, tap “Can’t type in the notification?” in step 3 and enter the code in split screen, a small window or the Quick Settings tile instead. If an ADB port is already open, you can choose network debugging instead.
3. Tap Start monitoring on the Monitor page. A persistent notification appears while monitoring is running. You can stop monitoring from the notification or the app.

<p align="center">
  <a href="../images/pairing-split.en.png"><img src="../images/pairing-split.en.png" width="196" alt="Other ways to pair: split screen or a small window" /></a>&nbsp;
  <a href="../images/pairing-tile.en.png"><img src="../images/pairing-tile.en.png" width="196" alt="Other ways to pair: the Quick Settings tile" /></a>
</p>

After a phone restart, a Mingji update or an interruption to the debugging service, Mingji tries to resume the same session when the selected connection is available, and again when you return to the app. If the card shows Monitoring interrupted, restore the connection and tap Resume. Interrupted time does not count toward monitored time.

If the monitor stops when using network debugging, Mingji tries the port it last used or looks for a local port again to resume the session. The monitoring card tells you when no port is found or authorization is needed.

When using wireless debugging, turning on USB debugging as well helps keep a running monitor alive if Android turns wireless debugging off when Wi-Fi disconnects. Settings › Connection › Backup connection is off by default and is only for phones whose system already provides an ADB port restricted to the phone. Mingji verifies and reuses that port and opens no new one.

**Troubleshooting:** if wireless debugging pairing or connection fails, tap “Copy pairing diagnostics” on the pairing page; exported log ZIPs also include `diagnostics/pairing.log` and `diagnostics/monitor.txt` (they contain no monitoring records). When the system refuses a management action, the page shows the reason it returned, and the full request and output are in Settings › App management › Management log and in `raw/user_actions.csv` in an export. Attach these diagnostics when reporting a problem, after removing anything you do not want to share.

## Privacy and limitations

- **Records stay on your phone.** Mingji has no accounts, does not upload monitoring records and keeps no analytics. The update check is on by default and can be turned off; it contacts the jsDelivr CDN or GitHub, so those services may see your IP address and request time. The update manifest must carry a detached signature that verifies against a public key built into the app, and a source that fails it is not trusted. The APK is downloaded only from a GitHub Release and its size, SHA-256 and signature are verified before installation.
- **Records describe activity and connections.** Mingji can show that a permission was used or an access was denied. It cannot see messages, passwords or the contents of network transfers.
- **Coverage depends on the system.** Short connections can end between samples, and actions such as direct file reads may produce no usable signal. Per-connection traffic requires Android 14 or later and system support. Mingji leaves out some activity it cannot confirm to reduce false reports.
- **The overview and ranking count differently.** The overview adds counts Android keeps by time span, which can include some time before monitoring began. The ranking counts only Mingji’s individual records. In a session longer than 30 days, the Session overview and notification summary count only the most recent 30 days that are still kept, the same span as 30 days.
- **Records are kept for 30 days.** Monitoring data older than that is removed as the window rolls; what you did to apps is kept. Exports, the overview and the ranking cover this window.
- **Monitoring uses extra battery.** The amount depends on app activity. Stop monitoring from the notification when you no longer need it.

## Build from source

Requires JDK 17 and the Android SDK.

```sh
cd code
./gradlew :app:assembleDebug
```

Monitoring categories, attention rules and protected apps are configured in the [rules directory](../../code/app/src/main/assets/rules/). See [CONTRIBUTING.md](../../CONTRIBUTING.md) for the code layout and contribution process.

## Contributing and license

Issues and pull requests are welcome. Report security issues privately as described in [SECURITY.md](../../SECURITY.md).

Mingji is licensed under the [Apache License 2.0](../../LICENSE). Third-party components and their licenses are listed in [NOTICE](../../NOTICE). Use Mingji on devices you own or are authorized to use.

## Star history

<a href="https://www.star-history.com/#libai4hao/Mingji&amp;Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=libai4hao/Mingji&amp;type=Date&amp;theme=dark" />
    <img alt="Mingji GitHub star history chart" src="https://api.star-history.com/svg?repos=libai4hao/Mingji&amp;type=Date" />
  </picture>
</a>

<div align="center">

**If Mingji helps you see what your apps are doing, give us a ⭐ on GitHub!**

</div>
