// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The system's own record counts only where the monitor saw nothing of the same access. */
class SystemRecordTest {
    private fun access(
        t: Long,
        end: Long = t,
        op: String = "read_contacts",
        uid: Int = UID,
        pkg: String? = PKG,
        attr: String? = null,
        count: Int = 1,
        state: String? = "top",
        screen: Boolean = true,
        result: Int = 0,
        proxied: Boolean = false,
        source: String = "live"
    ) = MingjiStore.Access(t, end, op, uid, pkg, attr, count, state, screen, result, proxied, source)

    private fun system(t: Long, end: Long = t, pkg: String? = PKG, result: Int = 0) =
        access(t, end, pkg = pkg, result = result, source = "system")

    @Test fun aRecordTheMonitorSawIsCountedOnce() {
        val monitor = access(100_000, 130_000)
        assertTrue(SystemRecord.withoutRepeats(listOf(system(120_000, 120_000)), listOf(monitor)).isEmpty())
    }

    @Test fun theMonitorsMinuteCoversTheRecordsMinute() {
        // The system keeps access times to the minute, so its row may name a time up to a minute early.
        val monitor = access(200_000, 200_000)
        assertTrue(SystemRecord.withoutRepeats(listOf(system(150_000, 150_000)), listOf(monitor)).isEmpty())
        // Further away than that, the two are different accesses.
        assertEquals(1, SystemRecord.withoutRepeats(listOf(system(100_000, 100_000)), listOf(monitor)).size)
    }

    @Test fun onlyAConfirmedDirectObservationStandsForARecord() {
        val proxied = access(100_000, 100_000, proxied = true)
        assertEquals(1, SystemRecord.withoutRepeats(listOf(system(100_000)), listOf(proxied)).size)
        val refused = access(100_000, 100_000, result = 1)
        assertEquals(1, SystemRecord.withoutRepeats(listOf(system(100_000)), listOf(refused)).size)
        val throughAnotherPackage = access(100_000, 100_000, pkg = "com.other.app")
        assertEquals(1, SystemRecord.withoutRepeats(listOf(system(100_000)), listOf(throughAnotherPackage)).size)
        val otherOperation = access(100_000, 100_000, op = "camera")
        assertEquals(1, SystemRecord.withoutRepeats(listOf(system(100_000)), listOf(otherOperation)).size)
    }

    @Test fun eachAttributionTagIsItsOwnAccess() {
        val tagged = access(100_000, 100_000, attr = "tag.a")
        assertEquals(1, SystemRecord.withoutRepeats(listOf(system(100_000)), listOf(tagged)).size)
        assertTrue(SystemRecord.withoutRepeats(listOf(system(100_000)), listOf(access(100_000, 100_000, attr = null))).isEmpty())
    }

    @Test fun rowsWithoutSystemRecordsAreLeftAlone() {
        val rows = listOf(access(1_000), access(2_000))
        assertEquals(rows, SystemRecord.withoutRepeats(rows, emptyList()))
    }

    private companion object {
        const val UID = 10_123
        const val PKG = "com.example.app"
    }
}
