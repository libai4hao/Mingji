// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.data.ObservationQuality.Source
import com.libai4hao.mingji.data.ObservationQuality.Span
import com.libai4hao.mingji.data.ObservationQuality.Status
import com.libai4hao.mingji.probe.ProbeProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * The observation quality model: what each source of observation was over a window, from the
 * stretches monitoring sessions covered and the monitor's notes. The first block checks the model
 * itself, the second that it tells the same as the whole-window walk [CollectionGaps] used to do
 * wherever the whole window was watched.
 */
class ObservationQualityTest {
    private fun profile(t: Long, id: String) = MingjiStore.MonitorEvent(t, ProbeProtocol.COLLECTION_CHANGED, id)
    private fun note(t: Long, state: String, reason: String? = null) = MingjiStore.MonitorEvent(t, state, reason)
    private fun gap(t: Long, until: Long, state: String, reason: String? = null) = MingjiStore.MonitorEvent(t, state, reason, until)

    private fun over(
        from: Long, to: Long, coverage: List<LongRange>,
        before: MingjiStore.MonitorEvent?, notes: List<MingjiStore.MonitorEvent>
    ) = ObservationQuality.over(from, to, coverage, before, notes)

    private fun of(q: ObservationQuality.Quality, source: Source) = q.spans.filter { it.source == source }

    /** Every source is told over the whole window, with no hole and with neighbours of different status joined. */
    private fun assertTiles(q: ObservationQuality.Quality, from: Long, to: Long) {
        for (source in Source.entries) {
            val spans = of(q, source)
            assertEquals("$source starts at $from", from, spans.first().from)
            assertEquals("$source ends at $to", to, spans.last().to)
            for (i in 1 until spans.size) {
                assertEquals("$source has no hole", spans[i - 1].to, spans[i].from)
                assertTrue("$source joins equal neighbours", spans[i - 1].status != spans[i].status)
            }
            for (span in spans) assertTrue("$source span is not empty", span.to > span.from)
        }
        assertEquals("sources in order", Source.entries, q.spans.map { it.source }.distinct())
    }

    // the model itself

    @Test
    fun aWatchedWindowWithNoNotesIsOkForEverySource() {
        val q = over(0, 1_000, listOf(0L..1_000L), null, emptyList())
        assertEquals(Source.entries.size, q.spans.size)
        for (source in Source.entries) assertEquals(listOf(Span(source, 0, 1_000, Status.OK)), of(q, source))
        assertTiles(q, 0, 1_000)
        assertEquals(1_000L, q.watched(0, 1_000))
        assertFalse(q.leftOut)
        assertEquals(0, q.traceGaps)
        assertEquals(0, q.procGaps)
    }

    @Test
    fun stretchesNoMonitoringSessionCoveredAreOffForEverySource() {
        val q = over(0, 1_000, listOf(100L..300L, 500L..700L), null, emptyList())
        for (source in Source.entries) assertEquals(listOf(
            Span(source, 0, 100, Status.OFF), Span(source, 100, 300, Status.OK), Span(source, 300, 500, Status.OFF),
            Span(source, 500, 700, Status.OK), Span(source, 700, 1_000, Status.OFF)
        ), of(q, source))
        assertTiles(q, 0, 1_000)
        assertEquals(400L, q.watched(0, 1_000))
    }

    @Test
    fun aProfileLeavingSourcesOutIsAGapOnlyWhileTheMonitorWatched() {
        val q = over(0, 1_000, listOf(0L..1_000L), profile(-10, "saver"), listOf(profile(500, "standard")))
        // Saver (no tracing, no bytes) for the first half, standard (tracing only) for the second.
        assertEquals(listOf(Span(Source.CALLS, 0, 500, Status.GAP), Span(Source.CALLS, 500, 1_000, Status.OK)), of(q, Source.CALLS))
        assertEquals(listOf(Span(Source.BYTES, 0, 1_000, Status.GAP)), of(q, Source.BYTES))
        for (source in listOf(Source.ACCESS, Source.CONNECTIONS, Source.PROCESS_STARTS)) {
            assertEquals(listOf(Span(source, 0, 1_000, Status.OK)), of(q, source))
        }
        assertTiles(q, 0, 1_000)
        assertTrue(q.missing(Source.CALLS))
        assertTrue(q.missing(Source.BYTES))
        assertTrue(q.leftOut)
        assertFalse(q.unsure(Source.CALLS))
        assertEquals(1_000L, q.watched(0, 1_000))
    }

