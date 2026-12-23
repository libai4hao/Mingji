// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.ProbeProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How much of a session the monitor really watched: the stretches between its notes, minus every
 * silence too long to be one, computed without a phone.
 */
class CoverageTest {
    private fun note(t: Long, state: String, reason: String? = null) = MingjiStore.MonitorEvent(t, state, reason)

    private fun compute(start: Long, end: Long?, now: Long, vararg events: MingjiStore.MonitorEvent) =
        Coverage.compute(start, end, events.toList(), now)

    @Test fun aSessionWithNoSilenceIsCoveredInFull() {
        val r = compute(
            0, 1_200_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(600_000, "alive"), note(900_000, "alive"), note(1_200_000, "stop")
        )
        assertEquals(1_200_000L, r.coveredMs)
        assertEquals(0, r.interruptions)
        assertEquals(listOf(0L..1_200_000L), r.spans)
        assertEquals(1_200_000L, r.lastSeen)
    }

    @Test fun aCapabilitySnapshotChangesNeitherCoveredTimeNorInterruptions() {
        // A snapshot written between heartbeats is not a stop or a restart of the monitor.
        val r = compute(
            0, 600_000, now = Long.MAX_VALUE,
            note(0, "start"), note(200_000, ProbeProtocol.CAPABILITY, "{}"),
            note(300_000, "alive"), note(600_000, "stop")
        )
        assertEquals(600_000L, r.coveredMs)
        assertEquals(0, r.interruptions)
        assertEquals(listOf(0L..600_000L), r.spans)
    }

    @Test fun aSilentGapBreaksTheSpanAndCountsAsAnInterruption() {
        // 7 minutes of heartbeats, then 11:40 of silence, then heartbeats again.
        val r = compute(
            0, 1_200_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(1_000_000, "alive"), note(1_200_000, "stop")
        )
        assertEquals(500_000L, r.coveredMs)
        assertEquals(1, r.interruptions)
        assertEquals(listOf(0L..300_000L, 1_000_000L..1_200_000L), r.spans)
    }

    @Test fun aHeartbeatThatSaysTheDeviceSleptCoversTheGap() {
        // A night of sleep: the monitor was alive the whole time and says so on its next heartbeat.
        val r = compute(
            0, 29_600_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(29_000_000, "alive", ProbeProtocol.ALIVE_AFTER_SLEEP),
            note(29_300_000, "alive"), note(29_600_000, "stop")
        )
        assertEquals(29_600_000L, r.coveredMs)
        assertEquals(0, r.interruptions)
        assertEquals(listOf(0L..29_600_000L), r.spans)
    }

    @Test fun theSleepNoteCountsOnAHeartbeatOnly() {
        // The same silence without a heartbeat to end it is an interruption.
        val r = compute(
            0, 29_600_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(29_000_000, "stop", ProbeProtocol.ALIVE_AFTER_SLEEP)
        )
        assertEquals(300_000L, r.coveredMs)
        assertEquals(1, r.interruptions)
    }

    @Test fun aRestartAfterASilenceLongerThanAHeartbeatIsAnInterruption() {
        // The monitor is started again mid-session after more than the tolerance any note gets: what
        // lies between the two is not watched.
        val r = compute(
            0, 1_100_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(800_000, "start"), note(1_100_000, "alive")
        )
        assertEquals(600_000L, r.coveredMs)
        assertEquals(1, r.interruptions)
        assertEquals(listOf(0L..300_000L, 800_000L..1_100_000L), r.spans)
    }

