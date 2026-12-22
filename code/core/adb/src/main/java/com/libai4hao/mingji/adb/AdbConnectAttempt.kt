// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicLong

/** The address a connection needs no Wi-Fi for, and the source recorded for it. */
internal const val LOCAL_ADB_HOST = "127.0.0.1"
internal const val LOCAL_PORT_SOURCE = "loopback"

private const val TLS_CONNECT_SERVICE = "_adb-tls-connect._tcp"
private const val HEALTH_CHECK_MARKER = "mingji_adb_ready"
private const val HEALTH_CHECK_COMMAND = "echo $HEALTH_CHECK_MARKER"
private const val PAIRING_KEY_SETTLE_MS = 1_000L
private const val EARLY_CONNECT_SOCKET_TIMEOUT_MS = 2_000
private const val CONNECT_TIMEOUT_MS = 25_000L
private const val CONNECT_GRACE_MS = 10_000L
private const val CONNECT_GRACE_WHEN_REPORTED_OFF_MS = 3_000L
private const val CONNECT_GRACE_BEFORE_RESTORE_MS = 5_000L
private const val CONNECT_GRACE_AFTER_ENABLE_MS = 12_000L

/**
 * One attempt at opening the ADB shell: the listeners to try in order, the key to offer, and the
 * checks that say the shell it opened is the shell asked for. The attempt owns its own generation,
 * so a stop or a new attempt makes whatever the old one is still doing harmless.
 */
