// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.util

import org.junit.Assert.assertEquals
import org.junit.Test

/** The shared best-effort helper keeps going after a failure, for both the plain and receiver forms. */
class IgnoringFailureTest {
    @Test
    fun aThrowingBlockDoesNotEscapeAndTheNextStatementStillRuns() {
        var steps = 0
        ignoringFailure {
            steps++
            error("cleanup failed")
        }
        ignoringFailure { steps++ }

        assertEquals(2, steps)
    }

    @Test
    fun theReceiverFormSwallowsFailuresOfTheReceiver() {
        val closer = AutoCloseable { error("already closed") }
        var closed = false

        closer.ignoringFailure {
            close()
            closed = true
        }

        assertEquals(false, closed)
    }
}