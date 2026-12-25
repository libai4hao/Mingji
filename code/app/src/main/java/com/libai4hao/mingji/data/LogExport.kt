// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes the export to [scratch] first and copies it to [out] only when that finished, then removes
 * [scratch]. Nothing is written to [out] when building the export fails; if the copy itself fails,
 * [out] holds a prefix of it, and blocking that residue is the caller's job — it owns the target and
 * is what surfaces the failure.
 */
internal fun writeAtomically(out: OutputStream, scratch: File, writeScratch: (OutputStream) -> Unit) {
    try {
        FileOutputStream(scratch).use(writeScratch)
        FileInputStream(scratch).use { it.copyTo(out) }
    } finally {
        scratch.delete()
    }
}

/** Two ways to export: the complete archive, or a shareable copy with domains, addresses and raw diagnostics removed. */
enum class ExportMode { ARCHIVE, SHAREABLE }

/**
 * Writes the record of a time window as a zip of CSV files, split by purpose:
 *
 * - timeline.csv: one readable row per record, as the timeline shows it, for reading and analysis;
 * - the files under raw/: the stored tables as recorded, for auditing what the report was built from;
 * - sessions.csv: the monitoring sessions with their covered time;
 * - summary.md: each app's totals in one table, for a reader to start from;
 * - app/profile.json, when given: what the phone reports about the app, not a record of it;
 * - README.txt and, when given, diagnostics files.
 *
 * With [only], the record is that one app's: the timeline holds its entries and the raw tables the
 * rows of its UID (which apps sharing the UID share too).
 *
 * Names (apps, kinds of data, actions) are passed in, in the language of the app; codes such as
 * app states stay as recorded and README.txt explains them. CSV files start with a byte order mark
 * so spreadsheets read them as UTF-8.
 */