    @Test
    fun aSwitchBackToEverythingStillLeavesTheEarlierGapInTheWindow() {
        val q = over(0, 1_000, listOf(0L..1_000L), profile(-10, "saver"), listOf(profile(500, "full")))
        assertEquals(listOf(Span(Source.CALLS, 0, 500, Status.GAP), Span(Source.CALLS, 500, 1_000, Status.OK)), of(q, Source.CALLS))
        assertEquals(listOf(Span(Source.BYTES, 0, 500, Status.GAP), Span(Source.BYTES, 500, 1_000, Status.OK)), of(q, Source.BYTES))
        assertTrue(q.leftOut)
    }

    @Test
    fun aProfileSwitchOutsideMonitoredTimeIsNoGap() {
        // Full while the monitor ran, then the user picked saver after monitoring stopped: nothing was collected
        // either way, so the profile left nothing out that was being watched.
        val q = over(0, 1_000, listOf(0L..100L), profile(-10, "full"), listOf(profile(500, "saver")))
        assertEquals(listOf(Span(Source.CALLS, 0, 100, Status.OK), Span(Source.CALLS, 100, 1_000, Status.OFF)), of(q, Source.CALLS))
        assertEquals(listOf(Span(Source.BYTES, 0, 100, Status.OK), Span(Source.BYTES, 100, 1_000, Status.OFF)), of(q, Source.BYTES))
        assertFalse(q.leftOut)
        assertTiles(q, 0, 1_000)

        // One more monitored minute under saver does make it a gap, and only over that minute.
        val watched = over(0, 1_000, listOf(0L..100L, 600L..660L), profile(-10, "full"), listOf(profile(500, "saver")))
        assertEquals(listOf(
            Span(Source.CALLS, 0, 100, Status.OK), Span(Source.CALLS, 100, 600, Status.OFF),
            Span(Source.CALLS, 600, 660, Status.GAP), Span(Source.CALLS, 660, 1_000, Status.OFF)
        ), of(watched, Source.CALLS))
        assertTrue(watched.missing(Source.CALLS))
        assertTrue(watched.missing(Source.BYTES))
    }

    @Test
    fun aProfileThisBuildDoesNotKnowLeavesCallsAndBytesUnsureButNowhereElse() {
        val q = over(0, 1_000, listOf(0L..1_000L), profile(-10, "battery"), emptyList())
        assertEquals(listOf(Span(Source.CALLS, 0, 1_000, Status.UNKNOWN)), of(q, Source.CALLS))
        assertEquals(listOf(Span(Source.BYTES, 0, 1_000, Status.UNKNOWN)), of(q, Source.BYTES))
        for (source in listOf(Source.ACCESS, Source.CONNECTIONS, Source.PROCESS_STARTS)) {
            assertEquals(listOf(Span(source, 0, 1_000, Status.OK)), of(q, source))
        }
        assertFalse(q.missing(Source.CALLS))
        assertTrue(q.unsure(Source.CALLS))
        assertTrue(q.unsure(Source.BYTES))
        assertFalse(q.leftOut)
        assertEquals(1_000L, q.watched(0, 1_000))

        // A note naming it inside the window switches to unsure from its time on.
        val inside = over(0, 1_000, listOf(0L..1_000L), profile(-10, "full"), listOf(profile(500, "battery")))
        assertEquals(listOf(Span(Source.CALLS, 0, 500, Status.OK), Span(Source.CALLS, 500, 1_000, Status.UNKNOWN)), of(inside, Source.CALLS))
        assertTrue(inside.unsure(Source.BYTES))
    }

    @Test
    fun aNoteAtTheStartOrTheEndSwitchesNothingInside() {
        // A note at the window's first moment is not inside it: the profile in effect at the start comes as the
        // note at or before the start, so a later note is only seen from its own time on.
        val atStart = over(0, 1_000, listOf(0L..1_000L), profile(-10, "saver"), listOf(profile(0, "full")))
        assertEquals(listOf(Span(Source.CALLS, 0, 1_000, Status.GAP)), of(atStart, Source.CALLS))

        // A note exactly at the end starts at the end and covers no time in the window.
        val atEnd = over(0, 1_000, listOf(0L..1_000L), profile(-10, "full"), listOf(profile(1_000, "saver")))
        assertEquals(listOf(Span(Source.CALLS, 0, 1_000, Status.OK)), of(atEnd, Source.CALLS))
        assertFalse(atEnd.leftOut)
    }

