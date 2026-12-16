// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.access.AccessMethod

/**
 * Whether a resume trigger may start the monitor, and if not, which of the reasons it hit first.
 *
 * A resume is only for a session whose monitor went away: one that is running, one already being
 * started or stopped, or one with no open session is left to itself. A wireless broadcast may only
 * resume over wireless debugging, and only a way that needs nobody may start unasked.
 */
object ResumeRules {
    fun skipReason(
        running: Boolean,
        busy: String?,
        openSession: Boolean,
        requireWirelessTransport: Boolean,
        wirelessTransportReady: Boolean,
        method: AccessMethod,
        unattended: Boolean
    ): String? = when {
        running -> "monitor running"
        busy != null -> "busy $busy"
        !openSession -> "no open session"
        requireWirelessTransport && (!wirelessTransportReady || method != AccessMethod.WIRELESS) ->
            "wireless debugging unavailable"
        !unattended -> "$method not ready"
        else -> null
    }
}
