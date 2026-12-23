// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.libai4hao.mingji.adb.AdbPairingHost
import com.libai4hao.mingji.adb.AirModeNotificationController
import com.libai4hao.mingji.adb.AirModePairingManager
import com.libai4hao.mingji.adb.PairingLog
import com.libai4hao.mingji.adb.NetworkAdb
import com.libai4hao.mingji.data.AccessRules
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.probe.ProbeClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class MingjiApp : Application(), AdbPairingHost {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log by lazy { PairingLog(File(filesDir, "logs/adb.log")) }
    val notifications by lazy { AirModeNotificationController(this, log) }
    override val pairingManager: AirModePairingManager by lazy {
        AirModePairingManager(this, appScope, notifications, log).also { manager ->
            // A notification reply can recreate this process without opening MainActivity.
            appScope.launch {
                manager.state.first { it == AirModePairingManager.PairingState.CONNECTED }
                storeState.first { it !is StoreState.Opening }
                if (storeState.value is StoreState.Ready) controller
            }
        }
    }
    private val networkAdb by lazy { NetworkAdb(this, appScope, log) }
    val probeClient by lazy { ProbeClient(this) }
    val rules by lazy { AccessRules.load(this) }
    val monitoring by lazy { com.libai4hao.mingji.data.MonitoringPreferences(this) }
    val store by lazy { MingjiStore(this, monitoring.exclusions, rules) }
    val preferences by lazy { AppPreferences(this) }
    val domains by lazy { com.libai4hao.mingji.dns.DomainCapture(this) }
    val access by lazy { com.libai4hao.mingji.access.Access(this) }
    val controller by lazy { MonitorController(this, appScope, pairingManager, networkAdb, probeClient, rules, store, access, monitoring) }

    /**
     * Whether the local record can be opened. The screen shows no page and the controller is not
     * built until this is [Ready]; a record that cannot be opened safely is reported instead of
     * failing on every read, and its file is left as it was.
     */
    sealed interface StoreState {
        data object Opening : StoreState
        data object Ready : StoreState
        /** The record could not be opened safely; the database file was left unchanged. */
        data class Unavailable(val detail: String) : StoreState
    }
    private val _storeState = MutableStateFlow<StoreState>(StoreState.Opening)
    val storeState: StateFlow<StoreState> = _storeState.asStateFlow()

    /** How long building the controller took, 0 until it is built; exportable with the diagnostics. */
    @Volatile
    var controllerBuiltMs = 0L
        private set

    private val wifiNetworks = ConcurrentHashMap.newKeySet<Network>()

    override fun onCreate() {
        super.onCreate()
        preferences.applyTheme()
        probeClient.register()
        // The first screen asks for the controller as soon as it is laid out. Building it here, off the
        // main thread, leaves that to wait only for what is left of the work.
        appScope.launch(Dispatchers.IO) {
            // Open the local record first: a newer record that cannot be set aside stops
            // initialization here, before the controller or any page reads from it.
            val failure = runCatching { store.writableDatabase }.exceptionOrNull()
            if (failure != null) {
                android.util.Log.e(TAG, "local record unavailable", failure)
                _storeState.value = StoreState.Unavailable(failure.message ?: failure.javaClass.simpleName)
                return@launch
            }
            _storeState.value = StoreState.Ready
            // What building it costs, timed where it happens: the first screen can wait at most this
            // long for it, so it is the ceiling any way of readying the controller later could save.
            val started = android.os.SystemClock.elapsedRealtime()
            controller
            controllerBuiltMs = android.os.SystemClock.elapsedRealtime() - started
            android.util.Log.i(TAG, "controller built in $controllerBuiltMs ms")
        }
        ContextCompat.registerReceiver(this, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.data?.schemeSpecificPart in monitoring.exclusions.value.active) {
                    appScope.launch {
                        storeState.first { it !is StoreState.Opening }
                        if (storeState.value is StoreState.Ready) controller.refreshMonitoringPackages()
                    }
                }
            }
        }, IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") }, ContextCompat.RECEIVER_EXPORTED)
        watchWifi()
        domains.resume()
    }

    /** Pairing and the ADB connection run over Wi-Fi; the manager only needs to know if it exists. */
    private fun watchWifi() {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        connectivity.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifiNetworks += network
                pairingManager.onWifiNetworkChanged("available", true)
            }

            override fun onLost(network: Network) {
                wifiNetworks -= network
                pairingManager.onWifiNetworkChanged("lost", wifiNetworks.isNotEmpty())
            }
        })
    }

    private companion object {
        const val TAG = "MingjiApp"
    }
}
