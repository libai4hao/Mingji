// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.coverageFrom
import com.libai4hao.mingji.probe.ProbeProtocol
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TreeMap

/**
 * Per-local-day observation coverage, kept for months beyond the 30-day detail window like
 * [DailyAgg]: how long the monitor covered each day, how much of that time call tracing and
 * per-connection byte counting were on, and how many collection gaps were noted that day.
 *
 * A day's numbers come from its notes, which are pruned after 30 days, so they cannot be worked out
 * again later. [compute] is pure and works on the notes as they are; [dueRows] decides what one pass
 * may write over and what must be left alone.
 */
object DayCoverage {
    /** Kept as long as the daily totals it is read with; [MingjiStorage.pruneDaily] drops both. */
    const val KEEP_DAYS = DailyAgg.KEEP_DAYS

    data class Row(
        val day: String, val coveredMs: Long, val callsMs: Long, val bytesMs: Long,
        val traceGaps: Int, val procGaps: Int, val lostEvents: Long, val computedAt: Long
    )

    /** One stretch of a session over which the same collection profile was in effect. */
    private class Segment(val from: Long, val to: Long, val profile: CollectionProfile)

    private class Acc {
        var covered = 0L
        var calls = 0L
        var bytes = 0L
        var traceGaps = 0
        var procGaps = 0
        var lost = 0L
    }

    /**
     * The days the notes say something about, oldest first. [events] are the monitor's notes in time
     * order for the whole span the sessions reach ([Coverage.MAX_GAP_MS] before the first start up
     * to [now]); [profileBefore] is the last collection note at or before that span, null when none.
     *
     * Gap notes are counted on the local day of the note: a trace or process-start gap is noted when
     * it is found, and a lost-records note is written when the loss is found (or when the first note
     * after it arrives). The durations behind them are not recorded, so none are guessed here.
     */
    fun compute(
        sessions: List<MingjiStore.Session>,
        events: List<MingjiStore.MonitorEvent>,
        profileBefore: MingjiStore.MonitorEvent?,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        computedAt: Long = now
    ): List<Row> {
        val sorted = events.sortedBy { it.t }
        val notes = sorted.filter { it.state == ProbeProtocol.COLLECTION_CHANGED }
        val days = TreeMap<String, Acc>()
        fun of(day: String) = days.getOrPut(day) { Acc() }
        for (s in sessions) {
            val until = s.end ?: now
            if (until <= s.start) continue
            val result = coverageFrom(s, now, sorted)
            val segments = profileSegments(s.start, until, profileBefore, notes)
            for (span in result.spans) {
                val a = span.first
                val b = span.last
                if (b <= a) continue
                forEachDaySlice(a, b, zone) { day, from, to -> of(day).covered += to - from }
                for (seg in segments) {
                    if (!seg.profile.callTracing && !seg.profile.packets) continue
                    val i = maxOf(a, seg.from)
                    val j = minOf(b, seg.to)
                    if (j <= i) continue
                    forEachDaySlice(i, j, zone) { day, from, to ->
                        val acc = of(day)
                        if (seg.profile.callTracing) acc.calls += to - from
                        if (seg.profile.packets) acc.bytes += to - from
                    }
                }
            }
        }
        val firstStart = sessions.minOfOrNull { it.start }
        if (firstStart != null) {
            for (e in sorted) {
                if (e.t < firstStart) continue
                when (e.state) {
                    ProbeProtocol.TRACE_GAP -> of(DailyAgg.dayOf(e.t, zone)).traceGaps++
                    ProbeProtocol.PROC_GAP -> of(DailyAgg.dayOf(e.t, zone)).procGaps++
                    "lost" -> of(DailyAgg.dayOf(e.t, zone)).lost += e.reason?.toLongOrNull() ?: 0L
                }
            }
        }
        return days.map { (day, acc) ->
            Row(day, acc.covered, acc.calls, acc.bytes, acc.traceGaps, acc.procGaps, acc.lost, computedAt)
        }
    }

    /**
     * What one pass writes, oldest first. Days after [cutoffDay] still have their notes: they are
     * written afresh every time, a zero row included for a day with no monitoring. Days at or before
     * [cutoffDay] may be missing notes an earlier prune took, so a day already on record is frozen
     * (it is never recomputed smaller), and a day without a row is added only when the notes still
     * held say something about it. Days before the first computed one have no data: no row, not zero.
     */
    fun dueRows(
        computed: List<Row>, existing: Set<String>, cutoffDay: String, today: String, computedAt: Long
    ): List<Row> {
        val first = computed.firstOrNull()?.day ?: return emptyList()
        val byDay = computed.associateBy { it.day }
        val last = LocalDate.parse(today)
        val out = ArrayList<Row>()
        var date = LocalDate.parse(first)
        while (!date.isAfter(last)) {
            val day = date.toString()
            val row = byDay[day]
            when {
                day > cutoffDay -> out += row?.copy(computedAt = computedAt)
                    ?: Row(day, 0L, 0L, 0L, 0, 0, 0L, computedAt)
                day !in existing && row != null -> out += row.copy(computedAt = computedAt)
            }
            date = date.plusDays(1)
        }
        return out
    }

    /**
     * The collection profile in effect over [from]..[to]: [before] is the last collection note at or
     * before the span the notes were read for, [notes] the collection notes in time order. A note at
     * or before [from] applies from [from]; one at exactly [to] starts its own stretch at [to] and
     * covers no time here.
     */
    private fun profileSegments(
        from: Long, to: Long, before: MingjiStore.MonitorEvent?, notes: List<MingjiStore.MonitorEvent>
    ): List<Segment> {
        if (to <= from) return emptyList()
        var profile = CollectionProfile.ofId(before?.takeIf { it.state == ProbeProtocol.COLLECTION_CHANGED }?.reason)
        var cursor = from
        val out = ArrayList<Segment>()
        for (e in notes) {
            if (e.t > to) break
            if (e.t <= from) {
                profile = CollectionProfile.ofId(e.reason)
                continue
            }
            if (e.t > cursor) out += Segment(cursor, e.t, profile)
            profile = CollectionProfile.ofId(e.reason)
            cursor = e.t
        }
        if (to > cursor) out += Segment(cursor, to, profile)
        return out
    }

    /** Hands [from]..[to] over in local-day pieces, so a stretch across midnight or a 25-hour day adds up. */
    private inline fun forEachDaySlice(from: Long, to: Long, zone: ZoneId, each: (String, Long, Long) -> Unit) {
        var a = from
        while (a < to) {
            val date = Instant.ofEpochMilli(a).atZone(zone).toLocalDate()
            val next = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val end = minOf(to, next)
            each(date.toString(), a, end)
            a = end
        }
    }
}