    @Test
    fun notesInAnyOrderAndOverlappingCoverageAreHandled() {
        val q = over(0, 1_000, listOf(500L..800L, 0L..600L, 300L..400L), profile(-10, "full"),
            listOf(profile(800, "saver"), profile(200, "standard"), profile(500, "full")))
        // Coverage 0..800 (three overlapping stretches joined), not watched after; bytes off under standard and saver.
        assertEquals(listOf(
            Span(Source.BYTES, 0, 200, Status.OK), Span(Source.BYTES, 200, 500, Status.GAP),
            Span(Source.BYTES, 500, 800, Status.OK), Span(Source.BYTES, 800, 1_000, Status.OFF)
        ), of(q, Source.BYTES))
        assertEquals(listOf(
            Span(Source.CALLS, 0, 800, Status.OK), Span(Source.CALLS, 800, 1_000, Status.OFF)
        ), of(q, Source.CALLS))
        assertTiles(q, 0, 1_000)
        assertEquals(800L, q.watched(0, 1_000))
    }

    @Test
    fun coverageOutsideTheWindowIsCutAway() {
        val q = over(200, 800, listOf(0L..400L, 600L..2_000L), null, emptyList())
        for (source in Source.entries) assertEquals(listOf(
            Span(source, 200, 400, Status.OK), Span(source, 400, 600, Status.OFF), Span(source, 600, 800, Status.OK)
        ), of(q, source))
        assertTiles(q, 200, 800)
        assertEquals(400L, q.watched(0, 1_000))
    }

    @Test
    fun gapNotesWhoseStretchIsUndelimitedAreCountedApartAndNeverDrawn() {
        val notes = listOf(
            note(0, ProbeProtocol.TRACE_GAP, "trace read"),    // at the window's first moment: not inside
            note(500, ProbeProtocol.TRACE_GAP, "trace lost"),
            note(600, ProbeProtocol.PROC_GAP),
            note(700, ProbeProtocol.PROC_GAP),
            note(1_000, ProbeProtocol.TRACE_GAP, "trace start"), // at the end: inside
            note(200, "alive"), note(300, "lost", "5")
        )
        val q = over(0, 1_000, listOf(0L..1_000L), null, notes)
        assertEquals(2, q.traceGaps)
        assertEquals(2, q.procGaps)
        // No note of a gap makes the calls or starts around it look different: they are not spans.
        for (source in Source.entries) assertEquals(listOf(Span(source, 0, 1_000, Status.OK)), of(q, source))
    }

    @Test
    fun anEmptyOrInvertedWindowHasNoSpans() {
        assertEquals(ObservationQuality.NONE, over(1_000, 1_000, listOf(0L..2_000L), null, emptyList()))
        assertEquals(ObservationQuality.NONE, over(1_000, 500, listOf(0L..2_000L), null, emptyList()))
        assertTrue(ObservationQuality.NONE.spans.isEmpty())
        assertFalse(ObservationQuality.NONE.leftOut)
    }

    @Test
    fun watchedCountsTheCoveredTimeInsideTheStretchAsked() {
        val q = over(0, 1_000, listOf(100L..300L, 500L..700L), null, emptyList())
        assertEquals(400L, q.watched(0, 1_000))
        assertEquals(200L, q.watched(150, 550))
        assertEquals(100L, q.watched(250, 550))
        assertEquals(0L, q.watched(350, 450))
        assertEquals(0L, q.watched(500, 500))
        assertEquals(0L, q.watched(700, 600))
    }

