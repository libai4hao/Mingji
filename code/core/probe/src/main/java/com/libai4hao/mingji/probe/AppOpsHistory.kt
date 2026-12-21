// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Parses the system's long-term access record from `dumpsys appops --history`. AppOps keeps, for
 * every operation, how often each app used it and was refused, per process state, in time slots that
 * grow coarser with age (a quarter of an hour now, days or weeks long ago). It covers every caller,
 * the maker's components running as the system included, and time before monitoring began, but keeps
 * no time for each access. (The API behind it answers only the system; the dump answers the shell.)
 *
 * Layout:
 *   snapshot: / begin = 2026-11-14 20:26:30.666  (-28m50s614ms) / end = ...
 *   Uid u0a94: / Package com.android.vending: / Attribution null: / GET_USAGE_STATS: /
 *   [bg-s] = access=3, reject=1688, duration=+1s653ms
 */
internal object AppOpsHistory {
    const val SECTION = "History:"
    private val stamp = Regex("^(begin|end) = (\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d(?:\\.\\d{1,3})?)")
    private val counts = Regex("^\\[([a-z]+)-([a-z]+)\\] = (.*)$")
    private val duration = Regex("(\\d+)(d|h|ms|m|s)")

    /** Process states in which the app is not in front of the user, as the report reads them. */
    private val UNATTENDED = setOf("fgsvc", "bg", "cch", "gone")

    private class Totals { var fg = 0L; var bg = 0L; var fgRejected = 0L; var bgRejected = 0L; var durationMs = 0L }
    private class Slot(val from: Long, val to: Long) {
        val ops = LinkedHashMap<Triple<Int, String, String>, Totals>()
    }

    /**
     * Slots that ended after [since] and began before [now], newest first, of the operations in [ops]
     * ("android:camera" form) and of every maker's own operation ("vendor:MIUIOP(10036)"), with counts
     * per app and operation. A maker may also name its operations like the platform's; [isMakerOp]
     * tells those apart, and they are reported as the maker's. Only the apps' own accesses count:
     * one a provider made for another app (a "d" flag, proxied) is that app's.
     * JSON array of {"from","to","ops":[{"uid","pkg","op","fg","bg","fgRejected","bgRejected","durationMs"}]}.
     */
    fun parse(
        dump: String, ops: Set<String>, since: Long, now: Long,
        exclusions: MonitoringExclusions = MonitoringExclusions(), discreteDump: String? = null,
        isMakerOp: (String) -> Boolean = { false }
    ): JSONArray {
        val makerOps = HashMap<String, String?>()
        fun named(op: String?): String? = when {
            op == null || op in ops || op.startsWith(DumpText.VENDOR_PREFIX) -> op
            else -> makerOps.getOrPut(op) {
                if (isMakerOp(op)) DumpText.VENDOR_PREFIX + op.removePrefix("android:").uppercase(Locale.US) else null
            }
        }
        val slots = if (AppOpsHistoryTable.contains(dump, AppOpsHistoryTable.AGGREGATED)) {
            readTables(dump, checkNotNull(discreteDump), since, now, exclusions, ::named)
        } else {
            readSnapshots(dump, since, now, exclusions, ::named)
        }
        val out = JSONArray()
        for (slot in slots.sortedByDescending { it.from }) {
            val list = JSONArray()
            for ((k, v) in slot.ops) {
                if (v.fg + v.bg + v.fgRejected + v.bgRejected == 0L) continue
                list.put(JSONObject().put("uid", k.first).put("pkg", k.second).put("op", k.third)
                    .put("fg", v.fg).put("bg", v.bg).put("fgRejected", v.fgRejected).put("bgRejected", v.bgRejected)
                    .put("durationMs", v.durationMs))
            }
            out.put(JSONObject().put("from", slot.from).put("to", slot.to).put("ops", list))
        }
        return out
    }

