// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import com.libai4hao.mingji.adb.AirModePairingManager.PairingState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingSearchRulesTest {
    private fun searching(pending: Int, state: PairingState, queued: Boolean) =
        PairingSearchRules.searching(pending, state, queued)

    @Test fun `looking for a dialog it has not found`() {
        assertTrue(searching(0, PairingState.DISCOVERING, queued = false))
    }

    @Test fun `a found endpoint ends the look`() {
        assertFalse(searching(1, PairingState.DISCOVERING, queued = false))
    }

    @Test fun `a code held with no endpoint keeps looking`() {
        assertTrue(searching(0, PairingState.PAIRING, queued = true))
    }

    @Test fun `a code with an endpoint no longer looks`() {
        assertFalse(searching(1, PairingState.PAIRING, queued = true))
    }

    @Test fun `pairing without a code is not a search`() {
        assertFalse(searching(0, PairingState.PAIRING, queued = false))
    }

    @Test fun `states past the dialog do not look`() {
        listOf(PairingState.AWAITING_CODE, PairingState.CONNECTING, PairingState.CONNECTED, PairingState.IDLE)
            .forEach { assertFalse(it.name, searching(0, it, queued = false)) }
    }

    @Test fun `a quiet look with no code starts again`() {
        assertTrue(PairingSearchRules.stillLooking(PairingState.DISCOVERING, queuedCode = false))
    }

    @Test fun `a quiet look with a code does not restart`() {
        assertFalse(PairingSearchRules.stillLooking(PairingState.DISCOVERING, queuedCode = true))
    }

    @Test fun `a look past the dialog does not restart`() {
        listOf(PairingState.PAIRING, PairingState.AWAITING_CODE, PairingState.CONNECTING, PairingState.CONNECTED)
            .forEach { assertFalse(it.name, PairingSearchRules.stillLooking(it, queuedCode = false)) }
    }
}
