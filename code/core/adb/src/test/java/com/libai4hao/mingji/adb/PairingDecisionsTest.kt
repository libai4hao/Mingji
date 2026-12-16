// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The decisions pairing makes before it touches a socket: what the stored state means, what a code is. */
class PairingDecisionsTest {
    @Test
    fun aRequiredPairingOutranksEverythingStored() {
        assertEquals(
            AirModePairingManager.PairingTrustState.PAIRING_REQUIRED,
            pairingTrustState(pairingRequired = true, paired = true, keyExists = true)
        )
    }

    @Test
    fun aPairedPhoneWithItsKeyIsTrusted() {
        assertEquals(
            AirModePairingManager.PairingTrustState.PAIRED,
            pairingTrustState(pairingRequired = false, paired = true, keyExists = true)
        )
    }

    @Test
    fun aPairingWhoseKeyIsGoneHasToBeMadeAgain() {
        assertEquals(
            AirModePairingManager.PairingTrustState.PAIRING_REQUIRED,
            pairingTrustState(pairingRequired = false, paired = true, keyExists = false)
        )
    }

    @Test
    fun aPhoneThatNeverPairedIsUnpaired() {
        assertEquals(
            AirModePairingManager.PairingTrustState.UNPAIRED,
            pairingTrustState(pairingRequired = false, paired = false, keyExists = false)
        )
    }

    @Test
    fun onlySixAsciiDigitsAreAPairingCode() {
        assertTrue(isPairingCode("123456"))
        assertTrue(isPairingCode("000000"))
        assertFalse(isPairingCode("12345"))
        assertFalse(isPairingCode("1234567"))
        assertFalse(isPairingCode("12a456"))
        assertFalse(isPairingCode(""))
        // Full-width digits look like six characters but are not the digits the dialog issued.
        assertFalse(isPairingCode("１２３４５６"))
    }
}
