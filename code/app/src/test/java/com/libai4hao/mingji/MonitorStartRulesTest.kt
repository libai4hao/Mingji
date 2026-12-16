// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.access.AccessMethod
import com.libai4hao.mingji.adb.NetworkAdb
import com.libai4hao.mingji.MonitorController.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The start-up decisions, checked without a probe, a shell or a phone to run them on. */
class MonitorStartRulesTest {
    // a resume reopens what it left open, and only that

    @Test
    fun aResumeWithoutAnOpenSessionStartsNothing() {
        assertFalse(
            MonitorStartRules.resumeAllowed(
                hasOpenSession = false, unattended = true, method = AccessMethod.WIRELESS,
                wirelessTransportReady = true, requireWirelessTransport = true
            )
        )
    }

    @Test
    fun aResumeThatWouldNeedTheUserStartsNothing() {
        // A wireless phone that is not paired would have to ask for a code: a resume may not.
        assertFalse(
            MonitorStartRules.resumeAllowed(
                hasOpenSession = true, unattended = false, method = AccessMethod.WIRELESS,
                wirelessTransportReady = true, requireWirelessTransport = false
            )
        )
    }

    @Test
    fun aWirelessTriggerCannotReopenOverAnotherWay() {
        assertFalse(
            MonitorStartRules.resumeAllowed(
                hasOpenSession = true, unattended = true, method = AccessMethod.ROOT,
                wirelessTransportReady = true, requireWirelessTransport = true
            )
        )
    }

    @Test
    fun aWirelessTriggerWaitsForTheTransport() {
        assertFalse(
            MonitorStartRules.resumeAllowed(
                hasOpenSession = true, unattended = true, method = AccessMethod.WIRELESS,
                wirelessTransportReady = false, requireWirelessTransport = true
            )
        )
    }

    @Test
    fun aReadyWirelessTriggerReopensTheSession() {
        assertTrue(
            MonitorStartRules.resumeAllowed(
                hasOpenSession = true, unattended = true, method = AccessMethod.WIRELESS,
                wirelessTransportReady = true, requireWirelessTransport = true
            )
        )
    }

    @Test
    fun anOrdinaryResumeDoesNotCareAboutTheTransport() {
        assertTrue(
            MonitorStartRules.resumeAllowed(
                hasOpenSession = true, unattended = true, method = AccessMethod.ROOT,
                wirelessTransportReady = false, requireWirelessTransport = false
            )
        )
    }

    // what a finished start leaves behind

    @Test
    fun aMonitorThatAnsweredLateCountsAsStarted() {
        assertNull(MonitorStartRules.settledProblem(Problem.START_NO_REPLY, probeReady = true, methodChanged = false))
    }

    @Test
    fun aStartForAMethodNoLongerChosenSaysNothing() {
        assertNull(MonitorStartRules.settledProblem(Problem.CONNECT, probeReady = false, methodChanged = true))
    }

    @Test
    fun anUnansweredStartKeepsItsProblem() {
        assertEquals(Problem.CONNECT, MonitorStartRules.settledProblem(Problem.CONNECT, probeReady = false, methodChanged = false))
    }

    @Test
    fun aCleanStartHasNoProblem() {
        assertNull(MonitorStartRules.settledProblem(null, probeReady = false, methodChanged = false))
    }

    // the network path's outcome

    @Test
    fun aReadyConnectionThatStartedTheProbeAsksForNothing() {
        assertNull(MonitorStartRules.networkProblem(NetworkAdb.Result.Ready(5555), launchExitCode = 0))
    }

    @Test
    fun aReadyConnectionWhoseLaunchFailedReportsTheCommand() {
        assertEquals(
            Problem.START_COMMAND,
            MonitorStartRules.networkProblem(NetworkAdb.Result.Ready(5555), launchExitCode = 2)
        )
    }

    @Test
    fun eachUnreadyOutcomeKeepsItsOwnMessage() {
        assertEquals(Problem.NETWORK_AUTHORIZATION, MonitorStartRules.networkProblem(NetworkAdb.Result.NeedsAuthorization(5555), 0))
        assertEquals(Problem.NETWORK_IDENTITY, MonitorStartRules.networkProblem(NetworkAdb.Result.WrongIdentity, 0))
        assertEquals(Problem.NETWORK_KEY, MonitorStartRules.networkProblem(NetworkAdb.Result.KeyUnavailable, 0))
        assertEquals(Problem.NETWORK_UNAVAILABLE, MonitorStartRules.networkProblem(NetworkAdb.Result.Unavailable, 0))
    }

    // the indicator after a start

    @Test
    fun onlyTheNetworkPathRaisesAnIndicator() {
        assertEquals(MonitorStartRules.Indicator.NONE, MonitorStartRules.afterStart(AccessMethod.WIRELESS, null))
        assertEquals(MonitorStartRules.Indicator.NONE, MonitorStartRules.afterStart(AccessMethod.ROOT, Problem.NETWORK_UNAVAILABLE))
        assertEquals(MonitorStartRules.Indicator.NONE, MonitorStartRules.afterStart(AccessMethod.SHIZUKU, Problem.START))
    }

    @Test
    fun aNetworkStartShowsThatItRan() {
        assertEquals(MonitorStartRules.Indicator.SHOW, MonitorStartRules.afterStart(AccessMethod.NETWORK, null))
        assertEquals(MonitorStartRules.Indicator.SHOW, MonitorStartRules.afterStart(AccessMethod.NETWORK, Problem.START_COMMAND))
    }

    @Test
    fun onlyAMissingNetworkRetriesOnItsOwn() {
        assertEquals(
            MonitorStartRules.Indicator.SHOW_AND_RETRY,
            MonitorStartRules.afterStart(AccessMethod.NETWORK, Problem.NETWORK_UNAVAILABLE)
        )
    }
}
