// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import com.libai4hao.mingji.util.ignoringFailure
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The user's choice to record domains, kept across restarts. The DNS-only VPN runs when Android's
 * current network permits the recorder's plain-DNS upstream; while Private DNS requires encryption,
 * the foreground service stays active but removes the tunnel and lets Android resolve names. The
 * system asks the user once before the first VPN is set up.
 */
class DomainCapture(private val context: Context) {
    private val prefs = context.getSharedPreferences("mingji_settings", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    val running: StateFlow<Boolean> get() = DomainVpnService.running
    /** The foreground service is alive, including while its DNS-only VPN is safely paused. */
    val serviceActive: StateFlow<Boolean> get() = DomainVpnService.serviceActive
    /** The VPN was refused or could not be set up: on, nothing is being recorded. */
    val failed: StateFlow<Boolean> get() = DomainVpnService.failed
    /** Recording is paused because Android requires encrypted DNS on the selected network. */
    val privateDnsPaused: StateFlow<Boolean> get() = DomainVpnService.privateDnsPaused
    /** There is no usable network DNS upstream; the system resolver is left in control. */
    val waitingForNetwork: StateFlow<Boolean> get() = DomainVpnService.waitingForNetwork

    private val vpns = java.util.concurrent.ConcurrentHashMap.newKeySet<Network>()
    private val _vpnPresent = MutableStateFlow(false)
    /**
     * A VPN is up on the phone. While this app's own is not running it is another app's: domains
     * cannot be recorded then, and a proxy VPN hides where apps really connect.
     */
    val vpnPresent: StateFlow<Boolean> = _vpnPresent.asStateFlow()

    init {
        ignoringFailure {
            context.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { vpns += network; _vpnPresent.value = vpns.isNotEmpty() }
                    override fun onLost(network: Network) { vpns -= network; _vpnPresent.value = vpns.isNotEmpty() }
                })
        }
    }

    /** The system's consent screen to show first, or null when the VPN may be set up now. */
    fun consentIntent(): Intent? = runCatching { VpnService.prepare(context) }.getOrNull()

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
        _enabled.value = on
        if (on) DomainVpnService.start(context) else DomainVpnService.stop(context)
    }

    /**
     * Picks recording up again if it was left on and the consent still stands: when the phone starts
     * or the app is updated, and whenever the app comes back to the screen. Both are broadcasts the
     * system lets start a foreground service from, since the user already chose to record.
     */
    fun resume() {
        if (!_enabled.value) return
        if (serviceActive.value) {
            if (privateDnsPaused.value || waitingForNetwork.value) {
                // Re-read each network's capabilities and LinkProperties from the system when the
                // app returns, as a safety net for OEMs that delay or omit a policy callback while
                // the foreground service is paused.
                DomainVpnService.refresh(context)
            }
        } else if (DomainResume.should(_enabled.value, serviceActive.value, consentIntent() != null)) {
            DomainVpnService.start(context)
        }
    }

    /** Recording was stopped from its notification; the choice follows, so it is not set up again unasked. */
    fun onStopped() = forget()

    /** The VPN was taken away from outside; the choice follows, so it is not set up again unasked. */
    fun onRevoked() = forget()

    private fun forget() {
        prefs.edit().putBoolean(KEY_ENABLED, false).apply()
        _enabled.value = false
    }

    private companion object {
        const val KEY_ENABLED = "record_domains"
    }
}
