// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import com.libai4hao.mingji.adb.AirModePairingManager.PairingTrustState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairingTrustTest {
    private val flags = mutableListOf<Pair<String, Boolean>>()
    private val ports = mutableListOf<Int?>()

    private fun trust(required: Boolean = false, paired: Boolean = false, keyExists: Boolean = false, port: Int? = null) =
        PairingTrust(
            storedRequired = required, storedPaired = paired, keyExists = keyExists,
            storeFlags = { p, r -> flags.add("paired=$p" to r) },
            rememberPort = { ports.add(it) },
            rememberedPort = port
        )

    @Test fun `nothing stored means unpaired`() {
        assertEquals(PairingTrustState.UNPAIRED, trust().state.value)
    }

    @Test fun `a stored pair with the key is paired`() {
        assertEquals(PairingTrustState.PAIRED, trust(paired = true, keyExists = true).state.value)
    }

    @Test fun `a stored pair without the key needs a new code`() {
        assertEquals(PairingTrustState.PAIRING_REQUIRED, trust(paired = true).state.value)
    }

    @Test fun `a stored requirement wins over a stored pair`() {
        assertEquals(PairingTrustState.PAIRING_REQUIRED, trust(required = true, paired = true, keyExists = true).state.value)
    }

    @Test fun `trusting the key writes it once, with the port`() {
        val t = trust(required = true)
        t.markTrusted(connectPort = 37_001)
        assertEquals(PairingTrustState.PAIRED, t.state.value)
        assertEquals(listOf("paired=true" to false), flags)
        assertEquals(listOf<Int?>(37_001), ports)
        assertEquals(37_001, t.lastConnectPort)
    }

    @Test fun `trusting without a port keeps the one remembered`() {
        val t = trust(paired = true, keyExists = true, port = 40_000)
        t.markTrusted()
        assertEquals(40_000, t.lastConnectPort)
        assertEquals(listOf("paired=true" to false), flags)
        assertEquals(0, ports.size)
    }

    @Test fun `requiring a new code forgets the port`() {
        val t = trust(paired = true, keyExists = true, port = 40_000)
        t.requireNewPairing()
        assertEquals(PairingTrustState.PAIRING_REQUIRED, t.state.value)
        assertNull(t.lastConnectPort)
        assertEquals(listOf("paired=false" to true), flags)
        assertEquals(listOf<Int?>(null), ports)
    }

    @Test fun `a reset clears both flags and the port`() {
        val t = trust(paired = true, keyExists = true, port = 40_000)
        t.reset()
        assertEquals(PairingTrustState.UNPAIRED, t.state.value)
        assertNull(t.lastConnectPort)
        assertEquals(listOf("paired=false" to false), flags)
        assertEquals(listOf<Int?>(null), ports)
    }
}
