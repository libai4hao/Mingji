// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * The tracer starts each Perfetto session a fixed time after the previous one started, so the
 * boundary between two sessions keeps its overlap however long draining and reading take. These
 * tests drive the same arithmetic the tracer thread runs over a virtual clock.
 */
class PerfettoScheduleTest {
    @Test fun nextStartIsCountedFromTheSessionStart() {
        val started = 1_000_000L
        assertEquals(28_000L, PerfettoTracer.nextStartDelayMs(started, started))
        assertEquals(500L, PerfettoTracer.nextStartDelayMs(started, started + 27_500))
        assertEquals(0L, PerfettoTracer.nextStartDelayMs(started, started + 28_000))
        assertEquals(0L, PerfettoTracer.nextStartDelayMs(started, started + 80_000))
    }

    @Test fun scheduleFromTheSessionStartNeverLeavesAGap() {
        // Virtual clock: a session launched at S starts tracing at S + STARTUP, ends at S + STARTUP +
        // SESSION_MS + exit delay; finish() returns parse time after that, and the next one is due at S + 28 s.
        val random = Random(7)
        var start = 0L
        var finishedAt = 0L
        repeat(200) {
            val exitDelayMs = 100L + random.nextInt(1_400)    // e: 0.1–1.5 s
            val parseMs = 50L + random.nextInt(1_950)         // p: 0.05–2.0 s
            val end = start + STARTUP_MS + PerfettoTracer.SESSION_MS + exitDelayMs
            val due = start + PerfettoTracer.SESSION_MS - PerfettoTracer.OVERLAP_MS
            val nextStart = maxOf(due, finishedAt)
            assertTrue("a gap of ${nextStart - end} ms after ${it + 1} sessions", nextStart <= end)
            finishedAt = maxOf(end, nextStart) + parseMs
            start = nextStart
        }
    }

    @Test fun waitingFromTheFinishTimeLeavesGaps() {
        // The rule the tracer used before: wait 28 s from whenever the last finish() returned. The
        // same clock and delays reproduce the blind stretches, so the test above could fail for them.
        val random = Random(7)
        var start = 0L
        var finishedAt = 0L
        var gaps = 0
        repeat(200) {
            val exitDelayMs = 100L + random.nextInt(1_400)
            val parseMs = 50L + random.nextInt(1_950)
            val end = start + STARTUP_MS + PerfettoTracer.SESSION_MS + exitDelayMs
            val nextStart = finishedAt + PerfettoTracer.SESSION_MS - PerfettoTracer.OVERLAP_MS
            if (PerfettoTracer.isTraceGap(end, nextStart)) gaps++
            finishedAt = maxOf(end, nextStart) + parseMs
            start = nextStart
        }
        assertTrue("the old rule should show blind stretches, found $gaps", gaps > 0)
    }

    @Test fun aSlowParseStartsTheNextSessionAtOnceAndStillOverlaps() {
        // Session 1 is drained while session 2 (started at 28 s) runs. Parsing takes 27 s, so finish(1)
        // returns at 57.25 s, past session 3's due time (56 s): the wait is zero, not negative.
        val firstEnd = STARTUP_MS + PerfettoTracer.SESSION_MS + 200L
        val secondStarted = PerfettoTracer.SESSION_MS - PerfettoTracer.OVERLAP_MS
        val finishedAt = firstEnd + 27_000L
        assertEquals(0L, PerfettoTracer.nextStartDelayMs(secondStarted, finishedAt))
        // Session 3 starts at once; session 2 still runs until 58.25 s, so about a second overlaps.
        val secondEnd = secondStarted + STARTUP_MS + PerfettoTracer.SESSION_MS + 200L
        assertFalse(PerfettoTracer.isTraceGap(secondEnd, finishedAt))
    }

    @Test fun onlyARealGapPastTheToleranceIsNoted() {
        val eof = 10_000L
        assertFalse(PerfettoTracer.isTraceGap(eof, eof - 2_000L))       // the usual 2 s overlap
        assertFalse(PerfettoTracer.isTraceGap(eof, eof))                // touching
        assertFalse(PerfettoTracer.isTraceGap(eof, eof + PerfettoTracer.GAP_TOLERANCE_MS))
        assertTrue(PerfettoTracer.isTraceGap(eof, eof + PerfettoTracer.GAP_TOLERANCE_MS + 1))
    }

    @Test fun theWallTimeOfAUptimeReadingLiesTheSameDistanceBack() {
        // A trace that ended 1.2 s ago on the uptime clock ended 1.2 s ago on the wall clock too.
        val nowUptime = 9_000_000L
        val now = 1_700_000_000_000L
        assertEquals(now - 1_200L, PerfettoTracer.wallAt(nowUptime - 1_200L, nowUptime, now))
        assertEquals(now, PerfettoTracer.wallAt(nowUptime, nowUptime, now))
    }

    private companion object {
        /** Launch and configuration write before Perfetto's own duration timer starts. */
        const val STARTUP_MS = 50L
    }
}