class LogExport(
    private val store: MingjiStorage,
    private val label: (AppKey) -> String,
    /** The resource text for [prefix] + [id] ("cat_", "group_", "act_"), or null. */
    private val name: (prefix: String, id: String) -> String?
) {
    /** A session with what [Coverage] made of it. */
    class SessionRow(val session: MingjiStore.Session, val coverage: Coverage.Result)

    fun write(
        out: OutputStream,
        from: Long,
        to: Long,
        report: Report,
        sessions: List<SessionRow>,
        readme: String,
        diagnostics: Map<String, ByteArray> = emptyMap(),
        only: AppKey? = null,
        profile: AppProfile? = null,
        capability: Capability.Report? = null,
        effects: List<AfterAction.Effect> = emptyList(),
        mode: ExportMode = ExportMode.ARCHIVE
    ) {
        val scratch = File.createTempFile("mingji-export-", ".zip")
        writeAtomically(out, scratch) { target ->
            writeZip(target, from, to, report, sessions, readme, diagnostics, only, profile, capability, effects, mode)
        }
    }

    /** The zip body, written straight to [out] once [write] has given it a scratch file. */
    internal fun writeZip(
        out: OutputStream,
        from: Long,
        to: Long,
        report: Report,
        sessions: List<SessionRow>,
        readme: String,
        diagnostics: Map<String, ByteArray> = emptyMap(),
        only: AppKey? = null,
        profile: AppProfile? = null,
        capability: Capability.Report? = null,
        effects: List<AfterAction.Effect> = emptyList(),
        mode: ExportMode = ExportMode.ARCHIVE
    ) {
        val share = mode == ExportMode.SHAREABLE
        val shown = if (only == null) report else Report(report.from, report.groups, report.apps.filter { it.key == only },
            report.attention, report.timeline.filter { it.key == only }, report.groupOf, report.groupIcons, report.routineKinds,
            report.systemSlots.filter { it.key == only }, report.collection, report.expected.filter { only in it.apps })
        val uid = only?.uid
        ZipOutputStream(out).use { zip ->
            fun text(path: String, content: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            // [rows] hands each row over as it is read, so a table of the whole window is never held.
            fun csv(path: String, header: List<String>, rows: (emit: (List<Any?>) -> Unit) -> Unit) {
                zip.putNextEntry(ZipEntry(path))
                val writer = zip.bufferedWriter(Charsets.UTF_8)
                writer.write(BOM)
                writer.write(Csv.row(header))
                rows { writer.write(Csv.row(it)) }
                writer.flush()
                zip.closeEntry()
            }

            text("README.txt", if (only == null) readme else readme + "\n" + only.pkg + " " + label(only) + "\n")
            val starts = store.processStarts(from, to, uid)
            text("summary.md", summary(shown, from, to, label, only, about(profile), starts.filter { only == null || it.appKey == only },
                capability = capabilitySection(capability, name),
                effects = effectsSection(effects.filter { only == null || it.key == only }, label, name),
                updates = updatesSection(store.updateNotes().filter { it.updatedAt in from..to && (only == null || it.pkg == only.pkg) }, label)))
            profile?.let {
                val json = it.toJson()
                // Which other apps share a signer or a uid says what else the user installed: left out of the shareable copy.
                if (share) { json.remove("same_signer_packages"); json.remove("shared_uid_packages") }
                text("app/profile.json", json.toString(2))
            }
            val destinationIndex = TIMELINE_HEADER.indexOf("destination")
            val addressIndex = TIMELINE_HEADER.indexOf("address")
            csv("timeline.csv", TIMELINE_HEADER) { emit ->
                timelineRows(shown, label, name).forEach { row ->
                    // The shareable copy drops what a conversation happened with; counts, kinds and ports stay.
                    if (!share) emit(row) else emit(row.toMutableList().also { it[destinationIndex] = null; it[addressIndex] = null })
                }
            }
            csv("sessions.csv", listOf("id", "start", "end", "covered_minutes", "interruptions", "lost_records", "last_seen")) { emit ->
                sessions.forEach { s ->
                    emit(listOf(s.session.id, Csv.time(s.session.start), Csv.time(s.session.end), s.coverage.coveredMs / 60_000,
                        s.coverage.interruptions, s.coverage.lostEvents, Csv.time(s.coverage.lastSeen)))
                }
            }
            csv("raw/app_updates.csv", listOf("package", "from_version", "to_version", "updated_at", "added_permissions", "captured_at")) { emit ->
                store.updateNotes().forEach { n ->
                    if (n.updatedAt >= from && n.updatedAt <= to && (only == null || n.pkg == only.pkg)) {
                        emit(listOf(n.pkg, n.fromVersion, n.toVersion, Csv.time(n.updatedAt), n.addedPermissions.joinToString(";").ifEmpty { null },
                            Csv.time(n.capturedAt)))
                    }
                }
            }
            csv("raw/expectations.csv", listOf("package", "item", "marked_at")) { emit ->
                store.expectations().forEach { e ->
                    if (only == null || e.pkg == only.pkg) emit(listOf(e.pkg, e.item, Csv.time(e.createdAt)))
                }
            }
            // Per-day totals kept by local date for up to 180 days, beyond the detail window: trend only.
            // count and background include rows the system's own history reported; system_count and
            // system_background are that part, so count - system_count is what monitoring itself saw.
            csv("raw/daily_counts.csv", listOf("day", "uid", "package", "category", "count", "denied", "background", "last_time",
                "system_count", "system_background")) { emit ->
                val fromDay = DailyAgg.dayOf(from - DailyAgg.KEEP_DAYS * DailyAgg.DAY_MS)
                store.dailyCounts(fromDay, DailyAgg.dayOf(to), uid, only?.pkg).forEach { r ->
                    emit(listOf(r.day, r.uid, r.pkg, r.category, r.count, r.denied, r.background, Csv.time(r.lastT),
                        r.systemCount, r.systemBackground))
                }
            }
            // Per-day observation coverage kept by local date for the same 180 days: device-wide, like
            // the monitor notes it is worked out from.
            csv("raw/day_coverage.csv", listOf("day", "covered_ms", "calls_ms", "bytes_ms", "calls_gap_ms", "trace_gaps", "proc_gaps",
                "lost_events", "computed_at", "rule_version")) { emit ->
                val fromDay = DailyAgg.dayOf(from - DayCoverage.KEEP_DAYS * DailyAgg.DAY_MS)
                store.dayCoverage(fromDay, DailyAgg.dayOf(to)).forEach { r ->
                    emit(listOf(r.day, r.coveredMs, r.callsMs, r.bytesMs, r.callsGapMs, r.traceGaps, r.procGaps, r.lostEvents,
                        Csv.time(r.computedAt), r.ruleVersion))
                }
            }
            csv("raw/accesses.csv", listOf("time", "time_ms", "end_time", "op", "uid", "package", "attribution", "count", "state",
                "screen_on", "result", "proxied", "source")) { emit ->
                store.forEachAccess(from, to, uid) { a ->
                    emit(listOf(Csv.time(a.t), a.t, Csv.time(a.end), a.op, a.uid, a.pkg, a.attr, a.count, a.state, a.screen, a.result,
                        a.proxied, a.source))
                }
            }
            csv("raw/calls.csv", listOf("time", "time_ms", "end_time", "uid", "pid", "process", "thread", "interface", "method",
                "count", "state", "screen_on")) { emit ->
                store.forEachCall(from, to, uid) { c ->
                    emit(listOf(Csv.time(c.t), c.t, Csv.time(c.end), c.uid, c.pid, c.process, c.thread, c.iface, c.method, c.count,
                        c.state, c.screen))
                }
            }
            csv("raw/connections.csv", listOf("time", "time_ms", "end_time", "uid", "protocol", "address", "port", "sockets",
                "state", "screen_on", "sent_bytes", "received_bytes", "sent_in_background_bytes")) { emit ->
                store.forEachConnection(from, to, uid) { c ->
                    emit(listOf(Csv.time(c.t), c.t, Csv.time(c.end), c.uid, c.proto, if (share) null else c.addr, c.port, c.count,
                        c.state, c.screen, c.sent, c.received, c.sentUnattended))
                }
            }
            csv("raw/dns.csv", listOf("time", "time_ms", "end_time", "uid", "domain", "query_type", "answers", "result", "lookups")) { emit ->
                store.forEachLookup(from, to, uid) { l ->
                    emit(listOf(Csv.time(l.t), l.t, Csv.time(l.end), l.uid,
                        if (share) "(redacted)" else l.domain, l.type,
                        if (share) null else l.answers.joinToString(";").ifEmpty { null }, l.rcode, l.count))
                }
            }
            csv("raw/process_starts.csv", listOf("time", "time_ms", "pid", "uid", "process", "reason", "component")) { emit ->
                starts.forEach { p ->
                    emit(listOf(Csv.time(p.t), p.t, p.pid, p.uid, p.process, p.reason, p.component))
                }
            }
            // until is the end of the stretch a trace or proc gap note covers; empty for other notes.
            csv("raw/monitor_events.csv", listOf("time", "time_ms", "until", "until_ms", "state", "reason")) { emit ->
                store.forEachMonitorEvent(from, to) { e ->
                    emit(listOf(Csv.time(e.t), e.t, Csv.time(e.until), e.until, e.state, e.reason))
                }
            }
            csv("raw/user_actions.csv", listOf("time", "time_ms", "uid", "package", "requested", "action", "ok", "result", "identity", "scope", "keep_data", "reset_updates", "detail")) { emit ->
                store.managementLog(from, to, uid = uid).forEach { a ->
                    emit(listOf(Csv.time(a.t), a.t, a.uid, a.pkg, a.requested, a.action, a.ok, a.result,
                        a.identity, a.scope, a.keepData, a.resetUpdates, if (share) null else a.detail))
                }
            }
            // Raw logs never enter the shareable copy, even if a caller hands them in.
            diagnostics.filterKeys { !share || it !in setOf("pairing.log", "monitor.txt") }.forEach { (path, bytes) ->
                zip.putNextEntry(ZipEntry("diagnostics/$path"))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    companion object {
        private const val BOM = "\uFEFF"
        private const val PROVIDER_PREFIX = "ContentProvider@"

        /** The longest the summary's list of reasons a process was started is allowed to get. */
        private const val MAX_STARTS = 200

        val TIMELINE_HEADER = listOf(
            "time", "end_time", "time_ms", "app", "package", "uid", "app_kind", "routine_system_work", "record",
            "kind_of_data", "data", "action", "api", "count", "app_state", "screen_on", "refused",
            "destination", "address", "protocol", "port", "sent_bytes", "received_bytes", "sent_in_background_bytes",
            "same_action_calls"
        )

        /** What the phone reports about the app, as the lines a summary lists it by. */
        fun about(profile: AppProfile?): List<Pair<String, String>> = buildList {
            val p = profile ?: return@buildList
            add("package" to p.pkg)
            add("version" to listOfNotNull(p.versionName, "${p.versionCode}").joinToString(" (", postfix = ")"))
            add("target_sdk" to "${p.targetSdk}")
            add("min_sdk" to "${p.minSdk}")
            Csv.time(p.updatedAt)?.let { add("updated_at" to it) }
            p.apkBytes?.let { add("apk_bytes" to "$it") }
            if (p.splits > 0) add("splits" to "${p.splits}")
            p.sharedUserId?.let { add("shared_user_id" to it) }
            if (p.signers.isNotEmpty()) add("signing_sha256" to p.signers.joinToString(", "))
            p.nativeLibraries?.let { add("native_libraries" to "${it.size}") }
            add("components" to "${p.components.size}")
        }

        /**
         * Each part of the record with how firmly it stands, so a summary says what was observed,
         * what was put together and what the system only counts in time slots.
         */
        val SEEN = listOf(
            Triple("raw/accesses.csv", Evidence.REPORTED, "each access as the system's AppOps note reported it"),
            Triple("raw/calls.csv", Evidence.PARTIAL, "a call is seen by tracing, its outcome is not"),
            Triple("raw/connections.csv", Evidence.INFERRED, "the system's socket table read for that uid; a destination it did not name stays empty"),
            Triple("raw/dns.csv", Evidence.PARTIAL, "queries the local forwarder saw; recording pauses while Android Private DNS requires encryption, and encrypted DNS inside an app is not visible"),
            Triple("raw/process_starts.csv", Evidence.REPORTED, "the event log's entry for the start, with the reason it gives"),
            Triple("overview counts", Evidence.PARTIAL, "the system's own counts in time slots: a slot, not the moment")
        )

        /**
         * The window's totals as one Markdown table, busiest first, with the profile lines when there
         * are any, then the app's kind-by-kind behaviour and the reasons its processes were started.
         * Only what the record holds; it names no app good or bad.
         */
        fun summary(report: Report, from: Long, to: Long, label: (AppKey) -> String, only: AppKey? = null,
                    about: List<Pair<String, String>> = emptyList(),
                    starts: List<MingjiStore.ProcessStart> = emptyList(),
                    capability: String = "",
                    effects: String = "",
                    updates: String = ""): String = buildString {
            appendLine("# Mingji record summary")
            appendLine()
            appendLine("- Window: " + if (from <= 0) "every record kept, up to ${Csv.time(to)}"
                else "${Csv.time(from)} – ${Csv.time(to)}")
            if (only != null) {
                appendLine("- App: ${label(only)} (${only.pkg ?: "uid ${only.uid}"}, uid ${only.uid}); raw/ holds every row of this UID")
            }
            appendLine("- Records: ${report.timeline.size} entries, ${report.apps.size} apps")
            appendLine()
            val callsMissing = report.collection.missing(ObservationQuality.Source.CALLS)
            val bytesMissing = report.collection.missing(ObservationQuality.Source.BYTES)
            if (callsMissing || bytesMissing) {
                appendLine("## What was left out of this window")
                appendLine()
                if (callsMissing) {
                    appendLine("- Call tracing was off or broke off for part of this window: data seen only through Binder calls " +
                        "(device IDs, clipboard, the app list) is missing, and raw/calls.csv has no rows for that stretch.")
                }
                if (bytesMissing) {
                    appendLine("- Per-connection byte counts were off or broke off for part of this window: connections are still " +
                        "listed, but sent_bytes and received_bytes are empty for that stretch.")
                }
                appendLine("- Which profile was in effect when is in raw/monitor_events.csv (rows with state `profile`, " +
                    "reason = saver, standard or full); rows with state `trace` or `proc` that carry `until` end the stretch " +
                    "without records, and rows without it (trace lost, a failed write or stop, old probes) only mark the moment.")
                appendLine()
            }
            appendLine("Counts are what Mingji recorded on this phone. `accesses` went through; `refused` were denied by the")
            appendLine("system; `background` happened while the app was not in use; `process_starts` are times the system")
            appendLine("started one of its processes (reasons below and in raw/process_starts.csv); bytes are as the system")
            appendLine("counted them. Every row behind these numbers is in timeline.csv and raw/.")
            appendLine("raw/daily_counts.csv holds per-day, per-app, per-category totals kept for up to 180 days by local")
            appendLine("date, beyond the 30-day detail window. They are trend totals from Mingji's own records, with no")
            appendLine("times or evidence levels; count and background also include accesses the system's own history")
            appendLine("reported (the system_count and system_background columns), which repeat what monitoring saw while")
            appendLine("it ran. count minus system_count is what monitoring itself saw.")
            appendLine("raw/day_coverage.csv holds per-day observation coverage for the same 180 days: covered_ms is how")
            appendLine("long the monitor covered that day, calls_ms and bytes_ms how much of it call tracing and")
            appendLine("per-connection byte counting were on, calls_gap_ms how much of it call tracing was broken")
            appendLine("(from gap notes that carry their stretch, inside covered time), and trace_gaps, proc_gaps and")
            appendLine("lost_events the gaps noted that day. A gap of unknown stretch (trace lost, a failed write or a")
            appendLine("stop that could not drain) adds to the count only, not to calls_gap_ms. computed_at is when the")
            appendLine("row was last worked out, and rule_version is the calculation version (1 for rows worked out before")
            appendLine("the version was recorded, 2 for the current one). This table is device-wide and is not filtered when")
            appendLine("one app's records are exported.")
            appendLine()
            appendLine("## How these numbers were seen")
            appendLine()
            appendLine("| part of the record | how firmly | what that means here |")
            appendLine("|---|---|---|")
            SEEN.forEach { (part, evidence, note) ->
                appendLine("| $part | ${evidence.id} | $note |")
            }
            appendLine()
            appendLine(Evidence.REPORTED.id.replaceFirstChar { it.uppercase() } + ": " + Evidence.REPORTED.meaning +
                "; " + Evidence.INFERRED.id + ": " + Evidence.INFERRED.meaning + "; " + Evidence.PARTIAL.id + ": " +
                Evidence.PARTIAL.meaning + ". " + Evidence.UNOBSERVED.id.replaceFirstChar { it.uppercase() } + ": " +
                Evidence.UNOBSERVED.meaning + ".")
            appendLine()
            if (capability.isNotBlank()) {
                appendLine(capability.trimEnd())
                appendLine()
            }
            if (effects.isNotBlank()) {
                appendLine(effects.trimEnd())
                appendLine()
            }
            if (updates.isNotBlank()) {
                appendLine(updates.trimEnd())
                appendLine()
            }
            val startsByKey = starts.groupBy { it.appKey }
            appendLine("| app | package | uid | kind | accesses | calls | refused | background | process_starts | destinations | sent_bytes | received_bytes | kinds_of_data |")
            appendLine("|---|---|---|---|---|---|---|---|---|---|---|---|---|")
            report.apps.sortedByDescending { it.accesses + it.calls + startsByKey[it.key].orEmpty().size }.forEach { a ->
                val cells = listOf(label(a.key), a.key.pkg.orEmpty(), a.key.uid, a.kind.id, a.accesses, a.calls, a.denied,
                    a.background, startsByKey[a.key].orEmpty().size, a.destinations, a.traffic?.tx ?: "", a.traffic?.rx ?: "",
                    a.categories.joinToString(", ") { kind -> report.groupOf[kind]?.let { "$it/$kind" } ?: kind })
                appendLine(cells.joinToString(" | ", "| ", " |") { cell(it) })
            }
            if (about.isNotEmpty()) {
                appendLine()
                appendLine("## App profile")
                appendLine()
                appendLine("As the phone reports it, not a record of what the app did.")
                appendLine()
                about.forEach { (k, v) -> appendLine("- $k: $v") }
            }
            // One app's export answers what it read, kind by kind: the totals table only lists the kinds.
            if (only != null) byKind(report)?.let { rows ->
                appendLine()
                appendLine("## Behavior by kind of data")
                appendLine()
                appendLine("| group | kind_of_data | times | refused | first | last |")
                appendLine("|---|---|---|---|---|---|")
                rows.forEach { (kind, t) ->
                    appendLine("| ${cell(report.groupOf[kind] ?: "-")} | ${cell(kind)} | ${t.count} | ${t.refused} | " +
                        "${Csv.time(t.first) ?: "-"} | ${Csv.time(t.last) ?: "-"} |")
                }
            }
            if (starts.isNotEmpty()) {
                appendLine()
                appendLine("## Process starts by reason")
                appendLine()
                appendLine("As the system reports it: why it started a process of the app, and which component it started for.")
                appendLine()
                appendLine("| app | reason | component | count |")
                appendLine("|---|---|---|---|")
                starts.groupingBy { Triple(it.appKey, it.reason, it.component) }.eachCount().entries
                    .sortedWith(compareByDescending<Map.Entry<Triple<AppKey, String, String>, Int>> { it.value }
                        .thenBy { it.key.second })
                    .take(MAX_STARTS).forEach { (k, count) ->
                        appendLine("| ${cell(label(k.first))} | ${cell(k.second.ifEmpty { "-" })} | ${cell(k.third.ifEmpty { "-" })} | $count |")
                    }
            }
        }

        /**
         * What was observed after each limiting change still in effect: counts before and after it,
         * from every source, with how much of each window monitoring covered. A verdict is given only
         * when coverage was enough to support it; a comparison of counts, not proof of cause.
         */
        fun effectsSection(
            effects: List<AfterAction.Effect>,
            label: (AppKey) -> String,
            name: (prefix: String, id: String) -> String?
        ): String {
            if (effects.isEmpty()) return ""
            return buildString {
                appendLine("## What came after a change")
                appendLine()
                appendLine("For each limiting change still in effect, what the app's records looked like before it (up to 7 days)")
                appendLine("and after it, counted from every source. `not observed afterwards` means no matching record appeared in a")
                appendLine("stretch monitoring covered long enough to say so, not that nothing happened; a rate higher than before is")
                appendLine("only a comparison of counts, not proof that the change caused it. A change made before Mingji kept these")
                appendLine("audit rows has no entry here.")
                appendLine()
                appendLine("| app | change | target | result | before | after | covered before/after (h) | note |")
                appendLine("|---|---|---|---|---|---|---|---|")
                effects.forEach { e ->
                    val action = name("manage_done_", e.change.action) ?: e.change.action
                    val result = when {
                        e.status == AfterAction.Status.OBSERVED -> when (e.verdict) {
                            AfterAction.Verdict.ABSENT -> "not observed afterwards"
                            AfterAction.Verdict.STILL -> "still observed, ${e.after.primary(e.rule.measure)} after"
                            AfterAction.Verdict.ELEVATED -> "still observed, higher than before"
                            AfterAction.Verdict.NONE -> "-"
                        }
                        e.status == AfterAction.Status.NEED_MORE -> "need more coverage to say"
                        e.status == AfterAction.Status.NO_COVERAGE -> "no coverage after the change"
                        else -> "baseline too short"
                    }
                    val note = if (e.partial) "partial: some collection was off in this window" else ""
                    appendLine(listOf(
                        label(e.key), action, e.target ?: "-", result,
                        e.before.primary(e.rule.measure).toString(), e.after.primary(e.rule.measure).toString(),
                        "${e.coveredBeforeMs / 3_600_000} / ${e.coveredAfterMs / 3_600_000}", note.ifEmpty { "-" }
                    ).joinToString(" | ", "| ", " |") { cell(it) })
                }
            }
        }

        /** App updates seen in the window with the permissions the new version newly declares; behavior changes are on the app page. */
        fun updatesSection(notes: List<MingjiStore.UpdateNote>, label: (AppKey) -> String): String {
            if (notes.isEmpty()) return ""
            return buildString {
                appendLine("## App updates in this window")
                appendLine()
                appendLine("As the system reported the installed packages: version before and after, and the permissions the new version")
                appendLine("newly declares. Whether anything new was observed afterwards is on the app's page in Mingji.")
                appendLine()
                appendLine("| app | package | from | to | updated | newly declared permissions |")
                appendLine("|---|---|---|---|---|---|")
                notes.forEach { n ->
                    appendLine(listOf(label(AppKey(0, n.pkg)), n.pkg, n.fromVersion?.toString() ?: "-", n.toVersion.toString(),
                        Csv.time(n.updatedAt) ?: "-", n.addedPermissions.joinToString(", ").ifEmpty { "-" })
                        .joinToString(" | ", "| ", " |") { cell(it) })
                }
            }
        }

        /**
         * The capability snapshot as a summary section: what this phone and the profile in effect let
         * the monitor see at the latest check. An item that is off or unavailable was not recorded,
         * so an empty table or list there does not mean nothing happened.
         */
        fun capabilitySection(report: Capability.Report?, name: (prefix: String, id: String) -> String?): String = buildString {
            appendLine("## What this phone could see (latest snapshot)")
            appendLine()
            if (report == null) {
                appendLine("No capability snapshot was recorded for this record (it predates the check).")
                return@buildString
            }
            appendLine("What this phone and the collection profile let the monitor see at the latest check. A source that")
            appendLine("is off or unavailable was not recorded: an empty list there does not mean nothing happened.")
            appendLine()
            appendLine("| source | status |")
            appendLine("|---|---|")
            report.items.forEach { item ->
                val label = name("cap_", Capability.labelId(item.id)) ?: item.id
                val status = name("capstatus_", Capability.statusId(item.status)) ?: item.status.id
                appendLine("| ${cell(label)} | ${cell(status)} |")
            }
        }

        /** A cell of a Markdown table: a pipe would end it, and a line break would end the row. */
        private fun cell(value: Any?): String = value.toString().replace("|", "\\|").replace("\n", " ")

        /** What a window read per kind of data: how often, how much was refused, and when. */
        private class KindTotals {
            var count = 0
            var refused = 0
            var first = Long.MAX_VALUE
            var last = Long.MIN_VALUE

            fun add(t: Long, count: Int, refused: Int) {
                this.count += count
                this.refused += refused
                first = minOf(first, t)
                last = maxOf(last, t)
            }
        }

        /** Reads per kind of data in [report], most first; null when it holds none. */
        private fun byKind(report: Report): List<Pair<String, KindTotals>>? {
            val totals = LinkedHashMap<String, KindTotals>()
            report.timeline.asSequence().flatMap { entry ->
                ((entry.item as? TimelineItem.Segment)?.members ?: listOf(entry.item)).asSequence()
            }.forEach { item ->
                when (item) {
                    // A refused attempt gave the app nothing, so it is counted apart, as in the totals table.
                    is TimelineItem.AccessItem -> totals.getOrPut(item.category) { KindTotals() }.add(item.access.t,
                        if (item.access.denied) 0 else item.access.count, if (item.access.denied) item.access.count else 0)
                    is TimelineItem.CallItem -> totals.getOrPut(item.category) { KindTotals() }
                        .add(item.call.t, item.call.count, 0)
                    // Network rows are conversations, not reads, and the other records carry no kind.
                    else -> Unit
                }
            }
            if (totals.isEmpty()) return null
            return totals.entries.sortedByDescending { it.value.count }.map { it.key to it.value }
        }

        /** Every record of the timeline, segments opened into their records, newest first. */
        fun timelineRows(report: Report, label: (AppKey) -> String, name: (String, String) -> String?): Sequence<List<Any?>> {            val kinds = report.apps.associate { it.key to it.kind }
            return report.timeline.asSequence().flatMap { entry ->
                val members = (entry.item as? TimelineItem.Segment)?.members ?: listOf(entry.item)
                members.asSequence().map { item -> timelineRow(entry.key, kinds[entry.key], item, report, label, name) }
            }
        }

        private fun timelineRow(
            key: AppKey, kind: AppKind?, item: TimelineItem, report: Report, label: (AppKey) -> String, name: (String, String) -> String?
        ): List<Any?> {
            val routine = kind?.id in report.routineKinds
            val app = listOf(label(key), key.pkg, key.uid, kind?.id, routine)
            fun data(category: String) = listOf(report.groupOf[category]?.let { name("group_", it) ?: it }, name("cat_", category) ?: category)
            return when (item) {
                is TimelineItem.AccessItem -> with(item.access) {
                    listOf(Csv.time(t), Csv.time(end), t) + app + listOf("access") + data(item.category) + listOf(
                        name("act_", op.removePrefix("android:")), op, count, state, screen, denied,
                        null, null, null, null, null, null, null,
                        item.calls.groupBy { "${it.iface}.${it.method}" }.entries.joinToString(";") { (m, cs) -> "$m×${cs.sumOf { it.count }}" }
                            .ifEmpty { null }
                    )
                }
                is TimelineItem.CallItem -> with(item.call) {
                    listOf(Csv.time(t), Csv.time(end), t) + app + listOf("call") + data(item.category) + listOf(
                        if (iface.startsWith(PROVIDER_PREFIX)) name("op_", method)
                        else name("act_", "${iface.lowercase()}_${method.lowercase()}") ?: name("act_", method.lowercase()),
                        "$iface.$method", count, state, screen, null,
                        null, null, null, null, null, null, null, null
                    )
                }
                is TimelineItem.NetItem -> with(item.connection) {
                    listOf(Csv.time(t), Csv.time(end), t) + app + listOf("network", null, null, null, null, count, state, screen, false,
                        item.label.ifEmpty { null }, addr.ifEmpty { null }, proto, port, sent, received, sentUnattended, null)
                }
                is TimelineItem.ProcessItem -> with(item.start) {
                    listOf(Csv.time(t), Csv.time(t), t) + app + listOf("process_start", null, null, reason, component, 1, null, null,
                        false, null, null, null, null, null, null, null, null)
                }
                is TimelineItem.ActionItem -> with(item.action) {
                    listOf(Csv.time(t), Csv.time(t), t) + app + listOf(
                        if (MingjiStore.PackageEvent.entries.any { it.id == action }) "package_event" else "user_action", null, null, name("manage_done_", action), action, 1,
                        null, null, false, null, null, null, null, null, null, null, null)
                }
                is TimelineItem.Segment -> emptyList()
            }
        }
    }
}
