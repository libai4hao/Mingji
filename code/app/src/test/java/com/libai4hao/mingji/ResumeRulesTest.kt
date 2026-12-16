// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.access.AccessMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResumeRulesTest {
    private fun skip(
        running: Boolean = false,
        busy: String? = null,
        openSession: Boolean = true,
        wirelessRequired: Boolean = false,
        wirelessReady: Boolean = true,
        method: AccessMethod = AccessMethod.WIRELESS,
        unattended: Boolean = true
    ) = ResumeRules.skipReason(running, busy, openSession, wirelessRequired, wirelessReady, method, unattended)

    @Test fun aRunningMonitorIsLeftAlone() = assertEquals("monitor running", skip(running = true))

    @Test fun aRunningMonitorWinsOverEverythingElse() =
        assertEquals("monitor running", skip(running = true, busy = "STARTING", openSession = false))

    @Test fun aStartOrStopUnderWayIsWaitedOut() = assertEquals("busy STOPPING", skip(busy = "STOPPING"))

    @Test fun aClosedSessionIsNotResumed() = assertEquals("no open session", skip(openSession = false))

    @Test fun aWirelessBroadcastNeedsWirelessTransport() =
        assertEquals("wireless debugging unavailable", skip(wirelessRequired = true, wirelessReady = false))

    @Test fun aWirelessBroadcastOnAnotherWayIsNotResumed() =
        assertEquals("wireless debugging unavailable",
            skip(wirelessRequired = true, method = AccessMethod.SHIZUKU))

    @Test fun aWayThatNeedsSomeoneIsNotStartedUnasked() =
        assertEquals("ROOT not ready", skip(method = AccessMethod.ROOT, unattended = false))

    @Test fun everythingReadyStarts() = assertNull(skip())

    @Test fun wirelessReadyAndRequiredStarts() =
        assertNull(skip(wirelessRequired = true, method = AccessMethod.WIRELESS, wirelessReady = true))
}
