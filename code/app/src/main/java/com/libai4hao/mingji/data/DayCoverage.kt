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
 * per-connection byte counting were on, how long call tracing was broken inside covered time, and
 * how many collection gaps were noted that day.
 *
 * How a stretch of the record is told apart — monitored or not, which source was collected under the
 * profile in effect, whether its collector broke — is [ObservationQuality]'s answer, walked once over
 * the whole span the sessions reach and then cut at local midnights: covered time is the model's
 * ACCESS source, call tracing and byte counting its CALLS and BYTES sources where
 * [ObservationQuality.Status.OK], and the time call tracing was broken the stretches of
 * [ObservationQuality.Quality.traceGapSpans] (inside time the profile had tracing on). A day's numbers come from its
 * notes, which are pruned after 30 days, so they cannot be worked out again later; [compute] is
 * pure and works on the notes as they are, and [dueRows] decides what one pass may write over and
 * what must be left alone.
 */
object DayCoverage {
    /** Kept as long as the daily totals it is read with; [MingjiStorage.pruneDaily] drops both. */
    const val KEEP_DAYS = DailyAgg.KEEP_DAYS

    /**
     * Version of the calculation that fills a row. Rows written before this column existed read as
     * 1; rows worked out now carry 2, so frozen rows of two formulas can be told apart.
     */
    const val RULE_VERSION = 2

    data class Row(
        val day: String, val coveredMs: Long, val callsMs: Long, val bytesMs: Long, val callsGapMs: Long,
        val traceGaps: Int, val procGaps: Int, val lostEvents: Long, val computedAt: Long,
        val ruleVersion: Int = RULE_VERSION
    )

    private class Acc {
        var covered = 0L
        var calls = 0L
        var bytes = 0L
        var callsGap = 0L
        var traceGaps = 0
        var procGaps = 0
        var lost = 0L
    }

    /**
     * The days the notes say something about, oldest first. [events] are the monitor's notes in time
     * order for the whole span the sessions reach ([Coverage.MAX_GAP_MS] before the first start up
     * to [now]); [profileBefore] is the last collection note at or before that span, null when none.
     *
     * Gap notes are counted on the local day of the note's start: a trace or process-start gap is
     * noted with its stretch (protocol 42), and a lost-records note is written when the loss is found
     * (or when the first note after it arrives). Only call-tracing breaks whose stretch is known
     * have a duration here: their stretches inside covered time go to `callsGapMs`, cut at local
     * midnights; a break without a stretch (older notes, ftrace loss, write or stop failures) is
     * counted but adds no time.
     */
    fun compute(
        sessions: List<MingjiStore.Session>,
        events: List<MingjiStore.MonitorEvent>,
        profileBefore: MingjiStore.MonitorEvent?,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        computedAt: Long = now
    ): List<Row> {
        if (sessions.isEmpty()) return emptyList()
        val sorted = events.sortedBy { it.t }
        val firstStart = sessions.minOf { it.start }
        val lastEnd = sessions.maxOf { it.end ?: now }
        if (lastEnd <= firstStart) return emptyList()
        val coverage = sessions.filter { (it.end ?: now) > it.start }.flatMap { coverageFrom(it, now, sorted).spans }
        // The collection note in effect at the first start: the latest one among the notes read, else
        // the one looked up before them.
        val before = sorted.lastOrNull { it.state == ProbeProtocol.COLLECTION_CHANGED && it.t <= firstStart } ?: profileBefore
        val quality = ObservationQuality.over(firstStart, lastEnd, coverage, before, sorted)
        val days = TreeMap<String, Acc>()
        fun of(day: String) = days.getOrPut(day) { Acc() }
        for (span in quality.spans) {
            if (span.status != ObservationQuality.Status.OK) continue
            when (span.source) {
                ObservationQuality.Source.ACCESS ->
                    forEachDaySlice(span.from, span.to, zone) { day, from, to -> of(day).covered += to - from }
                ObservationQuality.Source.CALLS ->
                    forEachDaySlice(span.from, span.to, zone) { day, from, to -> of(day).calls += to - from }
                ObservationQuality.Source.BYTES ->
                    forEachDaySlice(span.from, span.to, zone) { day, from, to -> of(day).bytes += to - from }
                else -> {}
            }
        }
        for (span in quality.traceGapSpans) {
            forEachDaySlice(span.first, span.last, zone) { day, from, to -> of(day).callsGap += to - from }
        }
        for (e in sorted) {
            if (e.t < firstStart) continue
            when (e.state) {
                ProbeProtocol.TRACE_GAP -> of(DailyAgg.dayOf(e.t, zone)).traceGaps++
                ProbeProtocol.PROC_GAP -> of(DailyAgg.dayOf(e.t, zone)).procGaps++
                "lost" -> of(DailyAgg.dayOf(e.t, zone)).lost += e.reason?.toLongOrNull() ?: 0L
            }
        }
        return days.map { (day, acc) ->
            Row(day, acc.covered, acc.calls, acc.bytes, acc.callsGap, acc.traceGaps, acc.procGaps, acc.lost, computedAt)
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
                    ?: Row(day, 0L, 0L, 0L, 0L, 0, 0, 0L, computedAt)
                day !in existing && row != null -> out += row.copy(computedAt = computedAt)
            }
            date = date.plusDays(1)
        }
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