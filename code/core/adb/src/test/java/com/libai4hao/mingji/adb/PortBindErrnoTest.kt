// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A refused bind is not a listener: only EADDRINUSE proves that something holds the port. The other
 * errnos are passed in as numbers, since the values themselves come from the platform.
 */
class PortBindErrnoTest {
    private fun classify(errno: Int) = classifyPortBindErrno(errno, eaddrinuse = EADDRINUSE, eacces = EACCES, eperm = EPERM)

    @Test fun anAddressInUseMeansThePortIsHeld() {
        assertEquals(LocalPortProbe.OCCUPIED, classify(EADDRINUSE))
    }

    @Test fun aRefusedBindIsReportedAsBlocked() {
        assertEquals(LocalPortProbe.BLOCKED, classify(EACCES))
        assertEquals(LocalPortProbe.BLOCKED, classify(EPERM))
    }

    @Test fun anythingElseLeavesThePortFree() {
        assertEquals(LocalPortProbe.UNOCCUPIED, classify(0))
        assertEquals(LocalPortProbe.UNOCCUPIED, classify(ECONNREFUSED))
        assertEquals(LocalPortProbe.UNOCCUPIED, classify(ENETUNREACH))
    }

    private companion object {
        const val EPERM = 1
        const val EACCES = 13
        const val EADDRINUSE = 98
        const val ENETUNREACH = 101
        const val ECONNREFUSED = 111
    }
}
