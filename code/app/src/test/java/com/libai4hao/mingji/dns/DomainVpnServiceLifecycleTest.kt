// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A reader that stops on its own must be noticed, but never by a stale tunnel's exit event. */
class DomainVpnServiceLifecycleTest {

    @Test fun onlyTheCurrentTunnelsReaderExitIsActedOn() {
        assertTrue(readerExitApplies(exitGeneration = 7, currentGeneration = 7, startRequested = true))
        assertFalse("an older reader's late exit", readerExitApplies(exitGeneration = 6, currentGeneration = 7, startRequested = true))
        assertFalse("a service that was asked to stop", readerExitApplies(exitGeneration = 7, currentGeneration = 7, startRequested = false))
    }

    @Test fun quickExitsCountInARowAndALongLivedTunnelStartsANewStreak() {
        assertEquals(1, nextRapidReaderExits(previous = 0, sinceEstablishMs = 10))
        assertEquals(2, nextRapidReaderExits(previous = 1, sinceEstablishMs = 1_000))
        assertEquals(3, nextRapidReaderExits(previous = 2, sinceEstablishMs = DomainVpnService.RAPID_READER_EXIT_MS))
        assertEquals(1, nextRapidReaderExits(previous = 2, sinceEstablishMs = DomainVpnService.RAPID_READER_EXIT_MS + 1))
    }

    @Test fun repeatedQuickExitsTurnIntoAFailureInsteadOfAnEndlessRebuildLoop() {
        assertEquals(ReaderExitRecovery.Rebuild, readerExitRecovery(1))
        assertEquals(ReaderExitRecovery.Rebuild, readerExitRecovery(DomainVpnService.MAX_RAPID_READER_EXITS - 1))
        assertEquals(ReaderExitRecovery.Fail, readerExitRecovery(DomainVpnService.MAX_RAPID_READER_EXITS))
    }

    @Test fun anExitCountedByTheTickIsNotCountedAgainByTheReadersLateReport() {
        val watch = ReaderExitWatch()
        val generation = watch.established(now = 1_000)
        // The periodic check notices the dead reader before the reader's posted report runs.
        assertEquals(1, watch.onReaderExit(generation, now = 1_200))
        watch.closed(now = 1_200)
        assertNull("the same reader's late report is stale", watch.onReaderExit(generation, now = 1_300))
    }

    @Test fun quickExitsCountedByEitherPathStillReachTheFuse() {
        val watch = ReaderExitWatch()
        repeat(DomainVpnService.MAX_RAPID_READER_EXITS - 1) { round ->
            val at = 10_000L + round * 2_000
            val generation = watch.established(now = at)
            assertEquals(round + 1, watch.onReaderExit(generation, now = at + 200))
            watch.closed(now = at + 200)
        }
        val last = watch.established(now = 20_000)
        val exits = watch.onReaderExit(last, now = 20_100)
        assertEquals(DomainVpnService.MAX_RAPID_READER_EXITS, exits)
        assertEquals(ReaderExitRecovery.Fail, readerExitRecovery(exits!!))
    }

    @Test fun aDeliberateCloseAfterAHealthyRunClearsTheStreak() {
        val watch = ReaderExitWatch()
        val first = watch.established(now = 1_000)
        assertEquals(1, watch.onReaderExit(first, now = 1_100))
        watch.closed(now = 1_100)

        val healthy = watch.established(now = 2_000)
        watch.closed(now = 2_000 + DomainVpnService.RAPID_READER_EXIT_MS + 1)

        val next = watch.established(now = 20_000)
        assertEquals("a quick exit after a healthy run starts a fresh streak", 1, watch.onReaderExit(next, now = 20_100))
    }

    @Test fun rebuildingWaitsARecheckIntervalAfterAnUnexpectedExitOnly() {
        val watch = ReaderExitWatch()
        assertTrue("nothing to wait for before any exit", watch.canRebuild(1_000))

        val generation = watch.established(now = 1_000)
        assertEquals(1, watch.onReaderExit(generation, now = 2_500))
        watch.closed(now = 2_500)
        assertFalse(watch.canRebuild(2_600))
        assertFalse(watch.canRebuild(2_500 + DomainVpnService.READER_REBUILD_WAIT_MS - 1))
        assertTrue(watch.canRebuild(2_500 + DomainVpnService.READER_REBUILD_WAIT_MS))

        watch.established(now = 4_000)
        watch.closed(now = 5_000)
        assertTrue("a deliberate close leaves no wait behind", watch.canRebuild(5_000))
    }

    @Test fun theRemainingWaitTellsTheDelayedCheckWhenToRebuild() {
        val watch = ReaderExitWatch()
        assertEquals(0L, watch.rebuildWaitMs(1_000))

        val generation = watch.established(now = 1_000)
        watch.onReaderExit(generation, now = 2_500)
        watch.closed(now = 2_500)
        assertEquals(DomainVpnService.READER_REBUILD_WAIT_MS - 100, watch.rebuildWaitMs(2_600))
        assertEquals(1L, watch.rebuildWaitMs(2_500 + DomainVpnService.READER_REBUILD_WAIT_MS - 1))
        assertEquals(0L, watch.rebuildWaitMs(2_500 + DomainVpnService.READER_REBUILD_WAIT_MS))
    }

    @Test fun networkRecheckUsesAShorterIntervalWhileTheScreenIsOn() {
        assertEquals(5_000L, DomainVpnService.networkRecheckMs(interactive = true))
        assertEquals(30_000L, DomainVpnService.networkRecheckMs(interactive = false))
    }

    @Test fun aReportFromADeliberatelyClosedTunnelIsIgnored() {
        val watch = ReaderExitWatch()
        val generation = watch.established(now = 1_000)
        watch.closed(now = 1_100)
        assertNull(watch.onReaderExit(generation, now = 1_200))
    }

    @Test fun theFinalFlushRunsOnTheFlusherThreadAndStopsItsPeriodicTasks() {
        val scheduler = Executors.newSingleThreadScheduledExecutor { runnable -> Thread(runnable, "test-flusher") }
        val flushed = CountDownLatch(1)
        var flushedBy: String? = null

        runFinalFlush(scheduler) {
            flushedBy = Thread.currentThread().name
            flushed.countDown()
        }

        assertTrue("the final flush runs", flushed.await(5, TimeUnit.SECONDS))
        assertEquals("test-flusher", flushedBy)
        assertTrue("the periodic tasks are shut down", scheduler.isShutdown)
    }

    @Test fun withoutAUsableSchedulerTheFinalFlushStillRunsOffTheCallingThread() {
        val scheduler = Executors.newSingleThreadScheduledExecutor().apply { shutdown() }
        val flushed = CountDownLatch(1)
        var flushedBy: Thread? = null

        runFinalFlush(scheduler) {
            flushedBy = Thread.currentThread()
            flushed.countDown()
        }

        assertTrue("the final flush runs even when the scheduler is gone", flushed.await(5, TimeUnit.SECONDS))
        assertTrue("the caller is not the thread writing", flushedBy !== Thread.currentThread())
        assertEquals("dns-last-flush", flushedBy!!.name)
    }
}