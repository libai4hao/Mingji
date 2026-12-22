// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the monitor follows the screen: display callbacks first, a slow poll behind them, and a fast poll once they miss. */
class ScreenStateWatchTest {
    @Test fun theStartedStateIsNotRecordedAgain() {
        val watch = ScreenStateWatch()
        watch.begin(screenOn = true)

        assertFalse(watch.poll(screenOn = true).record)
        assertFalse(watch.callback(screenOn = true))
    }

    @Test fun withoutAListenerEveryChangeIsPolledAtOnce() {
        val watch = ScreenStateWatch()
        watch.begin(screenOn = true)
        watch.listenerRegistered(false)

        val poll = watch.poll(screenOn = false)
        assertTrue(poll.record)
        assertFalse(poll.listenerReliable)
        assertEquals(ScreenStateWatch.POLL_MS, poll.nextDelayMs)
        assertFalse(watch.poll(screenOn = false).record)
    }

    @Test fun aWorkingListenerLetsThePollRest() {
        val watch = ScreenStateWatch()
        watch.begin(screenOn = true)
        watch.listenerRegistered(true)

        val poll = watch.poll(screenOn = true)
        assertFalse(poll.record)
        assertTrue(poll.listenerReliable)
        assertEquals(ScreenStateWatch.RELAXED_POLL_MS, poll.nextDelayMs)
    }

    @Test fun aCallbackRecordsTheChangeAndStopsTheNextPollFromRepeatingIt() {
        val watch = ScreenStateWatch()
        watch.begin(screenOn = true)
        watch.listenerRegistered(true)

        assertTrue(watch.callback(screenOn = false))
        assertFalse(watch.callback(screenOn = false))
        val poll = watch.poll(screenOn = false)
        assertFalse(poll.record)
        assertTrue(poll.listenerReliable)
    }

    @Test fun aPollThatFindsAMissedChangeRecordsItAndFallsBackToFastPolling() {
        val watch = ScreenStateWatch()
        watch.begin(screenOn = true)
        watch.listenerRegistered(true)

        // The listener never fired for this change; the safety-net poll is the one that finds it.
        val missed = watch.poll(screenOn = false)
        assertTrue(missed.record)
        assertFalse(missed.listenerReliable)
        assertEquals(ScreenStateWatch.POLL_MS, missed.nextDelayMs)

        // From here on the poll is the only source, and it stays fast.
        val next = watch.poll(screenOn = true)
        assertTrue(next.record)
        assertFalse(next.listenerReliable)
        assertEquals(ScreenStateWatch.POLL_MS, next.nextDelayMs)
    }

    @Test fun anUnchangedPollAfterFallbackRecordsNothing() {
        val watch = ScreenStateWatch()
        watch.begin(screenOn = true)
        watch.listenerRegistered(true)
        watch.poll(screenOn = false)

        val quiet = watch.poll(screenOn = false)
        assertFalse(quiet.record)
        assertFalse(quiet.listenerReliable)
        assertEquals(ScreenStateWatch.POLL_MS, quiet.nextDelayMs)
    }
}