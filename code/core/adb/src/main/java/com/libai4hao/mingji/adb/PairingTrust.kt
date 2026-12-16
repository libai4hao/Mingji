// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import com.libai4hao.mingji.adb.AirModePairingManager.PairingTrustState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the stored pairing state says before any connection is attempted. */
internal fun pairingTrustState(
    pairingRequired: Boolean, paired: Boolean, keyExists: Boolean
): PairingTrustState = when {
    pairingRequired -> PairingTrustState.PAIRING_REQUIRED
    paired && keyExists -> PairingTrustState.PAIRED
    paired -> PairingTrustState.PAIRING_REQUIRED
    else -> PairingTrustState.UNPAIRED
}

/**
 * Whether this phone trusts the key Mingji presented, and the connect port remembered with it.
 *
 * The two flags are stored separately from the port: a connection accepted without a port leaves the
 * port remembered from before, while needing a new code or a reset forgets it.
 */
internal class PairingTrust(
    storedRequired: Boolean,
    storedPaired: Boolean,
    keyExists: Boolean,
    private val storeFlags: (paired: Boolean, required: Boolean) -> Unit,
    private val rememberPort: (Int?) -> Unit,
    rememberedPort: Int? = null
) {
    private val _state = MutableStateFlow(pairingTrustState(storedRequired, storedPaired, keyExists))
    val state: StateFlow<PairingTrustState> = _state.asStateFlow()

    /** The port the last successful connection ended on, when one is remembered. */
    var lastConnectPort: Int? = rememberedPort
        private set

    /** A new key was paired and accepted: the phone trusts it, and no new code is needed. */
    fun markTrusted(connectPort: Int? = null) {
        if (connectPort != null) {
            lastConnectPort = connectPort
            rememberPort(connectPort)
        }
        storeFlags(true, false)
        _state.value = PairingTrustState.PAIRED
    }

    /** The phone no longer accepts the key: a new pairing code is needed before a connection. */
    fun requireNewPairing() {
        lastConnectPort = null
        rememberPort(null)
        storeFlags(false, true)
        _state.value = PairingTrustState.PAIRING_REQUIRED
    }

    /** The key and everything remembered with it are gone. */
    fun reset() {
        lastConnectPort = null
        rememberPort(null)
        storeFlags(false, false)
        _state.value = PairingTrustState.UNPAIRED
    }
}
