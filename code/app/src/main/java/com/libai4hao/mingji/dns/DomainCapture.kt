// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import com.libai4hao.mingji.ignoringFailure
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
 * The user's choice to record domains, kept across restarts. On, the DNS-only VPN runs whenever the
 * phone is on: it is set up again after a restart or an update, so a reboot does not end the record
 * without the user knowing. The system asks the user once before the first VPN is set up.
 */
class DomainCapture(private val context: Context) {
    private val prefs = context.getSharedPreferences("mingji_settings", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    val running: StateFlow<Boolean> get() = DomainVpnService.running
    /** The VPN was refused or could not be set up: on, nothing is being recorded. */
    val failed: StateFlow<Boolean> get() = DomainVpnService.failed
    val strictPrivateDns: StateFlow<Boolean> get() = DomainVpnService.strictPrivateDns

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
        if (DomainResume.should(_enabled.value, running.value, consentIntent() != null)) {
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
