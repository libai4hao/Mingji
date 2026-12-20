// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Parses the per-access history from `dumpsys appops --include-discrete 0`. This is the record
 * behind the system Privacy Dashboard; it survives restarts of the monitor and of the phone.
 *
 * Layout (indentation varies by release; Android 16 adds a "Device:" level; makers add operations
 * of their own, which are read as such and never taken for the operation above them):
 *   Uid: 10094 / Package: com.example / CAMERA / Attribution: null /
 *   Access [top-s] at 2026-11-08 15:49:29.506 for 60000 milliseconds
 */
internal object DiscreteHistory {
    const val SECTION = "Discrete accesses:"
    const val APP_OPS_STATE = "Current AppOps Service state:"
    /** A complete page: its events are the whole answer, which may be empty. */
    const val STATUS_OK = "ok"
    /** The phone's appops dump has no discrete history section, so there is nothing to read. */
    const val STATUS_UNSUPPORTED = "unsupported"
    /** The dump could not be read at all; the history may exist and the read can be retried. */
    const val STATUS_FAILED = "failed"
    /** A later page of the snapshot could not be produced, so the read is not a complete history. */
    const val STATUS_INCOMPLETE = "incomplete"
    private val access = Regex("^Access \\[([a-z]+)-([a-z]+)\\] at (\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d(?:\\.\\d{1,3})?)(?: for (\\d+) milliseconds)?")
    private val latestAccess = Regex("^Access: \\[([a-z]+)-([a-z]+)\\] (\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d{3}) \\([^)]*\\)(?: duration=(\\+\\S+))?")

