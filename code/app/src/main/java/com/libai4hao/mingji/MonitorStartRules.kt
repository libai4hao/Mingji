// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.access.AccessMethod
import com.libai4hao.mingji.adb.NetworkAdb
import com.libai4hao.mingji.MonitorController.Problem

/**
 * The decisions the controller makes while starting the monitor, kept out of its coroutine so they
 * can be checked without a probe, a shell or a device. Each is called from exactly one place in
 * [MonitorController] and changes nothing on its own.
 */
internal object MonitorStartRules {
    /**
     * Whether a resume may reopen the session it left open. A resume is a background path: it must
     * not start anything the user would have to answer, and a wireless-only trigger must not reopen
     * a session over another connection.
     */
    fun resumeAllowed(
        hasOpenSession: Boolean,
        unattended: Boolean,
        method: AccessMethod,
        wirelessTransportReady: Boolean,
        requireWirelessTransport: Boolean
    ): Boolean = hasOpenSession && unattended &&
        (!requireWirelessTransport || (method == AccessMethod.WIRELESS && wirelessTransportReady))

    /** Whether the chosen way can start the monitor without asking the user anything. */
    fun canStartUnattended(
        method: AccessMethod,
        paired: Boolean,
        savedNetworkPort: Int?,
        rootReady: Boolean,
        shizukuReady: Boolean
    ): Boolean = when (method) {
        AccessMethod.WIRELESS -> paired
        AccessMethod.NETWORK -> savedNetworkPort != null
        AccessMethod.ROOT -> rootReady
        AccessMethod.SHIZUKU -> shizukuReady
    }

    /**
     * What the start leaves behind. A monitor that answered after the wait ran out still counts as
     * started, and a start that finished after the user switched methods says nothing about the
     * method that is now chosen.
     */
    fun settledProblem(problem: Problem?, probeReady: Boolean, methodChanged: Boolean): Problem? =
        problem.takeUnless { probeReady || methodChanged }

    /** Why a network start did not get the monitor running, or null when it did. */
    fun networkProblem(result: NetworkAdb.Result, launchExitCode: Int): Problem? = when (result) {
        is NetworkAdb.Result.Ready -> if (launchExitCode == 0) null else Problem.START_COMMAND
        is NetworkAdb.Result.NeedsAuthorization -> Problem.NETWORK_AUTHORIZATION
        NetworkAdb.Result.WrongIdentity -> Problem.NETWORK_IDENTITY
        NetworkAdb.Result.KeyUnavailable -> Problem.NETWORK_KEY
        NetworkAdb.Result.Unavailable -> Problem.NETWORK_UNAVAILABLE
    }

    enum class Indicator { NONE, SHOW, SHOW_AND_RETRY }

    /** The indicator after a start, and whether the network path should try again on its own. */
    fun afterStart(method: AccessMethod, problem: Problem?): Indicator = when {
        method != AccessMethod.NETWORK -> Indicator.NONE
        problem == Problem.NETWORK_UNAVAILABLE -> Indicator.SHOW_AND_RETRY
        else -> Indicator.SHOW
    }
}