    private fun readTables(
        dump: String, discreteDump: String, since: Long, now: Long,
        exclusions: MonitoringExclusions, nameOf: (String) -> String?
    ): Collection<Slot> {
        val interval = AppOpsHistoryTable.interval(dump)
        val slots = HashMap<Long, Slot>()
        // The system assigns each access to either its short- or long-interval table.
        val rows = AppOpsHistoryTable.read(dump, AppOpsHistoryTable.AGGREGATED) +
            AppOpsHistoryTable.read(discreteDump, AppOpsHistoryTable.DISCRETE)
        for (row in rows) {
            if (row.time !in 0..now) continue
            val name = nameOf(row.op) ?: continue
            val from = row.time / interval * interval
            val to = minOf(from + interval, now + 1)
            if (to <= since) continue
            val slot = slots.getOrPut(from) { Slot(from, to) }
            if (exclusions.hides(row.uid, row.pkg) || exclusions.blocks(row.uid, row.pkg, from, to - 1)) continue
            val totals = slot.ops.getOrPut(Triple(row.uid, row.pkg, name)) { Totals() }
            if (row.state in UNATTENDED) {
                totals.bg += row.accesses
                totals.bgRejected += row.rejects
            } else {
                totals.fg += row.accesses
                totals.fgRejected += row.rejects
            }
            totals.durationMs += row.duration
        }
        return slots.values
    }

    private fun readSnapshots(
        dump: String, since: Long, now: Long, exclusions: MonitoringExclusions, nameOf: (String) -> String?
    ): List<Slot> {
        val section = dump.substringAfter(SECTION, missingDelimiterValue = "")
        val slots = ArrayList<Slot>()
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).apply { isLenient = false }
        val formatSeconds = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { isLenient = false }
        var begin: Long? = null
        var endRead = true
        var current: Slot? = null
        var uid = -1
        var pkg: String? = null
        var op: String? = null
        for (raw in section.lineSequence()) {
            val line = DumpText.normalize(raw)
            val stampMatch = stamp.find(line)
            when {
                line.isEmpty() || line.startsWith("mode=") -> Unit
                line == "snapshot:" -> {
                    check(endRead) { "Incomplete AppOps snapshot" }
                    endRead = false
                    current = null
                    begin = null
                    uid = -1
                    pkg = null
                    op = null
                }
                stampMatch != null -> {
                    val m = stampMatch
                    val text = m.groupValues[2]
                    // A time that is not the one the dump printed fails the read rather than being
                    // taken for some other time.
                    val t = runCatching { (if ('.' in text) format else formatSeconds).parse(text)?.time }
                        .getOrNull() ?: throw IllegalStateException("Malformed AppOps snapshot time")
                    if (m.groupValues[1] == "begin") begin = t
                    else {
                        val start = checkNotNull(begin) { "Missing AppOps snapshot start" }
                        endRead = true
                        // Skip slots outside the window or affected by a clock change.
                        if (start in 0..now && t > since && t >= start) {
                            current = Slot(start, t).also { slots += it }
                        }
                    }
                }
                line.startsWith("Uid ") -> { uid = DumpText.uid(line.removePrefix("Uid ")); pkg = null; op = null }
                line.startsWith("Package ") -> { pkg = line.removePrefix("Package ").removeSuffix(":"); op = null }
                line.startsWith("Attribution ") -> op = null
                line.startsWith("[") -> {
                    val slot = current ?: continue
                    val owner = pkg ?: continue
                    if (exclusions.hides(uid, owner) || exclusions.blocks(uid, owner, slot.from, slot.to - 1)) continue
                    val m = counts.find(line) ?: continue
                    val name = nameOf(op ?: continue) ?: continue
                    if (uid < 0) continue
                    val totals = slot.ops.getOrPut(Triple(uid, owner, name)) { Totals() }
                    val background = DumpText.state(m.groupValues[1]) in UNATTENDED
                    for (part in m.groupValues[3].split(", ")) {
                        val key = part.substringBefore('=')
                        val value = part.substringAfter('=')
                        when (key) {
                            "access" -> value.toLongOrNull()?.let { if (background) totals.bg += it else totals.fg += it }
                            "reject" -> value.toLongOrNull()?.let { if (background) totals.bgRejected += it else totals.fgRejected += it }
                            "duration" -> totals.durationMs += millis(value)
                        }
                    }
                }
                // Any other line is an operation header; one that names no operation still ends the
                // one before, so its counts are never added to that one's.
                else -> op = DumpText.operation(line)
            }
        }
        check(endRead) { "Incomplete AppOps snapshot" }
        return slots
    }

    /** "+1h2m3s456ms" as milliseconds. */
    internal fun millis(text: String): Long = duration.findAll(text).sumOf { m ->
        val n = m.groupValues[1].toLong()
        when (m.groupValues[2]) { "d" -> n * 86_400_000; "h" -> n * 3_600_000; "m" -> n * 60_000; "s" -> n * 1_000; else -> n }
    }
}
