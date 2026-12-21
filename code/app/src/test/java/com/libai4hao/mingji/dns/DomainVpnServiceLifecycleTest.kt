// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}