internal class AdbConnectAttempt(
    private val context: Context,
    private val appScope: CoroutineScope,
    private val nsdResolver: AirNsdResolver,
    private val log: PairingLog,
    private val lock: Any,
    private val mutex: Mutex,
    private val records: LoopbackRecords,
    private val loadKey: () -> AirAdbKey,
    private val verifiedLocalPort: () -> Int?,
    private val wifiAvailable: () -> Boolean?,
    private val wirelessEnabled: () -> Boolean?,
    private val wifiSettingsPort: () -> Int?,
    private val lastConnectPort: () -> Int?,
    private val persistenceEnabled: () -> Boolean,
    private val secureSettingsGranted: () -> Boolean,
    private val restoreWireless: () -> Boolean,
    private val connecting: () -> Boolean,
    private val wifiGeneration: () -> Long,
    private val activeConnection: () -> AirAdbClient?,
    private val blocked: () -> Boolean,
    private val suspended: () -> Boolean,
    private val sink: Sink
) {
    /** What the attempt reports back; the manager keeps the trust flags and the visible state. */
    internal interface Sink {
        fun failed(generation: Long, failure: AirPairingFailure, diagnostic: String)
        fun pairingRequired(generation: Long, diagnostic: String)
        fun connected(
            generation: Long,
            connection: AirAdbClient,
            endpoint: AirModePairingManager.ActiveAirEndpoint,
            uid: Int,
            connectPort: Int?
        ): Boolean
    }

    private class ConnectProgress {
        @Volatile var stage = "connection_discovery"
        @Volatile var endpointFound = false

        fun endpointFailure() = AirAdbConnectionFailurePolicy.endpointFailure(endpointFound)
    }

    private val generation = AtomicLong()
    val currentGeneration: Long get() = generation.get()

    private var scanJob: Job? = null
    private var discovery: AirMdnsDiscovery? = null
    private var pending: AirAdbClient? = null

    private fun isCurrent(candidate: Long): Boolean =
        candidate == generation.get() && connecting()

    fun stop() {
        generation.incrementAndGet()
        scanJob?.cancel()
        scanJob = null
        pending?.abort()
        pending = null
        discovery?.stop()
        discovery = null
    }

    fun start(
        restoreWirelessDebugging: Boolean,
        afterPairing: Boolean = false,
        earlyCandidates: EarlyConnectWatch.Candidates? = null
    ) {
        if (blocked() || suspended()) return
        stop()
        val attemptGeneration = generation.get()
        val progress = ConnectProgress()
        scanJob = appScope.launch(Dispatchers.IO) {
            val deadline = launch {
                delay(CONNECT_TIMEOUT_MS)
                sink.failed(attemptGeneration, progress.endpointFailure(), "stage=${progress.stage} reason=timeout")
            }
            try {
                // Android persists the newly authorized key after the pairing exchange completes.
                if (afterPairing) delay(PAIRING_KEY_SETTLE_MS)
                connectToAvailableEndpoint(attemptGeneration, restoreWirelessDebugging, afterPairing, earlyCandidates, progress)
            } catch (error: CancellationException) {
                throw error
            } catch (_: InvalidAdbPrivateKeyException) {
                sink.pairingRequired(attemptGeneration, "stage=local_key reason=invalid")
            } catch (error: AdbKeyUnavailableException) {
                sink.failed(
                    attemptGeneration, AirPairingFailure.PAIRING_KEY_UNAVAILABLE,
                    "stage=local_key reason=unavailable: ${error.diagnostic}"
                )
            } catch (error: Exception) {
                sink.failed(
                    attemptGeneration, AirPairingFailure.ADB_CONNECTION_FAILED,
                    "stage=${progress.stage} error=${error.javaClass.simpleName}"
                )
            } finally {
                deadline.cancel()
                synchronized(lock) {
                    if (attemptGeneration == generation.get()) {
                        discovery?.stop()
                        discovery = null
                        scanJob = null
                    }
                }
            }
        }
    }

    private suspend fun connectToAvailableEndpoint(
        attemptGeneration: Long,
        restoreWirelessDebugging: Boolean,
        afterPairing: Boolean,
        earlyCandidates: EarlyConnectWatch.Candidates?,
        progress: ConnectProgress
    ) {
        val key by lazy {
            progress.stage = "local_key"
            loadKey()
        }
        var retryNewAuthorization = afterPairing
        var rejectionSource: String? = null
        suspend fun tryEndpoint(
            host: String,
            port: Int,
            source: String,
            currentEndpoint: Boolean = false,
            early: Boolean = false
        ): Boolean {
            if (currentEndpoint || early) progress.endpointFound = true
            while (isCurrent(attemptGeneration)) {
                currentCoroutineContext().ensureActive()
                try {
                    return doConnect(host, port, source, attemptGeneration, key,
                        allowLocalAuthorization = restoreWirelessDebugging, progress = progress,
                        socketTimeoutMs = EARLY_CONNECT_SOCKET_TIMEOUT_MS.takeIf { early })
                } catch (error: Exception) {
                    if (!AirAdbConnectionFailurePolicy.requiresPairing(error)) throw error
                    log.pairingEvent("stage=adb_authorization source=$source port=$port reason=rejected")
                    if (!retryNewAuthorization || early) {
                        if (currentEndpoint) rejectionSource = source
                        return false
                    }
                    retryNewAuthorization = false
                    log.pairingEvent("waiting for Android to register the newly paired key")
                    delay(PAIRING_KEY_SETTLE_MS)
                }
            }
            return false
        }

        val localPort = verifiedLocalPort()
        if (localPort != null && tryEndpoint(LOCAL_ADB_HOST, localPort, LOCAL_PORT_SOURCE)) return
        if (wifiAvailable() == false) {
            val failure = if (localPort == null) AirPairingFailure.WIFI_UNAVAILABLE else AirPairingFailure.LOCAL_ADB_CONNECTION_FAILED
            sink.failed(attemptGeneration, failure, "stage=wireless_transport reason=wifi_unavailable")
            return
        }
        currentCoroutineContext().ensureActive()
        val wirelessOn = wirelessEnabled()
        var turnedOn = restoreWirelessDebugging && wirelessOn == false && restoreWireless()
        val settingsPort = wifiSettingsPort()
        val ports = AirAdbPortPolicy.connectPorts(
            lastPort = lastConnectPort(),
            settingsPort = settingsPort
        )
        // A working saved loopback port needs neither mDNS nor a multicast lock.
        for (port in ports) {
            if (tryEndpoint(LOCAL_ADB_HOST, port, "known_port_loopback", currentEndpoint = port == settingsPort)) return
        }
        val advertised = Channel<List<InetSocketAddress>>(Channel.CONFLATED)
        synchronized(lock) {
            if (!isCurrent(attemptGeneration)) return
            discovery = AirMdnsDiscovery(
                context = context, appScope = appScope, serviceType = TLS_CONNECT_SERVICE,
                onResolved = { advertised.trySend(it) },
                onLocalPortFound = { progress.endpointFound = true },
                onDiagnostic = { detail -> log.pairingEvent("stage=connection_discovery $detail") },
                resolver = nsdResolver
            ).also { it.start() }
        }
        if (ports.isNotEmpty()) {
            for (address in localWifiAddresses(context)) {
                val host = address.hostAddress ?: continue
                for (port in ports) {
                    if (tryEndpoint(host, port, "known_port_wifi", currentEndpoint = port == settingsPort)) return
                }
            }
        }
        if (earlyCandidates != null) {
            for (endpoint in earlyCandidates.endpoints) {
                if (earlyCandidates.wifiGeneration != wifiGeneration()) break
                val host = endpoint.address.hostAddress ?: continue
                val source = "pairing_mdns_${endpoint.address.localAdbAddressKind()}"
                if (tryEndpoint(host, endpoint.port, source, early = true)) return
            }
        }
        progress.stage = "connection_discovery"
        val canRestoreIfUnknown = wirelessOn == null && restoreWirelessDebugging && secureSettingsGranted()
        val grace = when {
            turnedOn -> CONNECT_GRACE_AFTER_ENABLE_MS
            wirelessOn == false -> CONNECT_GRACE_WHEN_REPORTED_OFF_MS
            canRestoreIfUnknown -> CONNECT_GRACE_BEFORE_RESTORE_MS
            else -> CONNECT_GRACE_MS
        }
        var endpoints = withTimeoutOrNull(grace) { advertised.receive() }.orEmpty()
        if (endpoints.isEmpty() && !progress.endpointFound && canRestoreIfUnknown && restoreWireless()) {
            turnedOn = true
            endpoints = withTimeoutOrNull(CONNECT_GRACE_AFTER_ENABLE_MS) { advertised.receive() }.orEmpty()
        }
        // An advertised listener can become ready after a cached-port attempt.
        for (endpoint in endpoints) {
            // Use the numeric address already validated by discovery.
            val host = endpoint.address.hostAddress ?: continue
            val source = "mdns_${endpoint.address.localAdbAddressKind()}"
            if (tryEndpoint(host, endpoint.port, source, currentEndpoint = true)) return
        }
        val rejected = rejectionSource
        when (connectEnding(rejected, wirelessOn, turnedOn, progress.endpointFound)) {
            ConnectEnding.PAIRING_REQUIRED -> sink.pairingRequired(
                attemptGeneration, "stage=adb_authorization reason=current_endpoint_rejected source=$rejected"
            )
            ConnectEnding.WIRELESS_DEBUGGING_OFF -> sink.failed(
                attemptGeneration, AirPairingFailure.WIRELESS_DEBUGGING_OFF, "stage=wireless_transport reason=debugging_off"
            )
            ConnectEnding.ENDPOINTS_UNREACHABLE -> sink.failed(
                attemptGeneration, progress.endpointFailure(), "stage=${progress.stage} reason=endpoints_failed"
            )
            ConnectEnding.ENDPOINT_NOT_FOUND -> sink.failed(
                attemptGeneration, progress.endpointFailure(), "stage=${progress.stage} reason=no_endpoint"
            )
        }
    }

    private suspend fun doConnect(
        host: String,
        port: Int,
        source: String,
        attemptGeneration: Long,
        key: AirAdbKey,
        allowLocalAuthorization: Boolean,
        progress: ConnectProgress,
        socketTimeoutMs: Int?
    ): Boolean = mutex.withLock {
        val local = source == LOCAL_PORT_SOURCE
        val connection = synchronized(lock) {
            if (!isCurrent(attemptGeneration)) return@withLock false
            AirAdbClient(host, port, key, allowUserAuthorization = local && allowLocalAuthorization, requireTls = !local,
                heldByApp = { PortOwner.heldByApp(context, it) })
                .also { client ->
                    client.onConnectStage = { stage -> progress.stage = stage }
                    client.probeSocketTimeoutMs = socketTimeoutMs
                    pending = client
                }
        }
        try {
            connection.connect()
            currentCoroutineContext().ensureActive()
            progress.stage = "shell_health"
            val healthOutput = runCatching { connection.shell(HEALTH_CHECK_COMMAND) }.getOrElse { error ->
                if (!local) sink.failed(
                    attemptGeneration, AirPairingFailure.ADB_HEALTH_CHECK_FAILED,
                    "stage=shell_health error=${error::class.java.simpleName}"
                )
                return@withLock false
            }
            if (healthOutput.exitCode != 0 || healthOutput.output.lineSequence().none { it.trim() == HEALTH_CHECK_MARKER }) {
                if (!local) sink.failed(attemptGeneration, AirPairingFailure.ADB_HEALTH_RESPONSE_MISSING, "stage=shell_health reason=missing_marker")
                return@withLock false
            }
            progress.stage = "shell_identity"
            val identityOutput = runCatching { connection.shell("id -u") }.getOrElse { error ->
                if (!local) sink.failed(
                    attemptGeneration, AirPairingFailure.ADB_IDENTITY_CHECK_FAILED,
                    "stage=shell_identity error=${error::class.java.simpleName}"
                )
                return@withLock false
            }
            val uid = identityOutput.uid
            if (uid != AdbShellResult.ANDROID_SHELL_UID) {
                val failure = if (uid == null) AirPairingFailure.ADB_IDENTITY_RESPONSE_MISSING else AirPairingFailure.ADB_WRONG_IDENTITY
                val diagnostic = "stage=shell_identity reason=unexpected_uid source=$source uid=$uid exit=${identityOutput.exitCode}"
                if (local) records.forgetVerified()
                if (!local || wifiAvailable() == false) sink.failed(attemptGeneration, failure, diagnostic)
                else log.event(diagnostic)
                return@withLock false
            }
            currentCoroutineContext().ensureActive()
            val loopback = if (local || persistenceEnabled()) loopbackPort(connection) else null
            synchronized(lock) {
                if (!isCurrent(attemptGeneration)) return@withLock false
                if (local && loopback != port) {
                    records.forgetVerified()
                    return@withLock false
                }
                if (!local && persistenceEnabled()) {
                    if (loopback == null) records.forgetVerified() else records.rememberVerified(loopback)
                }
                sink.connected(
                    attemptGeneration, connection,
                    AirModePairingManager.ActiveAirEndpoint(host, port, source),
                    uid, port.takeUnless { local }
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (!local && AirAdbConnectionFailurePolicy.requiresPairing(error)) throw error
            if (isCurrent(attemptGeneration)) {
                log.pairingEvent(
                    "stage=${progress.stage} source=$source port=$port error=${error.javaClass.simpleName}"
                )
            }
            false
        } finally {
            synchronized(lock) {
                if (pending === connection) pending = null
                if (activeConnection() !== connection) connection.close()
            }
        }
    }

    private fun loopbackPort(connection: AirAdbClient): Int? = runCatching {
        val addresses = connection.shell("getprop service.adb.listen_addrs")
        val listeners = connection.shell("ss -ltn")
        if (addresses.exitCode == 0 && listeners.exitCode == 0) {
            LoopbackAdbPort.verified(addresses.output, listeners.output)
        } else null
    }.getOrNull()
}