    @Test
    fun aBreakWithItsStretchIsAGapOverThatStretchForTheSourcesItTakesWithIt() {
        // A trace that was not recorded loses the calls and the packet bytes; a process-start watch that
        // broke loses the starts; the access records and connection table are not touched by either.
        val notes = listOf(
            gap(200, 400, ProbeProtocol.TRACE_GAP, "trace read"),
            gap(700, 800, ProbeProtocol.PROC_GAP, "event log ended")
        )
        val q = over(0, 1_000, listOf(0L..1_000L), null, notes)
        for (source in listOf(Source.CALLS, Source.BYTES)) assertEquals(listOf(
            Span(source, 0, 200, Status.OK), Span(source, 200, 400, Status.GAP), Span(source, 400, 1_000, Status.OK)
        ), of(q, source))
        assertEquals(listOf(
            Span(Source.PROCESS_STARTS, 0, 700, Status.OK), Span(Source.PROCESS_STARTS, 700, 800, Status.GAP),
            Span(Source.PROCESS_STARTS, 800, 1_000, Status.OK)
        ), of(q, Source.PROCESS_STARTS))
        for (source in listOf(Source.ACCESS, Source.CONNECTIONS)) {
            assertEquals(listOf(Span(source, 0, 1_000, Status.OK)), of(q, source))
        }
        assertTiles(q, 0, 1_000)
        assertTrue(q.missing(Source.CALLS))
        assertTrue(q.missing(Source.BYTES))
        assertTrue(q.leftOut)
        assertTrue(q.missing(Source.PROCESS_STARTS))
        assertEquals(listOf(200L..400L), q.traceGapSpans)
        // The notes still count, as before.
        assertEquals(1, q.traceGaps)
        assertEquals(1, q.procGaps)
        assertEquals(1_000L, q.watched(0, 1_000))
    }

    @Test
    fun breaksAreCutByTheWindowAndCountOnlyWhileTracingWasOn() {
        // A break that starts before the window, one that runs past it, one under saver (tracing off
        // on purpose) and one in unmonitored time: only the stretches with tracing on are gap time.
        val notes = listOf(
            gap(-100, 100, ProbeProtocol.TRACE_GAP, "trace read"),
            gap(850, 1_400, ProbeProtocol.TRACE_GAP, "trace read"),
            gap(200, 300, ProbeProtocol.TRACE_GAP, "trace gap"),     // under saver
            gap(650, 700, ProbeProtocol.TRACE_GAP, "trace start"),   // under full, inside watched time
            gap(920, 980, ProbeProtocol.TRACE_GAP, "trace read")     // after monitoring stopped
        )
        val q = over(0, 1_000, listOf(0L..900L), profile(-10, "saver"),
            notes + listOf(profile(600, "full")))
        // Under saver calls and bytes are left out anyway; from 600 on they are on, gap where the trace broke.
        assertEquals(listOf(
            Span(Source.CALLS, 0, 600, Status.GAP), Span(Source.CALLS, 600, 650, Status.OK),
            Span(Source.CALLS, 650, 700, Status.GAP), Span(Source.CALLS, 700, 850, Status.OK),
            Span(Source.CALLS, 850, 900, Status.GAP), Span(Source.CALLS, 900, 1_000, Status.OFF)
        ), of(q, Source.CALLS))
        // The breaks are trace breaks: process starts are unaffected, and the off stretch stays off.
        assertEquals(listOf(
            Span(Source.PROCESS_STARTS, 0, 900, Status.OK), Span(Source.PROCESS_STARTS, 900, 1_000, Status.OFF)
        ), of(q, Source.PROCESS_STARTS))
        assertTiles(q, 0, 1_000)
        // Break time inside the window where tracing was on: the break under full (650..700) and the
        // clipped tail (850..900); not the lead-in or the saver break (tracing off) nor the off one.
        assertEquals(listOf(650L..700L, 850L..900L), q.traceGapSpans)
        assertEquals(4, q.traceGaps)
    }

    @Test
    fun aBreakUnderAProfileThisBuildDoesNotKnowIsStillAGapThere() {
        val q = over(0, 1_000, listOf(0L..1_000L), profile(-10, "battery"), listOf(gap(200, 400, ProbeProtocol.TRACE_GAP, "trace read")))
        // Unknown profile: unsure before and after; where the trace broke, calls and bytes are known to be missing.
        assertEquals(listOf(
            Span(Source.CALLS, 0, 200, Status.UNKNOWN), Span(Source.CALLS, 200, 400, Status.GAP),
            Span(Source.CALLS, 400, 1_000, Status.UNKNOWN)
        ), of(q, Source.CALLS))
        assertEquals(listOf(
            Span(Source.BYTES, 0, 200, Status.UNKNOWN), Span(Source.BYTES, 200, 400, Status.GAP),
            Span(Source.BYTES, 400, 1_000, Status.UNKNOWN)
        ), of(q, Source.BYTES))
        assertTrue(q.missing(Source.CALLS))
        assertTrue(q.unsure(Source.CALLS))
        // Whether tracing was on at all under that profile cannot be said, so no broken time is claimed.
        assertTrue(q.traceGapSpans.isEmpty())
    }

