// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** A skipped read should be countable in diagnostics(), not silent and not fatal. */
class ParseFailuresTest {
    @Test
    fun countsSkippedWorkPerSourceAndLeavesSilentSourcesOut() {
        val before = ParseFailures.snapshot().optLong("test-source", 0)
        ParseFailures.record("test-source")
        ParseFailures.record("test-source")
        val snapshot = ParseFailures.snapshot()
        assertEquals(2L, snapshot.getLong("test-source") - before)
        assertFalse(snapshot.has("never-failed"))
    }
}