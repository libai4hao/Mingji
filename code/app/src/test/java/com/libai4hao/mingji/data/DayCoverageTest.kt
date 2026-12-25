// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.ProbeProtocol
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DayCoverageTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val minute = 60_000L

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, zone: ZoneId = shanghai): Long =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone).toInstant().toEpochMilli()

    private fun session(start: Long, end: Long?) = MingjiStore.Session(1, start, end)
    private fun alive(t: Long) = MingjiStore.MonitorEvent(t, "alive", null)
    private fun note(t: Long, state: String, reason: String? = null) = MingjiStore.MonitorEvent(t, state, reason)
    private fun gap(t: Long, until: Long, state: String, reason: String? = null) = MingjiStore.MonitorEvent(t, state, reason, until)
    private fun row(day: String, covered: Long) = DayCoverage.Row(day, covered, 0, 0, 0, 0, 0, 0, 0)

    /** A start note, heartbeats every five minutes and a stop note: the monitor ran the whole time. */
    private fun ran(start: Long, end: Long): List<MingjiStore.MonitorEvent> = buildList {
        add(note(start, "start"))
        var t = start + 5 * minute
        while (t < end) { add(alive(t)); t += 5 * minute }
        add(note(end, "stop"))
    }

    @Test fun aStretchAcrossMidnightSplitsByLocalDay() {
        val start = at(2023, 11, 15, 23, 30)
        val end = start + 40 * minute
        val rows = DayCoverage.compute(listOf(session(start, end)), ran(start, end), null, now = end + minute, zone = shanghai)
        assertEquals(listOf("2023-11-15", "2023-11-16"), rows.map { it.day })
        assertEquals(30 * minute, rows[0].coveredMs)
        assertEquals(10 * minute, rows[1].coveredMs)
    }

    @Test fun profileChangesCutCallsAndBytesInsideCoveredTime() {
        val start = at(2023, 11, 15, 10, 0)
        val end = start + 60 * minute
        val events = ran(start, end) + listOf(
            note(start + 20 * minute, ProbeProtocol.COLLECTION_CHANGED, CollectionProfile.SAVER.id),
            note(start + 40 * minute, ProbeProtocol.COLLECTION_CHANGED, CollectionProfile.STANDARD.id)
        )
        val row = DayCoverage.compute(listOf(session(start, end)), events, null, now = end, zone = shanghai).single()
        assertEquals(60 * minute, row.coveredMs)
        // Full for the first 20 minutes, then saver (neither on), then standard (calls only).
        assertEquals(40 * minute, row.callsMs)
        assertEquals(20 * minute, row.bytesMs)
    }

    @Test fun aProfileNoteBeforeTheWindowDecidesWhatWasCollected() {
        val start = at(2023, 11, 15, 10, 0)
        val end = start + 30 * minute
        val before = note(start - 30 * minute, ProbeProtocol.COLLECTION_CHANGED, CollectionProfile.SAVER.id)
        val row = DayCoverage.compute(listOf(session(start, end)), ran(start, end), before, now = end, zone = shanghai).single()
        assertEquals(30 * minute, row.coveredMs)
        assertEquals(0L, row.callsMs)
        assertEquals(0L, row.bytesMs)
    }

    @Test fun gapAndLostNotesAreCountedOnTheDayOfTheNote() {
        val start = at(2023, 11, 15, 23, 0)
        val end = at(2023, 11, 16, 0, 10)
        val events = buildList {
            add(note(start, "start"))
            var t = start + 5 * minute
            while (t <= end) { add(alive(t)); t += 5 * minute }
            add(note(start + 50 * minute, ProbeProtocol.TRACE_GAP, "binder"))
            add(note(start + 61 * minute, ProbeProtocol.PROC_GAP))
            add(note(start + 62 * minute, ProbeProtocol.PROC_GAP))
            add(note(start + 65 * minute, "lost", "5"))
            add(note(end, "stop"))
        }.sortedBy { it.t }
        val rows = DayCoverage.compute(listOf(session(start, end)), events, null, now = end, zone = shanghai)
        assertEquals(listOf("2023-11-15", "2023-11-16"), rows.map { it.day })
        val day1 = rows[0]
        val day2 = rows[1]
        assertEquals(60 * minute, day1.coveredMs)
        assertEquals(1, day1.traceGaps)
        assertEquals(0, day1.procGaps)
        assertEquals(0L, day1.lostEvents)
        assertEquals(10 * minute, day2.coveredMs)
        assertEquals(0, day2.traceGaps)
        assertEquals(2, day2.procGaps)
        assertEquals(5L, day2.lostEvents)
    }

    @Test fun aTraceGapAddsItsStretchInsideCoveredTimeAndSplitsAtMidnight() {
        val start = at(2023, 11, 15, 23, 50)
        val end = at(2023, 11, 16, 0, 20)
        val events = ran(start, end) + listOf(
            // A break from 23:55 to 00:05: counts on the 15th by its start, and its ten minutes split 5 + 5.
            gap(start + 5 * minute, start + 15 * minute, ProbeProtocol.TRACE_GAP, "trace read"),
            // A break whose stretch runs past the covered time: only the covered part (2 of 10 minutes) counts.
            gap(end - 2 * minute, end + 8 * minute, ProbeProtocol.TRACE_GAP, "trace gap")
        )
        val rows = DayCoverage.compute(listOf(session(start, end)), events, null, now = end, zone = shanghai)
        assertEquals(listOf("2023-11-15", "2023-11-16"), rows.map { it.day })
        assertEquals(5 * minute, rows[0].callsGapMs)
        assertEquals(7 * minute, rows[1].callsGapMs)
        assertEquals(1, rows[0].traceGaps)
        assertEquals(1, rows[1].traceGaps)
        // How much of the covered time calls were recorded: the 10 minutes of the 15th minus its 5-minute
        // break, and the 20 of the 16th minus its 7.
        assertEquals(5 * minute, rows[0].callsMs)
        assertEquals(13 * minute, rows[1].callsMs)

        // A process-start break and a trace break without a stretch add to the counts only.
        val day = at(2023, 11, 17, 10, 0)
        val plain = DayCoverage.compute(listOf(session(day, day + 30 * minute)), ran(day, day + 30 * minute) + listOf(
            gap(day + 5 * minute, day + 10 * minute, ProbeProtocol.PROC_GAP),
            note(day + 15 * minute, ProbeProtocol.TRACE_GAP, "trace lost"),
            note(day + 16 * minute, "lost", "2")
        ), null, now = day + 30 * minute, zone = shanghai).single()
        assertEquals(0L, plain.callsGapMs)
        assertEquals(1, plain.traceGaps)
        assertEquals(1, plain.procGaps)
    }

    @Test fun onlyBreaksInsideTimeTracingWasOnCount() {
        val start = at(2023, 11, 15, 10, 0)
        val end = start + 60 * minute
        val events = ran(start, end) + listOf(
            note(start + 20 * minute, ProbeProtocol.COLLECTION_CHANGED, CollectionProfile.SAVER.id),
            // One reaching in from before the start: only the covered 5 minutes count.
            gap(start - 10 * minute, start + 5 * minute, ProbeProtocol.TRACE_GAP, "trace read"),
            gap(start + 10 * minute, start + 15 * minute, ProbeProtocol.TRACE_GAP, "trace read"),
            // Under saver tracing was off on purpose; after the session no session covered it.
            gap(start + 30 * minute, start + 40 * minute, ProbeProtocol.TRACE_GAP, "trace gap"),
            gap(end + 10 * minute, end + 20 * minute, ProbeProtocol.TRACE_GAP, "trace read")
        )
        val row = DayCoverage.compute(listOf(session(start, end)), events, null, now = end + 30 * minute, zone = shanghai).single()
        assertEquals(60 * minute, row.coveredMs)
        // Full for the first 20 minutes: its 20 minutes minus the two 5-minute breaks are what was recorded.
        assertEquals(10 * minute, row.callsMs)
        assertEquals(10 * minute, row.bytesMs)
        assertEquals(10 * minute, row.callsGapMs)
        assertEquals(3, row.traceGaps)
    }

    @Test fun theHourRepeatedByADaylightSavingChangeStaysInsideItsDay() {
        val newYork = ZoneId.of("America/New_York")
        // 2023-11-05 is 25 hours long there: 00:30 EDT to midnight EST is 24 h 30 min.
        val start = at(2023, 11, 5, 0, 30, newYork)
        val end = at(2023, 11, 6, 0, 30, newYork)
        val events = buildList {
            add(note(start, "start"))
            var t = start + 5 * minute
            while (t <= end) { add(alive(t)); t += 5 * minute }
            add(note(end, "stop"))
        }
        val rows = DayCoverage.compute(listOf(session(start, end)), events, null, now = end, zone = newYork)
        assertEquals(listOf("2023-11-05", "2023-11-06"), rows.map { it.day })
        assertEquals((24 * 60 + 30) * minute, rows[0].coveredMs)
        assertEquals(30 * minute, rows[1].coveredMs)
    }

    @Test fun daysInsideTheDetailWindowAreRewrittenAndEmptyOnesBecomeZero() {
        val computed = listOf(row("2023-11-12", 100), row("2023-11-13", 200))
        val rows = DayCoverage.dueRows(computed, setOf("2023-11-13"), cutoffDay = "2023-11-13", today = "2023-11-15", computedAt = 999)
        // 11-12 is before the cutoff but has no row yet and the notes still speak for it: added.
        // 11-13 already has a row and is frozen; 11-14 and 11-15 are after the cutoff: zero, not missing.
        assertEquals(listOf("2023-11-12", "2023-11-14", "2023-11-15"), rows.map { it.day })
        assertEquals(100L, rows[0].coveredMs)
        assertEquals(0L, rows[1].coveredMs)
        assertEquals(999L, rows[1].computedAt)
        // With 11-12 already on record too, a frozen day is never written over even though this pass read another value.
        val frozen = DayCoverage.dueRows(computed, setOf("2023-11-12", "2023-11-13"), "2023-11-13", "2023-11-15", 999)
        assertEquals(listOf("2023-11-14", "2023-11-15"), frozen.map { it.day })
        // A frozen day with neither a row nor notes stays unknown rather than becoming zero.
        val unknown = DayCoverage.dueRows(listOf(row("2023-11-12", 100)), emptySet(), "2023-11-13", "2023-11-15", 999)
        assertEquals(listOf("2023-11-12", "2023-11-14", "2023-11-15"), unknown.map { it.day })
        // Nothing computed, nothing written.
        assertTrue(DayCoverage.dueRows(emptyList(), emptySet(), "2023-11-13", "2023-11-15", 999).isEmpty())
    }
}