    /** Android 11 exposes the latest access per attribution, state and flag in its regular dump. */
    fun parseLatest(dump: String, ops: Set<String>, fromTime: Long, now: Long,
                    exclusions: MonitoringExclusions = MonitoringExclusions()): List<JSONObject> {
        val rows = ArrayList<JSONObject>()
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).apply { isLenient = false }
        var uid = -1
        var pkg: String? = null
        var op: String? = null
        var attribution: String? = null
        var inAttribution = false
        for (raw in dump.lineSequence()) {
            val line = DumpText.normalize(raw)
            when {
                line.startsWith("Uid ") -> {
                    uid = DumpText.uid(line.removePrefix("Uid "))
                    pkg = null
                    op = null
                    inAttribution = false
                }
                line.startsWith("Package ") -> {
                    pkg = line.removePrefix("Package ").removeSuffix(":")
                    op = null
                    inAttribution = false
                }
                line.endsWith("):") -> {
                    op = DumpText.operation(line)?.takeIf { it in ops }
                    inAttribution = false
                }
                line.endsWith("=[") -> {
                    attribution = line.removeSuffix("=[").takeUnless { it == "null" }
                    inAttribution = true
                }
                line == "]" -> inAttribution = false
                inAttribution && line.startsWith("Access: ") -> {
                    val owner = pkg ?: continue
                    val operation = op ?: continue
                    if (uid < 0 || exclusions.hides(uid, owner)) continue
                    val match = latestAccess.find(line) ?: continue
                    val t = runCatching { format.parse(match.groupValues[3])?.time }.getOrNull() ?: continue
                    if (t !in fromTime..now || t <= 0L) continue
                    val end = t + AppOpsHistory.millis(match.groupValues[4]).coerceIn(0L, now - t)
                    if (exclusions.blocks(uid, owner, t, end)) continue
                    rows += JSONObject().put("kind", "history").put("t", t).put("end", end)
                        .put("op", operation).put("uid", uid).put("pkg", owner).put("attr", attribution)
                        .put("state", DumpText.state(match.groupValues[1])).put("via", match.groupValues[2])
                }
            }
        }
        return uniqueByAccess(rows)
    }

    fun parse(dump: String, ops: Set<String>, fromTime: Long, exclusions: MonitoringExclusions = MonitoringExclusions()): List<JSONObject> {
        if (AppOpsHistoryTable.contains(dump, AppOpsHistoryTable.DISCRETE)) return readTable(dump, ops, fromTime, exclusions)
        val section = dump.substringAfter(SECTION, missingDelimiterValue = "")
        val found = ArrayList<JSONObject>()
        var uid = -1
        var pkg: String? = null
        var op: String? = null
        var attribution: String? = null
        val withMillis = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).apply { isLenient = false }
        val withoutMillis = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { isLenient = false }
        for (raw in section.lineSequence()) {
            val line = DumpText.normalize(raw)
            when {
                line.isEmpty() || line.startsWith("Largest chain id") || line.startsWith("Device:") -> Unit
                line.startsWith("Uid: ") -> { uid = DumpText.uid(line.removePrefix("Uid: ")); pkg = null; op = null }
                line.startsWith("Package: ") -> { pkg = line.removePrefix("Package: "); op = null }
                line.startsWith("Attribution: ") -> attribution = line.removePrefix("Attribution: ").takeUnless { it == "null" }
                line.startsWith("Access ") || line.startsWith("Reject ") -> {
                    if (exclusions.hides(uid, pkg)) continue
                    val match = access.find(line) ?: continue
                    val name = op ?: continue
                    if (name !in ops || uid < 0) continue
                    val stamp = match.groupValues[3]
                    // An access whose time is not the one the dump printed is left out rather than
                    // recorded at some other time.
                    val t = runCatching { (if ('.' in stamp) withMillis else withoutMillis).parse(stamp)?.time }
                        .getOrNull() ?: continue
                    if (t < fromTime) continue
                    val duration = match.groupValues[4].toLongOrNull() ?: 0L
                    if (exclusions.blocks(uid, pkg, t, t + duration)) continue
                    found += JSONObject()
                        .put("kind", "history")
                        .put("t", t)
                        .put("end", t + duration)
                        .put("op", name)
                        .put("uid", uid)
                        .put("pkg", pkg)
                        .put("attr", attribution)
                        .put("state", DumpText.state(match.groupValues[1]))
                        .put("via", match.groupValues[2])
                }
                // Any other line is an operation header: one that names no known operation still
                // ends the one before, so its accesses are never counted as that one's.
                else -> { op = DumpText.operation(line); attribution = null }
            }
        }
        return uniqueByAccess(found)
    }

    private data class AccessKey(val uid: Int, val pkg: String, val op: String, val attr: String?, val time: Long)

    /** Keep the longer copy of an access listed twice, and page forward by time. */
    private fun uniqueByAccess(rows: List<JSONObject>): List<JSONObject> = rows.groupBy {
        AccessKey(it.getInt("uid"), it.optString("pkg"), it.getString("op"),
            it.optString("attr").takeIf(String::isNotEmpty), it.getLong("t"))
    }.values.map { same -> same.maxBy { it.getLong("end") } }.sortedBy { it.getLong("t") }

    private fun readTable(dump: String, ops: Set<String>, fromTime: Long, exclusions: MonitoringExclusions): List<JSONObject> =
        AppOpsHistoryTable.read(dump, AppOpsHistoryTable.DISCRETE)
            .filter { it.op in ops && it.time >= fromTime && (it.accesses > 0 || it.duration > 0) }
            .filterNot { exclusions.hides(it.uid, it.pkg) }
            // The system can emit separate rows for starting and finishing an access.
            .groupBy { AccessKey(it.uid, it.pkg, it.op, it.attr, it.time) }
            .values.mapNotNull { rows ->
                val row = rows.maxBy { it.duration }
                val count = rows.maxOf { it.accesses }
                val durationEnd = row.time + row.duration
                if (exclusions.blocks(row.uid, row.pkg, row.time, durationEnd)) return@mapNotNull null
                // A total duration for several accesses does not establish one continuous span.
                val end = if (count == 1) durationEnd else row.time
                JSONObject().put("kind", "history").put("t", row.time).put("end", end)
                    .put("op", row.op).put("uid", row.uid).put("pkg", row.pkg).put("attr", row.attr)
                    .put("state", row.state).put("via", row.via).put("count", count.coerceAtLeast(1))
            }.sortedBy { it.getLong("t") }

    /** Index into an immutable dump; a page can end within a timestamp without losing any rows. */
    fun page(rows: List<JSONObject>, offset: Int, max: Int): JSONObject {
        require(offset in 0..rows.size && max > 0)
        var next = offset
        var chars = 0
        val events = JSONArray()
        while (next < rows.size && events.length() < max) {
            val row = rows[next]
            chars += row.toString().length + 1
            if (chars > MAX_PAGE_CHARS) {
                check(next > offset) { "A discrete access exceeds the page size" }
                break
            }
            events.put(row)
            next++
        }
        return JSONObject().put("status", STATUS_OK).put("events", events).put("next", next).put("more", next < rows.size)
    }

    /**
     * A page that carries no events because the read did not produce a complete answer. [status]
     * says which case this is: an unsupported phone, a failed read, or an incomplete one.
     */
    fun unavailable(status: String, reason: String, offset: Int): String =
        JSONObject().put("status", status).put("reason", reason)
            .put("events", JSONArray()).put("next", offset).put("more", false).toString()

    private const val MAX_PAGE_CHARS = 200_000

}
