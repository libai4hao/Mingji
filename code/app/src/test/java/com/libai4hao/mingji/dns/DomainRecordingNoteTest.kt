// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which note the settings row shows under "Record domains", and its priority order. */
class DomainRecordingNoteTest {

    private fun note(
        refused: Boolean = false,
        enabled: Boolean = true,
        running: Boolean = false,
        failed: Boolean = false,
        privateDnsPaused: Boolean = false,
        waitingForNetwork: Boolean = false,
        vpnPresent: Boolean = false
    ) = domainRecordingNote(refused, enabled, running, failed, privateDnsPaused, waitingForNetwork, vpnPresent)

    @Test fun aRefusedConsentIsReportedFirst() {
        assertEquals(DomainRecordingNote.REFUSED,
            note(refused = true, enabled = false, privateDnsPaused = true, waitingForNetwork = true, vpnPresent = true))
    }

    @Test fun anotherAppsVpnIsReportedWhenTheTunnelIsNotRunning() {
        // Also applies while paused: the tunnel is down and another app holds the one VPN slot.
        assertEquals(DomainRecordingNote.OTHER_VPN,
            note(privateDnsPaused = true, vpnPresent = true))
    }

    @Test fun ourOwnRunningVpnIsNotMistakenForAnotherApp() {
        assertEquals(DomainRecordingNote.DEFAULT, note(running = true, vpnPresent = true))
    }

    @Test fun privateDnsPauseIsShownWhileEnabled() {
        assertEquals(DomainRecordingNote.PRIVATE_DNS_PAUSED,
            note(privateDnsPaused = true, waitingForNetwork = true, failed = true))
    }

    @Test fun waitingForNetworkIsShownWhileEnabled() {
        assertEquals(DomainRecordingNote.WAITING_NETWORK,
            note(waitingForNetwork = true, failed = true))
    }

    @Test fun aPausedOrWaitingServiceIsNotShownAsStoppedWhenDisabled() {
        assertEquals(DomainRecordingNote.DEFAULT, note(enabled = false, privateDnsPaused = true))
        assertEquals(DomainRecordingNote.DEFAULT, note(enabled = false, waitingForNetwork = true))
    }

    @Test fun failedIsShownBeforeStopped() {
        assertEquals(DomainRecordingNote.FAILED, note(failed = true))
    }

    @Test fun enabledButNotRunningIsShownAsStopped() {
        assertEquals(DomainRecordingNote.STOPPED, note())
    }

    @Test fun disabledAndIdleShowsTheDescription() {
        assertEquals(DomainRecordingNote.DEFAULT, note(enabled = false))
    }
}