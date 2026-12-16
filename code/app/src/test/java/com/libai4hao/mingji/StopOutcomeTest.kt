// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.MonitorController.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a stop attempt leaves the session with: a monitor that answers, one that does not, and the offer to end anyway. */
class StopOutcomeTest {

    @Test
    fun `a monitor that does not answer leaves the stop unconfirmed`() {
        // Past the limit the trace is unknown, so every unanswered stop is the same: the session stays open.
        assertEquals(Problem.STOP, stopProblem(answered = false, traceIncomplete = false))
        assertEquals(Problem.STOP, stopProblem(answered = false, traceIncomplete = true))
    }

    @Test
    fun `an answered stop ends the session`() {
        assertNull(stopProblem(answered = true, traceIncomplete = false))
        // The monitor finished but could not close the trace: the session ends with the gap named.
        assertEquals(Problem.STOP_PARTIAL, stopProblem(answered = true, traceIncomplete = true))
    }

    @Test
    fun `only an unconfirmed stop offers ending anyway`() {
        assertTrue(stopProblem(answered = false, traceIncomplete = false).allowsEndAnyway)
        assertFalse(stopProblem(answered = true, traceIncomplete = true).allowsEndAnyway)
        assertFalse(stopProblem(answered = true, traceIncomplete = false).allowsEndAnyway)
        assertFalse((null as Problem?).allowsEndAnyway)
        assertFalse(Problem.ENDED_UNCONFIRMED.allowsEndAnyway)
        assertFalse(Problem.START.allowsEndAnyway)
    }

    @Test
    fun `the stop waits thirty seconds before it counts as unconfirmed`() {
        assertEquals(30_000L, STOP_TIMEOUT_MS)
    }
}
