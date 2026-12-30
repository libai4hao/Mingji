# Changelog

Notable changes to Mingji, newest first. The English in-app update notes come from this file.
Chinese in-app notes are supplied when preparing the release.
Versions follow [Semantic Versioning](https://semver.org).

## [Unreleased]

- Hourly summary rebuild state (the rebuild lock, background queue and worker flag, failure cooldown and worker thread) now lives in its own `HourSummaryBuilder` instead of inside the report builder, with the same behavior. Opening the database now explicitly enables WAL (`setWriteAheadLoggingEnabled(true)`): an isolated device comparison on a 30-day database showed the platform's default TRUNCATE journal stalled foreground summary reads and writes while the background hour builder ran, while WAL kept reports flowing (see PERF-NOTES); opening still logs the actual journal mode (`PRAGMA journal_mode`) under the `MingjiStore` tag. A new opt-in benchmark (`MINGJI_BENCH=1`, 100,000 connections over 30 days) measures connection reads and reports after one new connection; its absolute read times are inflated by Robolectric's per-cell cursor access, so incremental connection caching is left unchanged until device numbers exist. A follow-up review fixed three edges of these changes: a prune that only drops cached `hour_summary` rows now still moves the data revision; `DomainNames` built from a collector is a snapshot, so extending the report's incremental DNS cache no longer mutates an index already handed out; and the dirty-hour batch's flush, discard and begin act only for the thread that owns the batch, so a late cleanup elsewhere cannot clear the owner's hours. The journal-mode probe on open logs `?` instead of failing the open. Report domain-name reads now run under their own read lock, so clearing the cache never waits for a lookup read (an entry whose read overlapped a clear is not stored), and a read restarts from scratch when the store's DNS revision moved while it was running, so a prune racing a report cannot leave it half-read.
- A trailing negative DNS answer now moves the incremental domain-name cursor past itself (it is skipped without building a `Lookup`), so later reports no longer rescan it; documentation for the explicitly enabled WAL mode in `CODE_MAP` now matches the constructor.
- The hourly prune no longer starts the next summary cold when it removed nothing: the decoded hour cache and the connection, DNS and data revisions now move only for the tables whose rows were actually deleted, and a prune that dropped nothing leaves every revision as it was. A write batch and its dirty-hour and revision marks now belong to the thread that opened it, so a write from another thread is never swallowed by a batch that may roll back. Rebuilding one hour now reads its rows and their surrounding context once and groups them by app in memory (a fixed four queries instead of four per app), and domain names are cached per window and store revision, reading only appended lookups by rowid (positive answers only in the query) and rebuilding when a prune dropped rows, the window start changes or the cache is cleared. The synthetic 30-day benchmark now includes DNS lookups, calls and connections in realistic numbers.
- Hour summary rebuilds now classify raw records outside the write transaction and publish in a short transaction only if the hour's write sequence is unchanged, so a compute that was overtaken by a new write is discarded and the hour stays dirty for the next rebuild; `hour_dirty.seq` tracks writes per hour (database v22). A failing hour rebuild on the synchronous path no longer crashes range switches: failures fall back to raw records, are noted once and share the 60-second cooldown with the background worker; report rebuilds keep the previous report on failure, and range-switch jobs are registered under their lock. Store data, daily and connection revisions are atomic and advance only after a write batch commits, and the probe no longer parses `ContentProvider@` rules as Binder interface methods.
- Switching the report range or picking a session now shows that view from stored records first and syncs in the background, with a thin progress bar appearing only when the new report takes longer than 300 ms. Rapid taps share one sync and rebuild once for the latest choice instead of queueing refreshes, and a refresh that pulled nothing new no longer rebuilds an unchanged report: a store data revision and the view already shown decide whether another build is needed. Range-switch lock and rebuild time, app-detail build time and time to the first available report are logged for measurement.
- Report rebuilds now reuse merged connection conversations by window start rather than by the full window, so live windows whose end moves forward (today, 7 and 30 days, a running session and notice summaries) hit the cache while the stored connections have not changed; a cache entry is reused for a later end only when it already covered the newest stored connection. The decoded hour cache now evicts hours outside the requested range before the hours just read, nested write batches are refused without disturbing the outer batch, and the probe selects traced binder methods by interface and method without building `interface.method` strings for every slice.
- The probe no longer rereads `/proc/<pid>/cmdline` for every unclaimed binder transaction whose server process is not a provider host: host lookups now cache the empty result instead of storing null and recomputing it, cutting detailed-profile parse allocations by about half (56 MB to 25 MB per 30-second trace in a real-device isolated build).
- Report rebuilds now reuse merged connection conversations for a window while the stored connections have not changed, and the full and summary paths both build app summaries from the same app facts and shared assembly, keeping ties in a stable order. The hour dirty-batch and the decoded hour-summary cache now live in their own file; sync pages run their transaction, dirty-hour flush and failure rollback through one store entry, so data cannot commit without its dirty hours or leave them behind on rollback.
- Full reports no longer build a summary event for every access or call: totals are accumulated directly and peaks are computed from raw records, while peak detection skips categories whose total is below their threshold before sorting. Raw fallback for hours not yet built is classified a day at a time, a failed background hour rebuild is noted in diagnostics and retried after a minute instead of on every refresh, and the store's hour transactions use the KTX transaction helper (no new lint warnings). Traffic reads keep the exact end of a finished window (only a live window is read up to its minute) and reuse up to four windows for a minute, so bytes in a fixed window's last partial minute are no longer left out.
- Reports over long windows now do less work for the same result. Access/call overlap matching and the call-confirmed permission check find their candidate records by binary search over per-app, per-category buckets (start times with the furthest end so far) instead of scanning every record of the app for each call; randomized tests compare both against the row-by-row reading. Notice-only summaries build synthetic records only for the app/category pairs the system's own slots cover, and category peaks skip categories whose total is below their threshold before sorting. When many hours need rebuilding (rules, exclusions or location providers changed), one query first marks hours with no raw rows as built, the newest hour is built at once, and the rest are built newest-first by a background worker with short gaps; until an hour is built the summary classifies it from raw records with the same context, so totals stay exact meanwhile. The decoded hour cache is bounded by total rows and events and drops the oldest hours first instead of keeping all 30 days in memory. Traffic reads are reused for a minute up to a minute-stamped end (the system buckets traffic by about two hours), and package lists per uid are memoized while both inputs are unchanged.

- The hourly summary no longer re-reads 24 hours of history for every small stretch of a report or for every hour rebuilt: the list of callers only comes from rows inside the window, and a session that began before an hour's context but still runs into it is found through a new partial index on long rows (`access_span`, database v21) and takes part in matching without being counted. A full report now gives such sessions the same context at its own window start. Rows arriving just after an hour boundary, sessions spanning two hours that end later, and a write landing while an hour is being rebuilt now mark and rebuild the right hours (writes during a rebuild keep the hour dirty; duplicate ignored calls no longer mark one), so the cached summary stays equal to a full report; the summary rule version moves to v20 and old cached hours are rebuilt once.
- Reports that need the detailed timeline are now built once instead of building a summary report and then the full report for the same window; the cards, overview curve and notification figures are worked out from that one report's records.
- A notice-only summary no longer reads DNS lookups: connections are related by address before being labeled, so only the app's destination count changes (raw addresses instead of domains) while sent-in-background counts, alerts and notice figures stay exact. Hour summary event strings are decoded in one scan without intermediate string lists, and sync pages collect their dirty hours and write them to `hour_dirty` once before committing (discarding them if the page rolls back). Decoded rows of clean hours are cached in memory per hour, so repeated summary reads of an unchanged hour do not query or decode it again; a dirty mark, replacement or reset drops the affected entries, and a prune clears the cache.

## [0.17.6] - 2026-12-25

- The earlier-days trend now marks days with no monitoring as "not monitored" and shows how long monitoring covered each earlier day, using the daily coverage table, instead of showing 0 accesses for a day without monitoring. The exported `raw/day_coverage.csv` gains `rule_version` so frozen rows worked out under different coverage formulas can be told apart (1 for existing rows, 2 for the current one), and the export's README and `summary.md` now note that this table stays device-wide when one app's records are exported.
- The probe's collectors now share one contract (`ProbeCollector`: configure, health, finish recording, dismiss and restart-needed; gaps go through `CollectorGaps` with both ends when known). `ProbeService` configures them all from one parsed config, merges their capabilities sections, stops them in order, and replaces the monitor when any collector can no longer record; the app-facing AIDL and capabilities JSON shape are unchanged.
- The home screen's overview cards, earlier-days trend, collection notice and curve, the By app and By type tabs, the attention page and each app's summary card now read the hourly summary instead of the full report. The summary read path also fills category groups, the prior-day trend and observation quality (the overview mode), with a parity test against the full report, while the detailed report is rebuilt only while a timeline, group or record page is shown; the attention page and app detail summary no longer wait for detail records, and exports still read raw records.
- The persistent notification's figures and attention alerts now read a classified hourly summary (database v19: `hour_summary`, its built-hour marker, dirty hours and a rule-version row) for complete hours inside a session; only the partial hours at either end are classified from raw records, and a session shorter than an hour stays on the raw path. Each hour stores per-app and per-category totals plus the exact events needed to rebuild peaks and the system-share rule, so the summary answers exactly as a full report does. New rows or a closed session mark their hour dirty and only that hour is rebuilt; changing the classification rules, the monitoring exclusions or the system location providers changes the cache version and rebuilds all hours. The timeline, group and record pages, the app detail record list and exports still read detail records; the unified probe collector interface remains to do.

- Call-tracing and process-start breaks are now recorded as stretches (probe protocol 42): a break the probe notices carries where it starts and where it ends (`until`), repeated failures of the same kind are merged into one row instead of one a minute, and a break that ends where it begins is not written. The database moves to version 18: `monitor_event.until_t` holds the end, and the daily coverage table gains `calls_gap_ms`, how much of the covered time call tracing was broken (breaks that carry their stretch, inside time the profile was tracing calls or per-connection bytes). The observation-quality model now treats a break with a stretch as a gap over that stretch for the sources it takes with it (call tracing breaks cover calls and per-connection bytes, process-start breaks cover process starts) and draws it as an interval in the export's `summary.md`; breaks without a stretch (`trace lost`, a failed write or stop, lost records) still add to the counts only, and rows written before this upgrade keep counting-only. The exported `raw/monitor_events.csv` gains `until` and `until_ms`, `raw/day_coverage.csv` gains `calls_gap_ms`, and the collection notices, `summary.md` and README now say a source was off or broke off. Probe protocol 42 does not accept probes from earlier builds: the probe supervisor restarts it when the APK changes; if monitoring does not resume, stop and start monitoring once.
- How well each kind of record was watched over a window now comes from one model (`ObservationQuality`): per source (access records, calls, per-connection bytes, connections, process starts) and stretch it says whether the monitor collected it, the collection profile left it out while the monitor was watching, no monitoring session covered it, or the notes name a profile this build does not know. The home collection notice, the export's `summary.md`, "What came after a change", "What changed after an update" and the daily coverage table all read it. A profile gap now counts only where the monitor was actually watching, so switching to a lighter profile after monitoring stopped no longer reads as missing data, and a comparison is marked partial when its source was left out or could not be told over watched time. Gaps whose notes give no stretch (trace and process-start breaks) are still counted, never drawn as intervals; no table or protocol change.
- The earlier-days trend now counts only the accesses monitoring itself saw: the daily totals also hold accesses the system's own history reported again, so the two are now kept apart (`system_count`, `system_background`, database v17, backfilled for existing rows) and the card shows the monitoring part. The exported `raw/daily_counts.csv` keeps all columns and says which is which.
- Observation coverage is now kept per local day for up to 180 days (database v17, `day_coverage`): how long the monitor covered each day, how much of that call tracing and per-connection bytes were on, and how many trace, process-start and lost-record gaps were noted that day. It is worked out before the hourly prune and frozen once the 30-day detail it was computed from is due to go, so a quiet day can later be told from a day without monitoring; failures are noted in the diagnostics and retried the next hour. Both export modes include `raw/day_coverage.csv` with a note in `summary.md`.
- Consecutive Perfetto trace sessions are now scheduled from each session's own start time, so the two-second overlap between them no longer erodes by the time spent draining and parsing the previous trace; a stretch left uncovered between two traces is now recorded as a break in the call records instead of looking like no app made a call.
- The persistent notification's summary and attention alerts are now built without the parts of a report they never show, and the running monitor's card keeps the open session's report for up to a minute while another range is on screen instead of rebuilding it on every refresh.
- Trace parsing skips rows that cannot be a call before decoding them, reads process names in the same pass, and reads each finished trace into one buffer reused between sessions instead of allocating a new one its size; report building streams lookups and connections, reads monitor coverage for all sessions in one query, and reuses the earlier-days trend between rebuilds unless the daily totals changed.

## [0.17.5] - 2026-12-24

- Search fields on the Apps tab, monitoring exclusions and network management now take focus and open the keyboard when any part of the field is tapped, including the search icon and the padding around the text.

## [0.17.4] - 2026-12-24

- The monitor's encrypted event segments now wrap their segment key with RSA-OAEP using MGF1-SHA-1, which is the MGF1 digest Android Keystore authorizes by default on Android 11–17. The earlier MGF1-SHA-256 request made the app fail to open every sealed event on Android 17 (`INCOMPATIBLE_MGF_DIGEST`), so new live records stopped appearing and monitoring coverage read as zero after upgrading.
- Exporting a single app's record now limits `raw/app_updates.csv` and `raw/expectations.csv` to that app, as the other raw tables and `summary.md` already are.
- The update baseline is no longer rewritten on every ten-minute package check when a package's version, update time, install time and declared permissions did not change.
- A truncated event page now carries only the wrapped keys of the encrypted segments whose events are on that page.
- After an app update, the domain note now says domains cannot be compared whenever no lookups were recorded after the update, even if there were lookups before it.

## [0.17.3] - 2026-12-24

- Monitoring now checks what this phone and the chosen collection profile let it see (probe protocol 40): the app asks the monitor for which sources listen directly and which fall back to polling, whether Perfetto and the packet data source exist, whether the socket table is readable and whether call tracing, per-connection bytes, connections and process starts are on, and adds whether domain recording is on, running or paused by Private DNS. The result is written to `monitor_event` as a `capability` snapshot when it changes, shows as a line under the monitor card (opening a panel with every source), opens once after the first successful check so an unavailable source is not read as nothing having happened, and appears as a table in the export's `summary.md`. Snapshots do not change covered time or interruptions. Probe protocol 40 does not accept probes from earlier builds: the probe supervisor restarts it when the APK changes, and if monitoring does not resume, stop and start monitoring once so the probe restarts on protocol 40.
- Changes to an app's permissions, app-op access, background limits, battery exemption and network access are now written to the management audit (`user_action`) with whether the read-back showed them in effect; no table change is needed. For each limiting change still in effect, the app's page and "What I changed" now compare the app's records before it (up to seven days) and after it as counts from every source: "not observed" is concluded only when monitoring covered at least 24 hours and half the time since the change and the baseline had enough coverage, otherwise it says coverage is too thin; a higher count is shown as higher, never as cause. The export's `summary.md` gains a "What came after a change" section. Force stop is not compared, the system's time-slot counts are not used, and changes made before this build have no audit row and show no comparison.
- An attention item of an app can be marked as expected (from the attention item's list or the app's page): it then drops out of the home attention card, its ordering, the heat map and reminders, while records, timeline, rankings, the app's page and exports keep it; the home card says how many items are marked, and the item's list shows them apart with an unmark action. It is not the monitoring whitelist and never stops recording. Marked items are exported as `raw/expectations.csv`.
- Export now offers a shareable copy next to the complete archive: domains, connection addresses, timeline destinations and the phone's own output in `raw/user_actions.csv` are removed, `app/profile.json` loses the same-signer and shared-uid package lists, and diagnostics are replaced by small state summaries without ports, paths, model or raw logs; the README says so and the file name ends in `-share`. The complete archive is unchanged and remains the default.
- After an app update, its page shows what changed for seven days: the version before and after (a downgrade is named), the permissions the new version newly declares, and what was newly observed afterwards in the records kept around the update (data categories, background behavior, domains when domain recording was on). When monitoring did not cover the stretch before the update or the app had no records there, it says the baseline is too little to compare instead of showing nothing new. Exported as `raw/app_updates.csv` and a `summary.md` section. Versions are read in one batch at most every ten minutes for third-party apps that are not excluded from monitoring; databases move to version 15 (new tables only, nothing existing is changed).
- The monitor's unread event buffer is now encrypted (probe protocol 41): the app keeps a non-exportable RSA-2048 key in Android Keystore and sends its public key to the monitor, which wraps a random AES-256 key for each buffer segment with RSA-OAEP and encrypts every event with AES-256-GCM; sequence numbers stay in plain text so paging and gap detection keep working, and an event whose key cannot be unwrapped or that fails to decrypt is counted as lost without blocking the rest of the page. Switching or supplying a key always starts a new segment instead of extending an encrypted tail with plaintext. A shell-identity program that only reads the directory sees ciphertext; one that edits the monitor's `config.json` can still force later buffering back to plaintext, alter or delete ciphertext, so encryption protects confidentiality at rest only. Probe protocol 41 does not accept probes from earlier builds: the probe supervisor restarts it when the APK changes (verified on 2026-12-24 upgrading from a running 0.17.2 to this build), and if monitoring does not resume, stop and start monitoring once.
- Access counts are now also kept as a long-term daily summary (database v16, `daily_agg`: per local day, app and category, released accesses, denials and accesses while the app was not in use), kept for 180 days beyond the 30-day detail window and backfilled from existing records on upgrade. The home screen shows a "Earlier" trend card after the attention card (last five days plus how many earlier days are kept), and both export modes include `raw/daily_counts.csv` with a note in `summary.md`. It holds no times, individual records or evidence levels.
- Update manifests (`release.json`) are now signed with a separate ECDSA P-256 key: every manifest source, GitHub included, must supply a matching `release.json.sig` whose key id is one of the public keys built into the app, and a source with a missing or invalid signature is skipped instead of trusted unsigned. This lets a mirror listing an `https` manifest carry it safely when GitHub is unreachable, with GitHub as fallback. Installation still checks the package's size, SHA-256, package name and signer as before. The signature stops tampering, not replay of an older valid manifest. Builds before this version still read only the unsigned GitHub manifest.

## [0.17.2] - 2026-12-23

- Binder calls the kernel trace buffer dropped are now noted as a calls gap, so a quiet stretch is not read as no app having called anything. Losses are the per-CPU difference between the latest END snapshot and the first START snapshot, since the kernel counters are cumulative.
- Domain recording runs its TCP retransmission timer only while a DNS-over-TCP connection is open, and rebuilds its tunnel right after a failed reader's wait ends instead of waiting for the next periodic check.
- The monitor writes events to its spool with one write per event and without serializing each event twice, and an app that is not running is looked up again only after a short pause.
- Starting monitoring rebuilds the report once after the first sync, and the running clock on the monitor card redraws only its own text.

- Rebuilding the report while the app is on screen now waits at least fifteen seconds and nineteen times the last rebuild's cost, so a long range no longer spends about a fifth of the time rebuilding.
- The persistent notification's background update now pulls only the monitor's own records (no dumpsys of the system access history while another app is in use) and rebuilds its report only when new records came in or the app rebuilt it meanwhile.
- Screen state is now followed through display callbacks, with a poll every 30 seconds behind them; a change a callback missed is recorded and polling falls back to every second.
- Settings › Monitoring now offers a collection profile: Full (default, unchanged), Standard (no per-connection bytes, connection table every 10 seconds) or Power saver (no call tracing and no per-connection bytes, connection table every 30 seconds). The monitor and export state which kinds of data the profile in effect did not collect.
- Stopping or restarting monitoring can no longer leave the probe's binder held for the whole stop, and a Perfetto session that will not drain is killed together with the next session it started; quitting waits a bounded time for both, and a Perfetto session that ends with an error is still reported as an incomplete trace.
- The update manifest is now read only from this repository's own release; a mirror supplies the package alone, since a manifest decides which package is downloaded and which digest is checked. The shipped mirror list therefore names no manifest, and a mirror entry that names no package is refused.
- Reading an app's APK listing now rejects the whole listing when a name or size entry cannot be read, instead of shortening it and shifting the index a later open relies on; backup identities are compared by their real UTF-8 byte length, and a new backup that cannot be read keeps the previous backup together with the identity it was committed under.
- Pairing checks that the peer's info carries an RSA key of the expected type and not an empty one, rather than accepting any body of the right length.
- A throw in the DNS tunnel's TCP timeout tick no longer cancels that periodic task for the rest of the session.
- A malformed or out-of-order event from the monitor is reported and rolled back on its own while later events on the page still sync, instead of stalling every later sync; a note that is already recorded no longer makes the whole sync fail, and a note is counted only when it was actually written.
- A user action or package event the database did not write now raises instead of being taken for saved; the background paths that record them catch the failure and report it instead of crashing the app.
- An event page that reports more rows without advancing its cursor (for example, only malformed entries) is now reported and retried on a later sync instead of looping forever.

## [0.17.1] - 2026-12-22

- Management answers whose reply was lost now read the monitor's numeric `packageState` `enabled` value and treat a missing field as unverified instead of never matching a boolean. The root read-back also reads `enabled` as a number and checks only the fields the action needs, so removing a preinstalled app as root no longer reports unverified when the uninstalled package has no enabled state.
- Automatic refreeze now skips an app whose latest unfreeze attempt ended unconfirmed after the last freeze, and every automatic refreeze attempt is written to the management audit with its result and identity; the new `user_action.auto` column (database v14) keeps automatic attempts in the management log and export while leaving them out of the user timeline.
- The app's root management path refuses the probe's never-change core package list and falls back to the shell path, which refuses those packages as well.
- The probe now offers its binder again even when it still holds an attachment when the app writes a reoffer file, so a greeting that arrived after the app's three-second wait no longer leaves both sides waiting on each other.
- Restoring a backup now treats an explicitly failed `pm install-commit` with the package absent as not applied instead of unverified; timeouts and silent results stay unverified.
- Paging a large event-buffer segment continues from the previous page's sequence and byte offset instead of parsing the segment from its start for every page.
- A stopped process-start event-log reader now writes a `proc` gap note (at most once a minute) that the app shows as “Some process starts were missed this session; monitoring time is unaffected”; the planned APK handover stops the reader before exiting so no false gap is noted, and the health line shows real interruptions ahead of gap notes.
- A temporary Android Keystore failure no longer replaces the local ADB key. Only a sealed value that fails authentication or is malformed (or whose wrapping key is gone for good) counts as an invalid key; Keystore errors while opening the key, and any failure while sealing a valid key during the legacy migration, are reported as the key being unavailable and leave the stored file untouched, even when the caller allows replacing an invalid key. Reading the sealed value never creates a Keystore key, and a sealed header must carry the 12-byte GCM nonce the writer produces.
- A DNS VPN reader exit is now counted no matter which path notices it first. The reader's posted report and `chooseLocked()`'s own detection of a dead reader share one accounting function under the lifecycle lock, so a periodic check that wins the race no longer advances the generation before the report arrives and skips the rapid-exit streak (which could otherwise keep rebuilding the tunnel forever). Closing a tunnel that lived past the five-second rapid window also clears the streak, so a healthy run followed by a normal switch no longer leaves an old count behind, and closing while already paused is a no-op.
- The final domain-lookup flush when the DNS VPN service shuts down is handed to the flusher thread (with a one-off thread fallback) instead of running on the main thread while holding the lifecycle lock, so a busy database can no longer stall service callbacks or block the main thread during stop.
- Domain recording now leaves a dismissible “Domain recording stopped” notification when repeated tunnel failures end the service, so a stopped session is visible while the app is in the background; starting or stopping recording clears it, and a failed tunnel setup takes the same failure path. Observations that arrive after shutdown are dropped instead of being queued, and rebuilding after an unexpected reader exit waits one recheck interval, which network callbacks and the one-second refresh both respect.
- Putting a refused batch back on a full domain queue is now merged and trimmed in one pass to the newest 4,096 entries instead of scanning the queue once per key, and every trimmed entry is counted as a requeue drop.
- A downgrade that sets a newer database aside now remembers the kept file (`mingji.db.kept-vN`) and, after the record opens, tells the user once that the older record is still saved rather than lost. Settings now offers an explicit “Reset local ADB key” action, with a confirmation, that deletes the local ADB key, forgets the pairing and ends the current ADB connection, so a key that can no longer be decrypted no longer requires clearing app data.

## [0.17.0] - 2026-12-22

- Domain recording's pending queue now keeps its 4,096-entry limit on every path: normal observations and a refused batch being put back share one bounded insert, existing names are merged before any capacity check, and a full queue evicts the entry with the oldest observation rather than the first key inserted. Drops are counted separately for new observations and for requeued batches, the later answer decides a merged row's rcode even across a requeue, and the old cross-lock read of the drop counter is gone.
- A DNS VPN reader that exits unexpectedly (EOF or a read failure) is now noticed instead of leaving the UI saying recording is running with no thread reading the tunnel: the reader reports its exit with the tunnel's generation, and the lifecycle lock closes the old TUN, updates the running state and rebuilds according to the current network policy. Stale exits from a deliberately closed or replaced tunnel are ignored, rebuilds are rate-limited to one per second, and three quick exits in a row mark the service failed instead of looping forever. `chooseLocked()` also treats a non-alive reader as no tunnel.
- Domain recording counters now separate DNS queries rejected past the 64 in-flight limit (UDP and TCP), DNS forwarding timeouts, recorder drops from new observations and refused batches, database write failures, and unexpected TUN reader exits; the problem report's diagnostics include them under `--- domains`.
- Probe handshake is now a one-time token callback (probe protocol 39): the app hands each offered binder a fresh token in a one-way `attach`, and adopts it only when the token is greeted with `TOKEN_HELLO` from the shell UID, which the kernel records. The HMAC challenge and its stored launch/active tokens are gone. Handshakes run through `goAsync()` on a worker without a blocking call into an unverified binder (waiting at most 3 s for the greeting), and an adopted monitor is kept until `linkToDeath` fires. A fake binder offered by an app that only holds `DUMP` can neither be adopted nor block the main thread; an app able to call as the shell (an authorised Shizuku client) is as trusted as the monitor, as documented in SECURITY. Probe protocol 39 does not accept probes from earlier builds: after updating from 0.16.2 or earlier, stop and start monitoring once if it was already running so the probe restarts on protocol 39.
- Stabilized `MonitorFlowTest.liveRefreshDefersItsRebuildWhileScrollingAndRefreshCatchesUpAfter`: its first `refreshLive()` call now retries inside the wait loop, matching the neighbouring live-refresh test, so a refresh that overlaps the service-transition sync lock no longer causes an intermittent CI timeout.
- Domain recording now rechecks the current non-VPN networks once per second in addition to network callbacks, and `refreshNow()` refreshes all current networks rather than only previously tracked entries. On-device testing found that after a default-network handover in the background (Wi-Fi off to cleartext mobile) a delayed or dropped callback could leave the service paused until the app returned to the foreground; after the change, repeated background Wi-Fi/mobile switches resumed or paused automatically. `docs/COMPATIBILITY.md` records the new default-network/conflict checks and the cold-start paused-notification re-test, and `docs/SIGNING.md` records the measured `apksigner` output and Android 17 archive signing-history semantics for a v3 lineage test APK.
- The December 2026 audit-fix plan under `docs/superpowers/plans/` is now marked as a historical snapshot: its file line numbers and test filenames have drifted (for example `LogExportWriteTest.kt` is now split into `LogExportAtomicTest.kt` and `LogExportSummaryTest.kt`), and current architecture and test counts remain authoritative in `docs/CODE_MAP.md` and `docs/PRD.md`.
- Security, architecture, ADR 0003 and code-map notes now describe the active-token fallback accurately: a binder may prove itself with the current launch token or the last accepted token of a still-running monitor, and the task map points lifecycle changes at `MonitorSessionFlow`/`MonitorLifecycle`/`MonitorNoticeFlow`.
- The remaining suspend-side `runCatching` sites no longer swallow cancellation: the background notice follower rethrows `CancellationException` so the job ends instead of logging a failed update and looping, and the stop-monitor task rethrows it instead of settling the stop under a cancelled scope. A unit test covers the notice follower ending on cancellation.
- The monitor launch callback is released exactly once: a start claims the broadcast release and passes an idempotent wrapper into the start path and its `finally`, and a held-broadcast resume shares one atomic release between its wait and the async start. Previously a successful start called the callback twice.
- The probe binder challenge now keeps the last accepted token active alongside the newest launch token (`ProbeTokens`): if a launch command is generated but the monitor never starts, a still-running monitor answering with its previous token stays accepted instead of being rejected until the next successful launch, and once the new monitor answers the old token is dropped.
- Report construction and notification presentation moved out of `MonitorController` into `MonitorReportFlow` (report builder and location-provider facts, range rebuild and screen state, session-change display, notice/summary/export reports) and `MonitorNoticeFlow` (persistent notice, summary and alert switches, background notice updates, interruption notices and alert de-duplication). The controller keeps sync, sessions, management and diagnostics and now delegates report and notice behaviour, dropping to about 1,200 lines; notice preference keys are shared as package-level constants.
- CI now runs detekt's `SwallowedException` and `TooGenericExceptionCaught` rules over app and core main sources through a `detekt` Gradle task backed by the detekt CLI (1.23.8). Existing catches are frozen in `code/config/detekt-baseline.xml` (26 signatures); new swallowed or overly generic catches fail the build, with the baseline and suppression rules documented in `docs/LINT_BASELINE.md`.
- `MonitorController` now keeps its shared sync state in `MonitorSyncState` (the pull/rebuild lock, pruning and rebuild timings, pending live flag and scrolling timelines) and its lifecycle state in `MonitorLifecycle` (busy/awaiting/problem flows, the network ADB endpoint check and retry jobs, and the notice runtime state with its background update job). Start, resume, network endpoint check, stop and end-anyway orchestration moved to `MonitorSessionFlow`; the controller keeps session/report bookkeeping and delegates those actions. The session constants and state objects now hold what was scattered across the controller.
- The local ADB private key is now stored sealed: an AES-256-GCM key held by Android Keystore wraps the PKCS#8 key in the app-private `adb_key` file instead of leaving it as plaintext PEM. An existing plaintext key is migrated in place on first load with the same ADB identity (a failed seal leaves the old file untouched), and a file sealed by another Keystore or tampered with is rejected and kept unless the caller allows replacing it.
- Best-effort cleanup and notices now share one `ignoringFailure` helper in a new `:core:util` module instead of three per-module copies.
- `docs/SIGNING.md` now records a code-level signing-rotation evaluation: which paths already handle v3 lineage (backup/restore, app profile), what must change before rotating (in-app update check, `apksigner` verification, release trust anchor), and why rotation stays unimplemented for now.
- The app now proves an offered monitor binder before attaching to it (probe protocol 38): each launch command carries a fresh random token in the shell-only `config.json`, and `ProbeClient` asks the binder for `HMAC-SHA256(token, nonce)` via the new `challenge(nonce)` call before `attach`. Holding the `DUMP` permission (which `adb` can grant to other apps) is no longer enough to impersonate the monitor or receive management requests.
- The monitor survives changed maker output instead of crash-looping: the uid-importance callback now catches its exceptions (and skip counts are recorded), AppOps history parse failures are counted under `parseFailures` in `diagnostics()`, and the supervisor backs off 5 s → 30 s → 300 s after rapid exits (reset after a minute of running). The AppOps dump read asks for a larger 16M-character output cap while ordinary commands keep the 8M default.
- Exporting logs now reports a missing output stream as an I/O failure instead of a null assertion, and a cancelled pairing-port close is no longer mistaken for “not closed”.
- `check_repository.py` now checks the test totals quoted in `CODE_MAP.md` and `PRD.md` against the `@Test` count. Architecture, ADR, security and compatibility docs were aligned with the management capabilities and the binder challenge; measured report timings moved to `docs/PERF-NOTES.md`.
- A failed system AppOps history read is now reported as a failure instead of an empty history: `DiscreteHistory` pages carry an explicit status (`ok`, `unsupported`, `failed`, `incomplete`) and `MingjiSync` keeps the read time on a failure or an incomplete read so it retries within the minute, records the failure for diagnostics, and stops asking a device that reports the history capability as unsupported (probe protocol 37). A device that really has no history still reads as an empty success.
- Management actions now time only the wait for the management lock: once acquired, backup, the system call, read-back and audit run to the end, so a slow change that took effect is recorded once as done rather than cut off into a second BUSY entry; a wait that times out still records BUSY without touching the device.
- Domain recording now uses Android's active default network for the DNS upstream and Private DNS policy and follows default-network switches directly. Only when the system gives no default network does the validated/Wi-Fi order apply as before, and when the usable networks disagree on Private DNS (one requires encryption while another allows cleartext) recording pauses instead of picking one of them.
- An older build never rebuilds a newer database in place: `onDowngrade` no longer drops any table; the newer file is moved aside (`mingji.db.kept-v<version>`) under a process-wide lock with a move journal whose unfinished move is completed on the next start. When the newer record cannot be set aside safely, Mingji stops before building the controller and the screen explains that the local record cannot be opened, leaving the file unchanged.
- The domain-recording notification remembers its message only after the notification update succeeded, so a failed update is retried on the next state check instead of being skipped as unchanged.
- The schema contract check ignores SQL built at run time (`DROP TABLE \`$table\``), so removing a table loop that is not a schema definition no longer demands a database version bump.
- Starting domain recording while Android Private DNS already requires encryption (or before a network with DNS servers is ready) now opens the foreground notification directly in the paused “Domain recording paused” state: `DomainVpnService` reads the current non-VPN network state before posting the notification and selects its initial state with the same policy function, so no running-title notification is posted first for a paused session.
- Follow-up to the Private DNS fail-closed change: `DomainVpnService.refresh()` now re-reads each tracked network's capabilities and LinkProperties from the system in place (without restarting the foreground service or flashing the running notification while paused) when the app returns or monitoring exclusions change, so the documented safety net for delayed callbacks is real. While paused, the domain-recording notification uses a “Domain recording paused” title; the notification-state and settings-note selections are pure functions with unit tests; SECURITY, ARCHITECTURE, PRD, COMPATIBILITY, CODE_MAP and every README language now use the same conditional DNS wording, and the real Wi-Fi name is removed from the recorded walkthrough.
- Domain recording now follows Android's Private DNS policy instead of bypassing it: when the selected network reports Private DNS active (including Automatic mode that has activated) or a strict provider is configured, Mingji removes its DNS-only VPN and lets Android resolve names rather than forwarding those queries in cleartext; recording resumes automatically once the selected network no longer requires encrypted DNS. Sends, retries and TCP writes re-check the policy so a change is never followed by a new cleartext query on the old upstream, and a preferred network that requires encryption is not bypassed through another network. The foreground notification and the settings card show the paused or waiting-for-network state while the stop action keeps working. The behavior is recorded in ADR 0007 and the READMEs, PRD, SECURITY, ARCHITECTURE and COMPATIBILITY.
- Management actions now derive `keepData` from the action in one place: only removing a preinstalled app for this user keeps data, while uninstalling a user app or removing for all users records and shows cleared data. The management log also derives the label from the action, so rows written before this fix no longer show “keep data” for an uninstall.
- The confirmation for removing a preinstalled app for this user now shows “App data is kept” and “Can be restored from Apps › Uninstalled” in its impact card, matching the dialog body and what the phone does.
- Kotlin 2.5 compiler warnings are cleaned up across all three modules (debug, unit-test and release compiles report none): best-effort cleanup and notices go through an `ignoringFailure` helper instead of discarding `runCatching` results, the app search field uses the state-based `BasicTextField`, and the remaining redundant safe calls and deprecated calls were fixed.
- The management-action flow (whether an action is offered, backing up before an uninstall, running the change through the monitor, reading the package state back after a lost answer and auditing every attempt) moved out of `MonitorController` into `MonitorManageFlow`; the flow tests now also cover a missing monitor and an action the app does not offer.
- Build tooling moved to AGP 9.5.3 (built-in Kotlin, the `kotlin-android` plugin is gone), Gradle 9.9.4, Kotlin 2.5.0, `compileSdk` 37.2 with build-tools 37.0.0, and the newest AndroidX libraries (Compose BOM 2026.12.00, core-ktx 1.20.0, lifecycle 2.11.1, coroutines 1.11.0). `targetSdk` stays at 36 (Android 16), so runtime behaviour is unchanged until an Android 17 walkthrough; edge-to-edge, predictive back, no orientation locks and 16 KB page aligned native libraries already cover the Android 16 behaviour changes, whose device walkthrough is still pending. CI and the release workflow install the matching SDK packages, and the release workflow signs with build-tools 37.0.0.
- The local record is now reached through `MingjiStorage` (implemented by `MingjiStore`), and the monitor controller reads its live handle through an injectable probe state. Flow tests drive refresh, sync, session start and stop, live rebuilds and a management action with a scriptable fake monitor and an in-memory fake storage.
- Tests now run on Robolectric 4.18.1 (the SDK 34 runtime jar is unchanged), and the lint baseline no longer reports a newer Robolectric version.
- The package-management answer rules (keeping reply output, reading the state back after a lost answer, verifying the root path's own command) moved out of `MonitorController` into `ManageAnswers` with their own tests.
- The package-list cache moved out of `MonitorController` into `ShellCatalogCache`.
- Publishing a release now also checks that the new manifest keeps the same package name and signing certificate as the published `docs/release.json`, and prereleases are kept off the jsDelivr mirror.
- The Chinese README now says updates download from the jsDelivr mirror first and fall back to GitHub Releases, matching the app and PRD.

- When an older build opens a database written by a newer one, the newer database file is now renamed aside (`mingji.db.kept-v<version>`) instead of being dropped, so monitoring records and the management audit stay in that file while the older build still starts with an empty history.

- App management now reads the package state back when the shell command's own answer is unclear (it timed out, or exited 0 with failure-looking text), so restore, unsuspend and remove report what the state shows — unconfirmed when the change took effect without a clean answer, not applied when it did not — instead of a plain failure, and the management log records the same.

- The About page, the READMEs and the release-page note now say that uninstalling also removes the install-file backups of apps deleted from Mingji, and that any backup worth keeping should be restored under Apps › Uninstalled first.

- Update checks now refuse a manifest body over 256 KB, and a manifest older than the one already cached no longer replaces it, so a release already found is not dropped by a stale copy.

- Exporting logs now builds the ZIP in a scratch file first, so an export that fails while recording is not written to the chosen file at all.

- Update checks now read every configured source, pick the newest release among them and share one time budget across the sources, and a downloaded package must match the manifest's size and SHA-256 and pass the signature check before it reaches the installer.

- App backups now record the identity of the APKs they were made from, so a backup whose bytes no longer match shows as changed instead of being reported as unverified-then-installable, and deleting a backup also removes one whose metadata no longer matches its identity and which the list therefore hides.

- A record opened from a merged run no longer lists the run that contains it under related records.

- The record detail page now lists other records of the same app within 30 seconds (up to 8, newest first, each opens its own record) so a process start, the reads that followed and a connection can be read together, and states the observation limits of network records (connection-table interval, per-connection traffic version requirement, encrypted DNS bypass). The app detail network section carries the same limits note.

- The interrupted-monitoring card for Wireless debugging now names the usual causes (Wi‑Fi disconnected or switched, Wireless debugging turned off, or the debugging service stopped) and offers one-tap entries to Wireless debugging and, when USB debugging is off, USB debugging. The stop-in-progress message says the wait is at most 30 seconds, and the attention detail page explains that tapping an app leads to its restriction, permission, network, disable and uninstall actions.

- Release verification now reads both the older `Signer #1` certificate lines and the scheme-qualified `V2 Signer:` / `V3.0 Signer:` lines printed by build-tools 37 `apksigner`, so the 0.17.0 release workflow signs and verifies its APK with the new tools.

## [0.16.2] - 2026-12-17

- Update downloads now try the jsDelivr-hosted `mingji.apk` mirror first and fall back to the GitHub Release asset; a connection that drops keeps the bytes already received so the next attempt resumes with an HTTP `Range` request, and the file still has to match the manifest's size, SHA-256, package name, version code and signing key before reaching the installer. The installer intent also carries the read grant in `ClipData` for OEM installers that hand the file to a second stage.

- The retired Lanzou page is removed from the READMEs and download pages, replaced by the jsDelivr mirror page; release CI refreshes the stable `release-assets` mirror branch and purges its jsDelivr cache on every release.

## [0.16.1] - 2026-12-17

- The launcher icon is redrawn for Mingji: a blue lens and activity trace with an amber attention dot on deep navy, split into adaptive foreground/background layers with a matching monochrome themed-icon layer and a matching README icon.

- The idle monitoring card carries a one-line battery note, and the remaining README translations now carry the language-support note and troubleshooting pointers.

- The About page now shows the version and explains this build's identity — a personal fork of ybblab/Jiumi with package name `com.libai4hao.mingji` and a self-signed certificate — and reminds you to export records under Settings › Logs › Export logs before switching builds or uninstalling, since neither installs over the other and uninstalling clears local data. The whole-phone removal confirmation gains an error-toned warning icon and title, the domain recording description notes that named Private DNS and in-app encrypted DNS may bypass recording, and the README adds troubleshooting pointers to pairing/monitor diagnostics and the management log. CONTRIBUTING lists the rule files and notes that rules are not user-customizable (ADR 0004).

## [0.16.0] - 2026-12-17

- The project is renamed from Jiumi to Mingji (明迹): the app name, Android package `com.libai4hao.mingji`, class and file names, release asset names (`mingji-<version>.apk`), update mirror addresses and documentation all follow the new name, and the probe protocol version rises to 36 for the renamed AIDL package. Because the package name changes, Mingji installs alongside Jiumi rather than over it: export your records from the old build before switching.

- Robolectric's Android runtime jar is now resolved through Gradle and Robolectric runs offline, so a transient failure downloading it from Maven no longer fails the unit-test job in CI.

- Stopping monitoring no longer loses the current Perfetto trace or reports “some records could not be saved” when the 30-second trace session has not finished yet: the session is asked to end and write its trace at once instead of waiting 15 seconds and then killing it, which used to drop up to the last 30 seconds of system-call and packet records whenever monitoring was stopped early in a session.

- Every management action is now kept in an audit log, including failures and attempts that never ran. Each row records when, what was asked for and what actually took effect, how it ended, whether shell or root ran it, whether it touched this user or the whole phone, the options chosen (keep data, roll back updates) and the phone's own output or refusal; the log survives the 30-day monitoring window, is shown under Settings › App management › Management log in pages of 50, and is exported as raw/user_actions.csv.

- CI now runs `lintRelease`, the task the lint baseline is measured with, instead of `lintDebug`, and the unverified-device paths in the compatibility page are checklists that record what was tried on which phone. No app behaviour changes.

- Repeated reads of the app list and usage records are folded under “Other routine reads” in Needs attention: they no longer crowd out sensitive reads on the first screen, do not colour the attention heatmap and do not post alerts.

- “Uninstall for all users…” now appears only when both Allow uninstalling preinstalled apps and Expert mode are on, and management action confirmations show an impact card (scope, data, recovery and how far it has been verified), so an irreversible whole-phone removal is no longer next to current-user actions. Discarding the backup of an uninstalled app explains that it clears only the backup and leaves the app itself untouched.

- First setup shows a short preparation checklist (about 3–5 minutes, Wi-Fi, notifications, where the pairing code appears, and what to do after a restart), and the running monitor card shows a health line for heartbeat gaps or interruptions.

- GitHub release notes now always append the current manual download link and the signing/export warning, the README links Lanzou directly instead of pointing at a JSON file, and ADR 0005/0006 record the management and update-distribution decisions.

- The download page a fresh install offers is the releases page instead of a package link: a build cannot know the address of the package it will become, and a link written in at build time is already one version old by the time anyone reads it.

- Changing an app while monitoring is not running now says so and changes nothing: the page tells the user to start monitoring on the Monitor tab first, instead of claiming the monitor is starting and then blaming Wireless debugging.

## [0.15.9] - 2026-12-15

- The address behind a by-hand download now comes from the published release notes rather than from the installed build: a share link belongs to the one file it was uploaded with, so the only current address is the one the manifest was published with. A new package no longer needs a new version before the app can point at it.

- Publishing copies `docs/download-pages.json` into the manifest, and `sync-pages` writes the same list into the copy committed under `docs/`, so uploading a package and editing one file is the whole job.

- About and the update sheet take those pages once a check succeeds, so a link that changed after the build appears without waiting for the next version.

## [0.15.8] - 2026-12-15

- Checking for updates no longer takes half a minute and then fails on a network where github.com answers but its file host does not: the release notes are read from a static copy of the same file first, and the waits are shorter, so a source that does not answer is left quickly instead of being waited on.

- The About page now lists a place where the update can be fetched by hand, and the update sheet offers the same link: a file host only a browser can download from is offered as a page to open rather than claimed as a mirror the app can fetch, which is what Lanzou is, since its share page runs a script before it answers. Which pages are offered, and in which order an update is looked for, comes from a configuration file, so another host is added without touching the code.

## [0.15.7] - 2026-12-15

- A long range no longer has to fit in memory at once: the report asks which apps the window holds and builds one app's records at a time, adding the totals up as it goes. Thirty days cost about 70 MB instead of about 130, and the build takes about 150 ms longer. What the report counts is unchanged.

- The report for a long range is built faster: whether the system's own note for a piece of data stood beside a traced call is now found by time instead of by reading every note of that app for each call. Over thirty days the build went from about two seconds to about one and a half. What the report counts is unchanged.

- The exported diagnostics now carry two timings: how long the app's own controller took to build, and how long the report on screen took, with the open session's own report timed apart. A screen that feels slow can then be read as the cost of the report instead of guessed at.

- Replacing the app's APK, or the supervisor bringing a crashed monitor back, no longer reads as an interruption in the session: a start is held to the same silence a late heartbeat gets, so one within seven and a half minutes of the previous note continues the stretch instead of breaking it. A start after a longer silence still counts.
- The monitor now checks the package name it is started with before it uses it: a name that is not a package name is refused where it is launched and again where it arrives, so a name carrying a slash or a pair of dots can no longer decide where the monitor writes its records.
- A change whose answer from the monitor was lost is now read back from the system for every action, not only for freezing, enabling and uninstalling: a state that could not be read, and one that already stands as asked, are reported as unconfirmed instead of failed; a package left exactly as it was is reported as failed, and one the phone put into another state as not applied. Taking a preinstalled app off the whole phone is the action this mattered for most, since that step cannot be undone.
- Started through root, or through Shizuku started with root, the monitor is restarted after a crash again when developer options are off; before, the first crash ended the monitoring for good.
- A change no longer waits for good behind another one that holds the management lock while its monitor has stopped answering: it gives up after two minutes and says that an earlier change has not finished, rather than reading as a monitor that could not be reached, and stopping the session waits no longer than its own thirty seconds for that lock.
- A night of sleep no longer counts as an interruption or comes off the monitored time: the monitor's heartbeat is now due by the wall clock, and a heartbeat written after the device slept says so, so the app takes the gap for sleep rather than for a monitor that was gone.
- A session that has run longer than the records are kept now shows its overview and notification summary from the oldest day still kept. Before, it drew the first 31 days, which had been deleted, so the Session view read as empty and as zero accesses while the app list, the ranking and the export showed the same days.
- The persistent notification is shown again when monitoring is resumed while the app is in the background: where the system refuses a foreground service, the notice is posted as a plain one, which keeps the stop button, and the summary and the attention alerts keep updating. It becomes a foreground service again the next time the app is opened.
- Pairing and connecting now ask the system who holds the port on the other end of the connection, and refuse it when that is another app on the phone rather than the system's debugging service: an app that answered first can no longer receive the pairing code or stand in for the debugging port. Where the system cannot tell the connection is not refused and the answer it got is written to the pairing log: that covers usage access not granted yet, and a port on this phone, which Android 17 answers nothing for — measured against a listener of a known app, so the refusal is best-effort rather than a guarantee. Settings now shows whether that access is granted and opens the page that grants it.
- A tracing session that could not be recorded now leaves a note in the record instead of only a log line: the note names the step that failed, and the session list counts those breaks beside the incomplete-trace mark, so a stretch without call records no longer reads as an ordinary one.
- Changing an app no longer starts the monitor as a side effect. With no monitor running it reports that the monitor is needed, instead of opening a session, showing the persistent notice and possibly turning Wireless debugging back on.
- Turning off every controllable permission at once now asks for confirmation first.
- Domain recording now stops when its switch is off, also when the request arrives before the VPN is up or the service is restarted by the system.
- Events whose app could not be resolved are no longer hidden by an exclusion for some other app, and a gap in the event buffer is no longer reported as lost events unless the record was last read from the same buffer: a note says the buffer changed instead.
- Stopping the monitor now always finishes within thirty seconds, and the tracing part of it ends within the first twenty: a stop no longer waits on a session that will not end by itself. A monitor whose trace can no longer be recorded is restarted instead of staying alive without recording. A stop that lands early in a tracing session may report the trace incomplete more often than before.
- A session whose monitor was lost is picked up again as soon as the app's process starts, rather than when the app is next opened or a tile or a notification asks for it — where the chosen way can start the monitor without asking anyone. After a restart that is not the case yet, since the phone turns Wireless debugging off and Mingji does not turn it back on by itself; the session then says it is interrupted instead of reading as running.
- Taking a preinstalled app off the whole phone no longer passes for done when the phone's installer interface cannot be reached: that fallback removes the app for the current user only, and now says so — under the app's actions, in what I changed, and in what the uninstalled list offers back. The shared package and the factory copy are still there, so Restore stays available instead of the page claiming only a system update brings the app back.
- Waiting for the management lock no longer risks holding it after the wait gives up: the wait now releases whatever it took, so one change that timed out after two minutes is not followed by every later change timing out as well.

## [0.15.6] - 2026-12-14

- The running card's app count now includes an app the system alone counted, so it agrees with the "accesses" figure beside it instead of reading "0 apps, 1 access".
- Lookups are no longer lost when the database refuses to take them: a batch the store could not write is kept, merged with what was recorded meanwhile, and written on a later try, and a store that keeps failing is retried at growing intervals instead of on every flush.
- A preinstalled app can now be taken off the whole phone, every user and work profile alike, from a link under its actions instead of only for this user; the confirmation says that the copy Mingji keeps covers this user alone and cannot bring it back, and asks for the package name. Where the app carries an update, the same confirmation offers removing that update for every user first, which puts the app back on its factory version and clears its data. The change goes through the framework's installer, each step read back rather than trusted: a rollback that happened without the removal is reported as exactly that, and a refusal the phone maker wrote into its system log is shown as the phone blocking the change (probe protocol 35).

## [0.15.5] - 2026-12-14

- The app no longer crashes on launch: its collectors used to start inside the constructor, before the session book and the other state they read had been built, so a fast first emission read a session book that did not exist yet. They now start once every property exists. Nothing else changes.

## [0.15.4] - 2026-12-14

- An app op the phone lets us read but will not let us change is shown as that, not as a switch; a change the phone refused now says it did not take effect.
- When the phone refuses to disable or uninstall an app, the sentence its maker wrote into the system log is quoted with the failure. Only ColorOS's two known refusals count, matched by the system server's pid and the attempt's time window; their absence is reported as no evidence, never as protection.
- One app's limits now sit in one place: its network, its background work, and whether it may wake, notify and draw over other apps, each read back from the system, with what Mingji set able to be put back and what was set elsewhere shown as such.
- The copy kept before an app is uninstalled now comes through the monitor: it names the installation's APKs and their sizes, and streams each one over a pipe, so the app never reads another app's file paths and a package replaced mid-copy is refused instead of archived.
- The attempt at opening the ADB shell — which listener to try in which order, the key offered, the health and identity checks on the shell it opened, and the loopback port it reports — now lives in a file of its own with its own generation, apart from the pairing state machine. Behaviour is unchanged.

## [0.15.2] - 2026-12-14

- The start-up and notification decisions, and the app page, the overview and the settings list, are kept in files of their own, covered by tests where they are pure. Behaviour is unchanged.
- The watch for freezes that lapsed, and the decision whether a resume trigger may start the monitor, are kept in files of their own with their own tests; the watch now also holds its own pace and writes its own records. Behaviour is unchanged.
- The compatibility page now says what is known, and what is not, about a window whose AppOps history the system has cleared: there is no way to clear it from the app, so that path is recorded rather than claimed as verified.
- When a session opens and ends is now decided in one place, which also counts both: a report begun before the change is still dropped. Behaviour is unchanged.
- The search for the system's pairing dialog now keeps its own discovery, its rescan and its generation apart from the pairing flow, with the search's own rules under test. Behaviour is unchanged.
- Whether the phone trusts our key, and the connect port remembered with it, is now kept in one place with its own tests; the advertisement watched during pairing has its own watch that stops when the service or the window goes away. Behaviour is unchanged.
- Which local port a previous boot opened, and whether a verified one may be reused, is now read in one place, with the boot-scoping rule under test. Behaviour is unchanged.
- The compatibility page now records the pairing paths this phone walked through — input from the notification, a code with no dialog, cancelling, and toggling wireless debugging — and states which paths remain unverified.

## [0.15.1] - 2026-12-13

- Stopping monitoring no longer fails when a perfetto trace will not drain: the stuck trace is killed, the stop completes, and what was recorded is kept and reported as incomplete.
- A connection over the local ADB port that needs the system's USB debugging approval now waits long enough for a person to tap Allow; before, the prompt had ten seconds, and a slow answer failed the attempt and was reported as an unreachable endpoint.
- The export's own description of how firmly each part stands is now also shown in the app: every timeline row, the record's own page, the system counts and the network activity on an app's page, and the ranked counts each carry the word they stand on.

## [0.15.0] - 2026-12-13

- Every record and every count now says how firmly it stands, in one word beside it: said by the system, inferred from signals, or known only by a time slot rather than a moment. The export says the same in its own table.
- A permission overview no longer closes when one app declares permissions of several groups: each row is now identified by its group and user as well as its package, instead of the repeated key crashing the list.
- Disabling an app under Shizuku while the monitor is not running now takes effect at once; before, starting the monitor waited on the change lock the change itself held, and the request sat out a minute-long timeout.
- A truncated or failed AppOps dump no longer fails the whole refresh: the first page of the system's access record reports nothing and the next scheduled read tries again from the same point. A read that reaches the end with nothing replaces the stored counts, so a window the system has cleared is no longer shown from stale rows.
- Uninstalling an app, or removing it and keeping its data, is confirmed against the user's installed list after the command, instead of the command's own answer being taken for the result: an app the list still names is reported as not applied, and a list that cannot be read as unconfirmed.

## [0.14.1] - 2026-12-12

- Stopping domain recording from its notification now turns the setting off as well; before, the switch stayed on with nothing recorded, and recording started again the next time Mingji was opened.

## [0.14.0] - 2026-12-12

- Domain recording runs as a foreground service with its own notification, which says what is being recorded and stops it: Android could stop the VPN once Mingji was in the background, so the setting stayed on while nothing was recorded.
- A domain recording that could not start — the system refused the service, or the VPN could not be set up — is reported under the setting instead of failing silently, and is retried whenever Mingji is opened.
- Domain recording is set up again after the phone restarts or Mingji is updated, when the user left it on and the VPN permission still stands; before, it waited for Mingji to be opened. The notifications setting now says that this notification is not governed by it. On systems that keep a per-app auto-start setting — ColorOS, for one — Mingji has to be allowed there, or the boot broadcast is skipped.
- Add protocol tests for the DNS-over-TCP endpoint the VPN runs — handshake, a message split across segments, several queries on one connection, retransmission and its limit, a zero window and window-sized replies, FIN and RST, idle cleanup, and the connection and query limits — and for the choice of network whose DNS servers carry the queries, including when the phone moves between Wi-Fi and mobile.

## [0.13.0] - 2026-12-12

- Settings › App management gains 「特殊权限」: which apps the phone reports as set to allow, or set off, for display over other apps, modify system settings, all files access and usage access. Allowed apps are listed one by one and refused or ignored ones counted; the page reads only, since the system's own settings is where these are granted, and an access the phone does not answer for is named apart instead of shown empty (probe protocol 33).
- The four lists come from three app-ops queries per access rather than one read per app, so the whole phone costs a dozen shell commands.
- An access no app has set keeps its heading on 「特殊权限」 and says so in one line, instead of the section silently disappearing.
- The 「权限管理」 note names the System switches and says some systems do not let the shell change an operation; the switch then reports that it could not turn it off.

## [0.12.0] - 2026-12-12

- Settings › App management gains 「我改过的」: what Mingji changed and the system still reports as in effect, one row per change — permissions and special access it turned off, a standby bucket it restricted, a battery exemption it removed — each read back from the system before it is listed, and each put back from this page; network rules stay with Network access (probe protocol 32).
- Only what Mingji's own record still matches is offered as undoable: an app installed again since, or a change already undone elsewhere, is left out of the list rather than guessed at.

## [0.11.0] - 2026-12-12

- Settings › App management gains 「权限概览」, which lists every installed app's declared permissions by group, with how many of each group the system has granted; a switch leaves the phone's own services out and shows only the apps a person installed. It is read-only: the monitor answers for all apps in one call, and opening an app leads to the page that can change its permissions (probe protocol 31).
- An app's permission list says outright when a permission it declared was never granted, instead of only "read only", and a line above the list counts how many permissions the app declares and how many the system has granted.
- A permission the system holds through another one — coarse location once fine location is granted — is marked 「系统按权限组已授予」 on that page, since the switch there changes only what was granted outright.

## [0.10.0] - 2026-12-12

- `summary.md` in an export carries two more tables: an app's own export says how often it read each kind of data and how often the system refused it, with the first and last time, and every export says why the system started the app's processes and which component it started them for. The totals table gains a `process_starts` column, counted per app.
- A process start records the component the system actually named instead of everything the build wrote after it, so a start such as `{com.tencent.weread/com.tencent.weread.LauncherActivity},NULL` is no longer listed with `},NULL` on the end.

- An app's page opens its background limits, under 「后台限制」: whether it is running now, with force-stop; whether it sits in the system's restricted standby bucket, which can be set and lifted; and whether it is exempt from battery optimization, which can be removed and put back. Each value is read back from the system after a change, only a restriction Mingji set can be lifted here, and the phone's own battery-list entries are shown but never changed (probe protocol 30).
- An app's page opens its profile, under 「应用档案」: version and SDK levels, installed and updated time, APK size and splits, cleartext HTTP and debuggable, shared user ID, signing certificate fingerprints (tap to copy), apps sharing its UID or its signer, its native libraries by architecture, and its declared activities, services, receivers and providers with boot, exported and disabled marked. Only what the phone reports, and long lists show their first 20 until asked for the rest.
- An app's own records can be exported from its page: the same archive as Settings → Export logs, holding that app's timeline, counts and raw tables only, saved as `mingji-<package>-<time>.zip`. The archive also carries `summary.md`, the window's totals in one table, and `app/profile.json`, what the phone reports about that app (version, SDK levels, signing certificate, native libraries, components) — the latter a description of the app, not of what it did.
- Apps can be sorted, under Settings → App management: by name, or by install, disable or uninstall time within each group that came from, newest or oldest first. A disable or uninstall time is taken from an action Mingji verified here, and an app whose time is unknown is listed last. A list cached before Mingji read install times is replaced whole on the next read instead of being kept, so the times appear as soon as the monitor has listed the phone once.
- A slot the system counted is placed once and only what it holds beyond the monitor's records stands, so the chart, an app's kinds of data and its counts read the same number; a slot that starts before the window counts only its share inside it, by time.
- Reads less than a minute apart fold into one entry instead of five, and an entry never runs past midnight, so each day lists only that day's records.
- The system's per-kind counts on an app's page cut a slot that reaches past the window by time, as the chart does, instead of counting the whole of it.
- On Android 11, whose regular AppOps dump carries the latest access of each attribution but no history table, the monitor reads those accesses instead of failing to read history at all, and an import of the system's historical counts there is empty rather than an error. Which dump options a phone offers is read once from its own help text, and every dump is bounded in time.
- Wireless discovery stops asking the system's service resolver from the thread that draws the screen and from inside the pairing lock, and a restarted discovery no longer leaves the old one running: turning wireless debugging off and on again ends in an endpoint instead of "no endpoint found". Replies that compress repeated names are read again, and a record named by the bare service type rather than an instance is accepted.
- On Android 17 and later a debugging flag the system reports as 0 without letting the app read it is treated as unknown instead of off, and a connect attempt no longer gives up as "wireless debugging is off" before it has looked for the port.
- The launcher accepts the extra supplementary groups Android 17 gives a shell profile, and only drops capabilities that are actually held, so a start on such a build is no longer refused.
- A pairing notification's code submission is only built mutable where the platform requires it.

- Refused attempts no longer add to what the app is shown to have used: the totals, the per-app ranking, the charts and the system's own slot counts count what went through, and a refusal stays listed on the app's page. A slot the system counted before monitoring began no longer includes them either, so the two halves of one curve read the same way.
- An app's page no longer has a row of alarm wakeups: those were the alarm service's totals since the phone started, not what happened in the range the page was showing (probe protocol 29).
- A monitor that stopped recording without being shut down exits after a minute and lets a new start take over, instead of staying on as one that looks running and records nothing.

- Check the monitor's spool for free space when a segment is finished and every few hundred events, not for each event: a check lists the segments and asks the file system, tens of system calls that a busy session would pay several times a second.
- An older build installed over a newer one starts the record over instead of failing to open the database; the history is what this phone observed, and the app opens.
- Remove five string resources no screen used.
- The long wait for the system's "Allow debugging?" prompt no longer stays on the shell: only that one read waits 25 seconds, and later reads fail in seconds again on a half-dead connection.
- Keep the pairing log bounded even when rotating it fails.
- A Perfetto trace that was cut short is reported as "truncated trace" in the diagnostics instead of failing on an array index, so a broken trace reads the same as any other parse failure.
- A view, a delete result or an export range read back from saved state no longer crashes the page when the build that wrote it named or numbered things differently; a screen that cannot read what it saved falls back to its default.
- Records opened from a list keep the 64 most recently opened instead of growing for as long as the process runs.
- The glass behind the tab bar builds its effect once per shape and reuses it, instead of compiling a shader on every frame it redraws.
- An update check that fails returns its row to the resting state instead of leaving it on "checking" until the page is reopened.
- An app whose label is empty is shown as it is instead of freezing the screen it is listed on.
- The wait for Shizuku's permission dialog is bounded at two minutes: a dialog dismissed without an answer no longer blocks authorizing for the rest of the run.
- A build made from this repository asks this repository for updates, so its own releases are the ones it offers.
- An app's screen reads its operations again as soon as a permission is granted or taken away, instead of showing what the old grant allowed until the page is opened again.
- The Apps tab keeps its list until something here changes it, so coming back to the tab does not list every package on the device again.
- A report no longer counts each app's process starts, a figure no screen displays.
- The app icon is a new render of the same cat on its lilac ground, drawn so the artwork stays inside the circle launchers mask and crisp at every density.
- Started through a root manager, the monitor takes the ADB shell's SELinux context as it does over ADB, and the launcher no longer forbids privilege changes, so call tracing can move into perfetto's domain.
- Starting or stopping a session is shown at once, instead of waiting for the report to be rebuilt behind a running sync.
- Wireless pairing recovers from a failed attempt without starting over: discovery, the socket, the TLS handshake and the code exchange each report the step they stopped at, and a pairing that already went through is reused instead of asked for again.
- A failed pairing says which part failed (no endpoint found, handshake refused, key unavailable) instead of one generic message.
- Pairing works on Android 11: the TLS keying material the protocol needs is taken from Conscrypt there, since the platform's export API starts at Android 12.
- A connection that fails after pairing can be retried from the pairing page without a new code, and the pairing log can be copied from there, with the state it was written in, for a report.
- A stop gives up after 30 seconds instead of waiting on a monitor that hangs, and a stop that could not be confirmed offers to end the session anyway.
- The exported log adds diagnostics/monitor.txt: the phone, how the monitor was started, its identity, SELinux context and own log, and what failed in reaching it. It holds no records.
- A 30-day range shows the weeks before monitoring began: the system's longer counts are divided by time over the days they cover, and stretches only that record tells are drawn dashed and paler, with a picked day saying where its count comes from.
- Records are kept for 30 days, rolling: older monitoring rows and sessions are dropped once an hour, so the store stops growing and reports stop getting slower. What you did to apps is kept, and the time columns are indexed so the drop is cheap.

## [0.7.2] - 2026-12-11

- Connection tables are read every five seconds, as the setup guide and the monitor's own default say, instead of twice as often.
- Update downloads refuse a redirect that would leave HTTPS for plain HTTP.
- A DNS query dropped because too many are in flight is named in the log instead of vanishing without trace.
- Verify backed-up APK package names, versions, signing certificates and per-file SHA-256 digests against a manifest kept in app-private storage before reinstalling. Older backups without a trusted manifest are not silently installed.
- Restoring an app now installs nothing when the backup cannot be proven: the APKs are hashed while they are streamed to the installer, the installed app's version and signing certificate are read back, and a backup that cannot be verified is never created in the first place.
- Match DNS responses against the original transaction, opcode and complete Question Section.
- Neutralize spreadsheet formula prefixes in CSV text fields while preserving numeric columns.
- Do not retry a root package operation through the shell when the root result is uncertain; read the resulting package state first.
- Add regression tests for backup integrity, DNS response matching and CSV formula injection, and run unit tests in CI.

## [0.7.1] - 2026-11-27

- Improved Shizuku startup messages. Mingji identifies failures in the connection, authorization, helper service, or monitor startup.
- Wireless debugging verifies the Android shell identity before starting the monitor. Both Wireless and Network debugging distinguish a launch command failure from a monitor that does not respond.
- When an AppOps listener fails to register, Mingji reads the affected system records periodically to reduce missed activity.
- Network debugging can recover an unreadable local ADB key and reports a key error if recovery fails.
- The APK now requires a 64-bit ARM device running Android 11 or later.

## [0.7.0] - 2026-11-25

- The new app network list adds apps when you block network access and removes them when you allow it again. You can choose to restore restrictions when the monitor reconnects after a reboot.
- The timeline keeps your place when switching between All and Background or returning from grouped activity or network record details.
- The notification stop button is smaller, the Settings title stays at the top, and Hide task card now appears above Expert mode.

## [0.6.0] - 2026-11-24

- **Hide Mingji from recent apps.** Turn on **Hide task card** in **Settings → Advanced** to avoid swiping Mingji away by accident. You can still open it from your home screen.
- **New system switches in Permissions.** Limit supported operations such as clipboard reads and background activity. Re-enabling a switch restores the setting Mingji saved for that app. Tap a package name to copy it.
- **Expanded Expert mode.** Manage more default and system apps and change eligible role-granted or shared-UID permissions. Mingji warns about wider effects and now reads shared-UID permission states more accurately.
- **Fixed Wireless debugging pairing stalls.** An unfinished monitoring session resumes when Wi-Fi and Wireless debugging return and the existing pairing is still valid.
- **Fixed an Android 17 monitoring crash** when reading location providers. Per-app network blocking requires Android 14 or later, and Android clears its rules on restart.

## [0.5.0] - 2026-11-23

- **More ways to enter the wireless pairing code.** If notification entry is unavailable, use split screen, a small window, or the “Mingji pairing” Quick Settings tile. The setup guide includes animations and steps.
- The code entry screen helps keep both apps visible, can open Wireless debugging alongside Mingji in split screen, and confirms successful pairing.
- Fixed missing permission accesses on Android 11 by checking system records periodically. Mingji now recognizes location providers on Android 11.
- Fixed unreadable text in MIUI dark mode and restored system access history on Android 17.
- Clarified when removing a preinstalled app for the current user requires Root.

## [0.4.1] - 2026-11-23

- Improved freeze and unfreeze compatibility. Mingji tries an alternate method after verifying that the primary method left the app state unchanged.
- Timeline and record details now load in pages. List updates wait until scrolling stops.
- Speeded up grouping repeated events, reducing the time it takes to build large timelines.

## [0.4.0] - 2026-11-22

- **Add activity charts and app rankings.** See access trends, attention heatmaps and per-app charts. Rank apps by all or background accesses.
- **Add network debugging.** Find an existing ADB port on the phone automatically or enter it manually. Use this mode on trusted networks.
- **Improve monitoring recovery.** Retry when Mingji returns to the foreground, show recovery status and exclude interruptions from monitoring time.
- **Update notifications and settings.** Show access and background counts in the optional notification summary, rename ADB persistence to Backup connection, and link to App management to enable preinstalled app removal.

## [0.3.2]

- **Add a monitoring allowlist.** Find it under Settings → Monitoring. Allowlisted apps appear at the top, generate no new monitoring records, and have their saved records hidden. Removing an app resumes monitoring and shows its saved records. Activity during the excluded period is never backfilled.
- **Standardize app management terms.** Use Disable, Enable, and Uninstall consistently. Confirmation dialogs for disabling and uninstalling explain whether app data is kept.

## [0.3.1]

- Reorganize Settings into four cards, separate connection from monitoring, move Expert mode under Advanced, and show full links on the About page.
- Include system components and APEX modules in the package inventory. Keep the total fixed during search and filtering, and retain the cached list offline.
- Improve foreground and background counts, shared-UID and domain attribution, and access deduplication. Fix history pagination and interrupted writes, and warn when traces could not be fully saved.
- Keep APK backups when an uninstall result is uncertain. Viewing access details no longer starts monitoring. ADB persistence is off by default, and domain recording supports DNS over TCP.

## [0.3.0]

- Use root or Shizuku started with root to freeze and unfreeze apps, or remove and restore preinstalled apps for the current user.
- See when a freeze is lifted and optionally reapply it. Uninstalling apps you installed now affects only the current user.
- The compact notification shows actual monitoring time, excluding interruptions, and has a stop button. It can be turned off. Session counts and attention alerts are optional.
- Automatically resume unfinished sessions when the selected connection is available. Fix stalls after updates and reboots, and defer ADB persistence changes during monitoring.

## [0.2.3]

- Fix setup getting stuck after root access has been granted. Mingji checks existing grants automatically and reports when switching to the Android shell user fails.

## [0.2.2]

- Verify app freezing and check that preinstalled apps were deleted or restored for the current user.
- Explain when the phone blocks an action and fix freeze status checks on some ColorOS devices.
- Add snowflake and trash badges to frozen and deleted apps while keeping their original icon colors.
- Fix process starts appearing under the wrong app for some system components.

## [0.2.1]

- Streamlined setup for root and Shizuku, with clearer authorization steps.
- Refresh root and Shizuku authorization when returning to Mingji.
- Improved navigation to Developer options for wireless and USB debugging.
- Fixed stale authorization errors after access is granted.

## [0.2.0]

- Manage permissions from each app’s details. Turn them off individually or together, and restore permissions Mingji previously revoked.
- Block or restore network access per app on supported devices, without a VPN.
- See why a control is unavailable and check the state reported by Android when a change fails.

## [0.1.0]

The first public release.

### Added

- Monitoring through Wireless debugging, with no root: 56 kinds of personal data in 12 groups, from AppOps records and traced system-service calls, plus network connections; each record notes whether the app was in the foreground and the screen on.
- An overview of what needs a look: sensitive data accessed in the background, frequent access, repeated refused attempts, and data sent in the background (the bytes measured, with nothing inferred about why).
- Three ways to start the monitor: Wireless debugging, root (Magisk, KernelSU, APatch; used only to switch to the shell identity) or Shizuku, chosen on the first page and in Settings.
- Android's own records are read too: its per-access record (about a week, with times) and its long-term counts (about a month, every permission), so an app's page shows what happened before monitoring began and parts of the system that cannot be watched live. Permissions a phone maker added are listed apart as the maker's own.
- Connections appear within seconds of being seen, and are updated while they last.
- An app's page shows how many times its alarms woke the sleeping phone since it was last restarted.
- Monitoring picks itself up again after Mingji is updated.
- Optional domain recording: a VPN on the phone that receives DNS queries only records the domains each app looks up, and connections show them.
- First-launch pairing guide: one card walks through allowing notifications, turning on Developer options and pairing with Wireless debugging, ticking each step off when done.
- Timeline: an app's network connections close together fold into one line, and the timeline can be narrowed to Background or Refused; Connect to the network sums up by app, each opening the domains and addresses it reached.
- Judgements lean towards missing rather than misreporting: a system call made without the permission it needs is told as refused; calls that return only the app's own information are left out; always-on system processes do not count as background; records with no known caller are not shown; a traced call is shown only when Android's own record confirms the access, since without it what the call returned cannot be told; work an app does for another app, such as a location service scanning Wi‑Fi for the app that asked, is left out.
- ADB persistence, on by default: after one connection over Wireless debugging, monitoring starts through a local channel even offline, until the phone restarts.
- App management: disable, uninstall or remove for this user, with backups to bring apps back, warnings before changing apps the phone relies on, and an expert mode for core system components. On phones that refuse to disable system apps, such as HyperOS, the app is suspended and stopped instead.
- Apps grouped by where they came from (app stores, installed directly, preinstalled, system components), with counts that jump to each group.
- Updates from the project's GitHub releases: checked on opening at most every six hours (can be turned off), offered once, and verified by size, SHA-256 and signing key before installing.
- Export of the records as a ZIP; nothing ever leaves the phone otherwise.
