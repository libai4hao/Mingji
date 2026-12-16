// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.InetSocketAddress

/**
 * The connection advertisement watched while pairing, so the connect phase has somewhere to go the
 * moment a code is accepted.
 *
 * Only the advertisement is watched here; no TCP connection is opened. The watch ends when the
 * service goes away or the pairing window does, and what it saw is kept for the connection attempt.
 */
internal class EarlyConnectWatch(
    private val context: Context,
    private val appScope: CoroutineScope,
    private val nsdResolver: AirNsdResolver,
    private val log: PairingLog,
    private val lock: Any,
    private val pairingInProgress: () -> Boolean,
    private val wifiGeneration: () -> Long,
    private val wifiUnavailable: () -> Boolean,
    private val windowMs: Long,
    private val serviceType: String = "_adb-tls-connect._tcp"
) {
    /** Endpoints seen by one Wi-Fi network, so a network change drops what the last one taught. */
    class Candidates(val wifiGeneration: Long, val endpoints: List<InetSocketAddress>)

    private var discovery: AirMdnsDiscovery? = null
    private var timeout: Job? = null

    var candidates: Candidates? = null
        private set

    fun start() {
        if (discovery != null || wifiUnavailable()) return
        lateinit var watching: AirMdnsDiscovery
        watching = AirMdnsDiscovery(
            context = context,
            appScope = appScope,
            serviceType = serviceType,
            resolver = nsdResolver,
            onResolved = { endpoints ->
                synchronized(lock) {
                    if (discovery === watching && pairingInProgress() && candidates?.endpoints != endpoints) {
                        candidates = Candidates(wifiGeneration(), endpoints)
                        log.pairingEvent("stage=connection_discovery cached_while_pairing port=${endpoints.first().port}")
                    }
                }
            },
            onDiagnostic = { detail -> log.pairingEvent("stage=connection_discovery early $detail") },
            onLocalServiceLost = {
                synchronized(lock) {
                    if (discovery === watching) {
                        stop()
                        log.pairingEvent("stage=connection_discovery early_service_lost")
                    }
                }
            }
        )
        discovery = watching
        watching.start()
        timeout = appScope.launch {
            delay(windowMs)
            synchronized(lock) { if (discovery === watching) stop() }
        }
    }

    fun stop() {
        timeout?.cancel()
        timeout = null
        discovery?.stop()
        discovery = null
        candidates = null
    }
}
