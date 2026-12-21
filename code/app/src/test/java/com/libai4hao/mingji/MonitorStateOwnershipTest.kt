// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.MonitorController.Busy
import com.libai4hao.mingji.MonitorController.Problem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The state objects split out of the controller keep their own invariants without Android. */
class MonitorStateOwnershipTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun tearDown() {
        scope.cancel()
    }

    @Test fun lifecycleClaimsOneBusySlotAndRecordsHowItEnded() {
        val lifecycle = MonitorLifecycle(scope)
        assertTrue(lifecycle.claim(Busy.STARTING))
        assertFalse(lifecycle.claim(Busy.STOPPING))
        assertEquals(Busy.STARTING, lifecycle.current.busy)
        lifecycle.finish(Problem.CONNECT)
        assertEquals(null, lifecycle.current.busy)
        assertEquals(Problem.CONNECT, lifecycle.current.problem)

        assertTrue(lifecycle.claim(Busy.STOPPING))
        assertEquals(null, lifecycle.current.problem)
        lifecycle.finish(null)
        assertEquals(null, lifecycle.current.busy)
        assertEquals(null, lifecycle.current.problem)
    }

    @Test fun awaitingResumesCountOnlyWhileNoStartOrStopIsUnderWay() {
        val lifecycle = MonitorLifecycle(scope)
        assertTrue(lifecycle.beginAwaiting())
        assertEquals(1, lifecycle.current.awaiting)
        assertTrue(lifecycle.claim(Busy.STARTING))
        assertFalse(lifecycle.beginAwaiting())
        lifecycle.finish(null)
        assertTrue(lifecycle.beginAwaiting())
        assertEquals(2, lifecycle.current.awaiting)
        lifecycle.endAwaiting()
        lifecycle.endAwaiting()
        lifecycle.endAwaiting()
        assertEquals(0, lifecycle.current.awaiting)
    }

    @Test fun awaitIdleWakesWhenTheBusySlotIsReleased() = runBlocking {
        val lifecycle = MonitorLifecycle(scope)
        assertTrue(lifecycle.claim(Busy.STARTING))
        val waiting = async(Dispatchers.Default) { lifecycle.awaitIdle(5_000) }
        delay(20)
        assertFalse(waiting.isCompleted)
        lifecycle.finish(null)
        assertTrue(withTimeout(5_000) { waiting.await() })
    }

    @Test fun syncLockSerialisesAndTryDoesNotWait() = runBlocking {
        val state = MonitorSyncState()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) {
            state.withLock {
                entered.complete(Unit)
                release.await()
            }
        }
        withTimeout(5_000) { entered.await() }
        assertFalse(state.tryWithLock { error("must not run while the lock is held") })
        val second = async(Dispatchers.Default) { state.withLock { 42 } }
        delay(20)
        assertFalse(second.isCompleted)
        release.complete(Unit)
        holder.join()
        assertEquals(42, withTimeout(5_000) { second.await() })
        assertTrue(state.tryWithLock { })
    }

    @Test fun timelineScrollingTracksEachOwnerOnce() {
        val state = MonitorSyncState()
        val first = Any()
        val second = Any()
        state.timelineScrolling(first, true)
        state.timelineScrolling(first, true)
        assertTrue(state.isTimelineScrolling)
        state.timelineScrolling(first, false)
        assertFalse(state.isTimelineScrolling)
        state.timelineScrolling(first, true)
        state.timelineScrolling(second, true)
        state.timelineScrolling(first, false)
        assertTrue(state.isTimelineScrolling)
        state.timelineScrolling(second, false)
        assertFalse(state.isTimelineScrolling)
    }

    @Test fun noticeRuntimeStateTracksShownAndInterruptionFlags() {
        val lifecycle = MonitorLifecycle(scope)
        assertFalse(lifecycle.appVisible)
        lifecycle.setAppVisible(true)
        assertTrue(lifecycle.appVisible)
        lifecycle.markNoticeShown(1234L)
        lifecycle.setNetworkInterruptionNotified(true)
        assertEquals(1234L, lifecycle.shownSince)
        assertTrue(lifecycle.networkInterruptionNotified)
        lifecycle.resetNoticeState()
        assertEquals(null, lifecycle.shownSince)
        assertFalse(lifecycle.networkInterruptionNotified)
    }

    @Test fun noticeFollowerRunsWhileWantedAndStopsWhenNot() = runBlocking {
        val lifecycle = MonitorLifecycle(scope)
        lifecycle.setNoticeInterval(10)
        val first = CompletableDeferred<Unit>()
        var updates = 0
        lifecycle.followNotices(true) {
            updates++
            if (updates == 1) first.complete(Unit)
        }
        withTimeout(5_000) { first.await() }
        lifecycle.followNotices(false) {}
        delay(60)
        val settled = updates
        delay(80)
        assertEquals(settled, updates)
    }

    @Test fun noticeFollowerStopsWhenAnUpdateIsCancelled() = runBlocking {
        val lifecycle = MonitorLifecycle(scope)
        lifecycle.setNoticeInterval(10)
        val first = CompletableDeferred<Unit>()
        var updates = 0
        lifecycle.followNotices(true) {
            updates++
            first.complete(Unit)
            throw kotlinx.coroutines.CancellationException("update cancelled")
        }
        withTimeout(5_000) { first.await() }
        delay(80)
        assertEquals(1, updates)
    }

    @Test fun syncStateKeepsPendingLiveUntilARebuildClearsIt() {
        val state = MonitorSyncState()
        state.markLivePulled(true)
        state.markLivePulled(false)
        assertTrue(state.pendingLive)
        state.markRebuilt(startedAt = 1_000, finishedAt = 1_060)
        assertEquals(1_060L, state.rebuiltAt)
        assertEquals(60L, state.rebuildCostMs)
        assertEquals(1, state.rebuilds)
        assertFalse(state.pendingLive)
    }
}