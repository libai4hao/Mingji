// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.data.Coverage
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.probe.ProbeProtocol
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The report builds coverage for every session on record from one read of the monitor's notes.
 * Each session's share of those notes must be exactly what reading the store for that session alone
 * gives: notes from one gap before its start up to its end, both bounds included.
 */
class MonitorCoverageSliceTest {
    private fun event(t: Long, state: String, reason: String? = null) = MingjiStore.MonitorEvent(t, state, reason)

    @Test fun aSessionsShareOfSharedNotesEqualsItsOwnQuery() {
        val now = 10_000_000L
        val gap = Coverage.MAX_GAP_MS
        val sessions = listOf(
            MingjiStore.Session(1, 1_000_000, 1_900_000),
            MingjiStore.Session(2, 2_500_000, null),
            MingjiStore.Session(3, 1_200_000, 3_000_000),
            MingjiStore.Session(4, 4_000_000, 4_500_000),
            MingjiStore.Session(5, 400_000, 600_000)
        )
        val notes = listOf(
            event(400_000 - gap - 1, "start"),
            event(400_000 - gap, "start"),
            event(400_500, "start"),
            event(600_000, "alive"),
            event(600_000 + gap, "alive"),
            event(900_000, "alive"),
            event(1_000_000 - gap, "start"),
            event(1_000_000, "start"),
            event(1_500_000, "alive"),
            event(1_900_000, "stop", ProbeProtocol.STOP_PARTIAL_TRACE),
            event(2_500_000, "start"),
            event(3_000_000, "alive"),
            event(3_100_000, "alive"),
            event(4_100_000, "alive"),
            event(4_500_000, "stop")
        ).sortedBy { it.t }
        for (s in sessions) {
            val to = s.end ?: now
            val alone = Coverage.compute(s.start, s.end, notes.filter { it.t in (s.start - gap)..to }, now)
            assertEquals("session ${s.id}", alone, coverageFrom(s, now, notes))
        }
    }
}