    @Test fun aRestartInsideTheSilenceAHeartbeatGetsIsNotAnInterruption() {
        // Replacing the APK under the app restarts the monitor a few seconds after the last heartbeat:
        // the stretch is no more than a late heartbeat would be, so it neither breaks the session nor
        // leaves a hole in the covered time.
        val r = compute(
            0, 700_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(302_000, "start"), note(700_000, "alive")
        )
        assertEquals(0, r.interruptions)
        assertEquals(700_000L, r.coveredMs)
        assertEquals(listOf(0L..700_000L), r.spans)
        // The measured case: a reinstall four minutes after the last heartbeat.
        val reinstall = compute(
            0, 600_000, now = Long.MAX_VALUE,
            note(0, "start"), note(0, "alive"), note(240_000, "start"), note(600_000, "alive")
        )
        assertEquals(0, reinstall.interruptions)
        // The tolerance has an edge, and past it the start is a break again.
        val late = compute(
            0, 1_000_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(760_000, "start"), note(1_000_000, "alive")
        )
        assertEquals(1, late.interruptions)
    }

    @Test fun theHandoverWhenTheApkIsReplacedIsNotAnInterruption() {
        // What the phone does: on install -r the monitor writes stop / apk_changed and exits, and the
        // app starts a new one a second later, inside the same session.
        val r = compute(
            0, 600_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(300_500, "stop", "apk_changed"),
            note(301_000, "start"), note(600_000, "alive")
        )
        assertEquals(0, r.interruptions)
        assertEquals(600_000L, r.coveredMs)
        assertEquals(listOf(0L..600_000L), r.spans)
        // A start that only comes after a long silence is still a break, whatever came before it.
        val late = compute(
            0, 900_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "stop", "apk_changed"), note(800_000, "start"), note(900_000, "alive")
        )
        assertEquals(1, late.interruptions)
    }

    @Test fun lostNotesAreCountedApartFromTheSpan() {
        val r = compute(
            0, 600_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(310_000, "lost", "12"), note(600_000, "alive")
        )
        assertEquals(600_000L, r.coveredMs)
        assertEquals(12L, r.lostEvents)
        assertEquals(0, r.interruptions)
        // A note whose count cannot be read counts nothing rather than failing the session.
        val unreadable = compute(0, 600_000, now = Long.MAX_VALUE, note(0, "start"), note(300_000, "lost", "?"))
        assertEquals(0L, unreadable.lostEvents)
    }

    @Test fun aNoteThatTheSpoolChangedIsNeitherAHeartbeatNorALoss() {
        // The note says the record could not tell what came before a read; it does not say the monitor
        // was or was not running, so it covers nothing and breaks nothing.
        val r = compute(
            0, 900_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(600_000, EPOCH_CHANGED, "changed")
        )
        assertEquals(300_000L, r.coveredMs)
        assertEquals(0, r.interruptions)
        assertEquals(0L, r.lostEvents)
        assertEquals(300_000L, r.lastSeen)
    }

    @Test fun aMonitorStartedJustBeforeTheSessionCountsFromItsStart() {
        val r = compute(
            600_000, 900_000, now = Long.MAX_VALUE,
            note(300_000, "start"), note(600_000, "alive"), note(900_000, "alive")
        )
        assertEquals(300_000L, r.coveredMs)
        assertEquals(0, r.interruptions)
        assertEquals(listOf(600_000L..900_000L), r.spans)
    }

    @Test fun anOpenSessionCountsUpToNowOnlyWhileTheLastNoteIsRecent() {
        val running = compute(0, null, now = 600_000, note(0, "start"), note(300_000, "alive"))
        assertEquals(600_000L, running.coveredMs)
        assertEquals(listOf(0L..600_000L), running.spans)
        // Nearly half an hour of silence: the monitor is gone and this stretch is not counted.
        val stalled = compute(0, null, now = 2_000_000, note(0, "start"), note(300_000, "alive"))
        assertEquals(300_000L, stalled.coveredMs)
    }

    @Test fun aStoppedMonitorHasNoTailAndAPartialTraceIsMarked() {
        val r = compute(0, null, now = 900_000, note(0, "start"), note(300_000, "stop", ProbeProtocol.STOP_PARTIAL_TRACE))
        assertEquals(300_000L, r.coveredMs)
        assertTrue(r.partialTrace)
        val clean = compute(0, null, now = 900_000, note(0, "start"), note(300_000, "stop"))
        assertFalse(clean.partialTrace)
        assertEquals(0, clean.interruptions)
    }

    @Test fun aBreakInTheTracingIsCountedApartFromTheSpan() {
        // The tracer lost one session while the monitor kept running: the calls of those minutes are
        // missing, but the monitor was alive, so the stretch still counts and nothing is an interruption.
        val r = compute(
            0, 900_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(400_000, ProbeProtocol.TRACE_GAP, "trace read"),
            note(600_000, "alive"), note(620_000, ProbeProtocol.TRACE_GAP, "trace start"), note(900_000, "alive")
        )
        assertEquals(900_000L, r.coveredMs)
        assertEquals(2, r.traceGaps)
        assertEquals(0, r.interruptions)
        assertEquals(listOf(0L..900_000L), r.spans)
        val quiet = compute(0, 300_000, now = Long.MAX_VALUE, note(0, "start"), note(300_000, "stop"))
        assertEquals(0, quiet.traceGaps)
        // A break noted before the session opened belongs to the session that came before it.
        val beforeStart = compute(
            600_000, 900_000, now = Long.MAX_VALUE,
            note(300_000, "start"), note(400_000, ProbeProtocol.TRACE_GAP, "trace read"),
            note(600_000, "alive"), note(900_000, "stop")
        )
        assertEquals(0, beforeStart.traceGaps)
        assertEquals(300_000L, beforeStart.coveredMs)
    }

    @Test fun aBreakInWatchingProcessStartsIsCountedApartFromTheSpan() {
        // The event log watcher died and restarted while the monitor kept running: process starts
        // between the notes are missing, but the stretch is still covered and nothing is an interruption.
        val r = compute(
            0, 900_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(400_000, ProbeProtocol.PROC_GAP, "event log ended"),
            note(600_000, "alive"), note(900_000, "stop")
        )
        assertEquals(900_000L, r.coveredMs)
        assertEquals(1, r.procGaps)
        assertEquals(0, r.traceGaps)
        assertEquals(0, r.interruptions)
        assertEquals(listOf(0L..900_000L), r.spans)
        val quiet = compute(0, 300_000, now = Long.MAX_VALUE, note(0, "start"), note(300_000, "stop"))
        assertEquals(0, quiet.procGaps)
        // A break noted before the session opened belongs to the session that came before it.
        val beforeStart = compute(
            600_000, 900_000, now = Long.MAX_VALUE,
            note(300_000, "start"), note(400_000, ProbeProtocol.PROC_GAP, "event log ended"),
            note(600_000, "alive"), note(900_000, "stop")
        )
        assertEquals(0, beforeStart.procGaps)
        assertEquals(300_000L, beforeStart.coveredMs)
    }

    @Test fun aCollectionProfileNoteSaysNothingAboutWhetherTheMonitorRan() {
        // The app notes which collection profile took effect; it is neither a heartbeat to lean on
        // nor an interruption, and does not move the covered time.
        val r = compute(
            0, 900_000, now = Long.MAX_VALUE,
            note(0, "start"), note(300_000, "alive"), note(310_000, ProbeProtocol.COLLECTION_CHANGED, "saver"),
            note(320_000, ProbeProtocol.COLLECTION_CHANGED, "full"), note(600_000, "alive"), note(900_000, "stop")
        )
        assertEquals(900_000L, r.coveredMs)
        assertEquals(0, r.interruptions)
        assertEquals(0, r.traceGaps)
        assertEquals(0, r.procGaps)
        // A lone profile note past the last heartbeat is not a heartbeat either: the monitor was gone.
        val late = compute(
            0, 900_000, now = Long.MAX_VALUE,
            note(0, "start"), note(100_000, "alive"), note(700_000, ProbeProtocol.COLLECTION_CHANGED, "full"),
            note(900_000, "stop")
        )
        assertEquals(1, late.interruptions)
    }

    @Test fun aSessionWithNoNotesCoversNothing() {
        val r = compute(0, 900_000, now = Long.MAX_VALUE)
        assertEquals(0L, r.coveredMs)
        assertEquals(0, r.interruptions)
        assertNull(r.lastSeen)
        assertTrue(r.spans.isEmpty())    }
}