    @Test
    fun aBreakEndingWhereItStartsOrReachingNoWatchedTimeIsCountedOnly() {
        // until == t is no stretch; a note without until neither. Break outside watched time: no gap.
        val q = over(0, 1_000, listOf(0L..500L), null, listOf(
            gap(200, 200, ProbeProtocol.TRACE_GAP, "trace read"),
            gap(600, 700, ProbeProtocol.TRACE_GAP, "trace read")
        ))
        for (source in Source.entries) assertEquals(listOf(
            Span(source, 0, 500, Status.OK), Span(source, 500, 1_000, Status.OFF)
        ), of(q, source))
        assertTrue(q.traceGapSpans.isEmpty())
        assertEquals(2, q.traceGaps)
    }

    // against the whole-window walk CollectionGaps did before

    /**
     * The walk CollectionGaps.over did: over the window, taking the whole of it as watched, whether
     * call tracing or packet counting was off somewhere under the profile in effect.
     */
    private fun legacy(from: Long, to: Long, before: MingjiStore.MonitorEvent?, events: List<MingjiStore.MonitorEvent>): Pair<Boolean, Boolean> {
        if (to <= from) return false to false
        var calls = false
        var bytes = false
        var profile = CollectionProfile.ofId(before?.takeIf { it.state == ProbeProtocol.COLLECTION_CHANGED }?.reason)
        var cursor = from
        fun cover(next: CollectionProfile, until: Long) {
            if (until <= cursor) return
            if (!next.callTracing) calls = true
            if (!next.packets) bytes = true
            cursor = until
        }
        for (e in events.sortedBy { it.t }) {
            if (e.state != ProbeProtocol.COLLECTION_CHANGED || e.t <= from || e.t > to) continue
            cover(profile, e.t)
            profile = CollectionProfile.ofId(e.reason)
        }
        cover(profile, to)
        return calls to bytes
    }

    @Test
    fun theModelTellsTheSameAsTheWholeWindowWalkWhereverEverythingWasWatched() {
        fun missing(from: Long, to: Long, before: MingjiStore.MonitorEvent?, notes: List<MingjiStore.MonitorEvent>): Pair<Boolean, Boolean> {
            val q = over(from, to, listOf(from..to), before, notes)
            return q.missing(Source.CALLS) to q.missing(Source.BYTES)
        }
        // No note at all: everything was on, as before profiles existed.
        assertEquals(false to false, missing(0, 1_000, null, emptyList()))
        assertTrue(over(0, 1_000, listOf(0L..1_000L), null, emptyList()).spans.all { it.status == Status.OK })
        // A note before the window sets what was collected at its start.
        assertEquals(true to true, missing(1_000, 2_000, profile(500, "saver"), emptyList()))
        // Full for the first half, standard (no bytes) for the second.
        assertEquals(false to true, missing(0, 1_000, profile(-10, "full"), listOf(profile(500, "standard"))))
        // Saver first, everything on later: what the start left out still counts.
        assertEquals(true to true, missing(0, 1_000, profile(-10, "saver"), listOf(profile(500, "full"))))
        // A note exactly at the end covers no time; other notes are not profiles.
        assertEquals(false to false, missing(0, 1_000, profile(-10, "full"), listOf(profile(1_000, "saver"))))
        assertEquals(false to false, missing(0, 1_000, profile(-10, "full"), listOf(
            note(500, "alive"), note(600, ProbeProtocol.TRACE_GAP, "trace read")
        )))
    }

    @Test
    fun randomWindowsOfWatchedTimeAgreeWithTheWholeWindowWalk() {
        val random = Random(20261225)
        val ids = CollectionProfile.entries.map { it.id }
        repeat(300) {
            val before = if (random.nextBoolean()) null else profile(random.nextInt(400).toLong() - 400, ids[random.nextInt(ids.size)])
            val notes = (0 until random.nextInt(8)).map {
                val t = random.nextInt(1_500).toLong() - 100
                when (random.nextInt(5)) {
                    0 -> note(t, ProbeProtocol.TRACE_GAP, "trace read")
                    1 -> note(t, "alive")
                    else -> profile(t, ids[random.nextInt(ids.size)])
                }
            }
            val (calls, bytes) = legacy(0, 1_000, before, notes)
            val q = over(0, 1_000, listOf(0L..1_000L), before, notes)
            assertEquals("calls, before=$before notes=$notes", calls, q.missing(Source.CALLS))
            assertEquals("bytes, before=$before notes=$notes", bytes, q.missing(Source.BYTES))
            assertTiles(q, 0, 1_000)
        }
    }
}