// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import android.content.Context
import com.libai4hao.mingji.adb.AirModePairingManager.PairingState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.InetSocketAddress

/**
 * When the search for the system's pairing dialog listens, looks again, and pauses.
 *
 * The dialog carries a port that changes each time it opens, so the search is restarted a couple of
 * times before it is let go; nothing is open while it pauses, and opening Wireless debugging again or
 * submitting a code starts it over.
 */
object PairingSearchRules {
    const val REFRESH_MS = 8_000L
    const val RESTART_GAP_MS = 250L
    const val RESTARTS = 2

    /** No endpoint yet, and either still looking for the dialog or holding a code for it. */
    fun searching(pendingEndpoints: Int, state: PairingState, queuedCode: Boolean): Boolean =
        pendingEndpoints == 0 &&
            (state == PairingState.DISCOVERING || (state == PairingState.PAIRING && queuedCode))

    /** Still looking for the dialog with no code held: a quiet search may listen again, and the last one may pause. */
    fun stillLooking(state: PairingState, queuedCode: Boolean): Boolean =
        state == PairingState.DISCOVERING && !queuedCode
}

/**
 * The search itself: its discovery, its rescan and the generation that tells a stale callback apart.
 *
 * Everything runs under the manager's lock, given here, so a callback and the rescan see the same
 * state the manager does.
 */
internal class PairingSearch(
    private val context: Context,
    private val appScope: CoroutineScope,
    private val nsdResolver: AirNsdResolver,
    private val log: PairingLog,
    private val lock: Any,
    private val state: () -> PairingState,
    private val queuedCode: () -> Boolean,
    private val pendingEndpoints: () -> Int,
    private val onEndpoints: (List<InetSocketAddress>) -> Unit
) {
    private var discovery: AirMdnsDiscovery? = null
    private var refreshJob: Job? = null
    private var generation = 0L

    /** A rescan is under way, so the search need not be started again. */
    val isRunning: Boolean get() = refreshJob?.isActive == true

    private fun searching(): Boolean = PairingSearchRules.searching(pendingEndpoints(), state(), queuedCode())

    /** A search that went quiet (see [start]) listens again; a running one carries on. */
    fun resumeWhenQuiet() {
        if (!isRunning && PairingSearchRules.stillLooking(state(), queuedCode())) start()
    }

    fun start() {
        refreshJob?.cancel()
        install()
        refreshJob = appScope.launch {
            repeat(PairingSearchRules.RESTARTS) {
                delay(PairingSearchRules.REFRESH_MS)
                synchronized(lock) {
                    if (!isActive || !searching()) return@launch
                    generation++
                    discovery?.stop()
                    discovery = null
                }
                delay(PairingSearchRules.RESTART_GAP_MS)
                synchronized(lock) {
                    if (!isActive || !searching()) return@launch
                    install()
                }
            }
            delay(PairingSearchRules.REFRESH_MS)
            synchronized(lock) {
                // Stop listening and release the multicast lock. The state stays DISCOVERING, since the dialog
                // was not found; opening Wireless debugging again or submitting a code listens again.
                if (isActive && PairingSearchRules.stillLooking(state(), queuedCode())) {
                    stop()
                    log.event("pairing discovery paused without an endpoint")
                }
            }
        }
    }

    fun stop() {
        generation++
        refreshJob?.cancel()
        refreshJob = null
        discovery?.stop()
        discovery = null
    }

    private fun install() {
        val generation = ++this.generation
        discovery?.stop()
        discovery = AirMdnsDiscovery(
            context = context,
            appScope = appScope,
            serviceType = "_adb-tls-pairing._tcp",
            onResolved = { endpoints ->
                synchronized(lock) {
                    if (generation != this.generation || !searching()) return@AirMdnsDiscovery
                    onEndpoints(endpoints)
                }
            },
            onDiagnostic = { detail -> log.pairingEvent("stage=pairing_discovery $detail") },
            resolver = nsdResolver
        ).also { it.start() }
    }
}
