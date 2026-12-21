// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import com.libai4hao.mingji.util.ignoringFailure
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Wireless-debugging pairing and the on-demand ADB shell connection.
 *
 * The connection exists only to start the shell-identity monitor; the monitor outlives it.
 * The app can reuse an existing loopback listener if explicitly enabled and verified. It never
 * starts the system's classic TCP listener.
 */
class AirModePairingManager(
    private val context: Context,
    private val appScope: CoroutineScope,
    private val notificationController: AirModeNotificationController,
    private val log: PairingLog
) {
    enum class PairingState { IDLE, DISCOVERING, AWAITING_CODE, PAIRING, CONNECTING, CONNECTED }
    enum class PairingTrustState { UNPAIRED, PAIRED, PAIRING_REQUIRED }
    enum class PairingInput { NOTIFICATION, APP }

    data class ActiveAirEndpoint(val host: String, val port: Int, val source: String)

    private companion object {
        const val PAIRING_SERVICE_TIMEOUT_MS = 20_000L
        const val PAIRING_TIMEOUT_MS = 20_000L
        const val EARLY_CONNECT_DISCOVERY_MS = 30_000L
        const val KEY_PAIRED = "adb_paired"
        const val KEY_PAIRING_REQUIRED = "adb_pairing_required"
        const val KEY_LAST_CONNECT_PORT = "adb_last_connect_port"
        const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    }

    private val prefs = context.getSharedPreferences("mingji_adb", Context.MODE_PRIVATE)
    /** The local ports that may still be open, and whether one is kept across a connection. */
    private val records = LoopbackRecords(context)

    private val _persistenceEnabled = MutableStateFlow(records.persistenceEnabled())
    val persistenceEnabled: StateFlow<Boolean> = _persistenceEnabled.asStateFlow()

    val hasLocalAdbPort: Boolean get() = _persistenceEnabled.value && records.verified() != null

    /**
     * Whether adbd may be restarted now. Opening or closing the local port restarts adbd, and the
     * system then ends every process adbd started, the monitor among them, wherever it detached to.
     * The app says no while the monitor runs; the change waits for the next start or stop.
     */
    @Volatile var adbdRestartAllowed: () -> Boolean = { true }

    /** A classic listener previously opened by Mingji may still need to be closed. */
    val localListenerClosePending: Boolean get() = records.saved() != null
    @Volatile private var automaticReconnectSuspended = true
    private val _state = MutableStateFlow(PairingState.IDLE)
    val state: StateFlow<PairingState> = _state.asStateFlow()
    /** Whether the phone trusts our key, and the port remembered with it. */
    private val trust = PairingTrust(
        storedRequired = prefs.getBoolean(KEY_PAIRING_REQUIRED, false),
        storedPaired = prefs.getBoolean(KEY_PAIRED, false),
        keyExists = privateKeyFile().exists(),
        storeFlags = { paired, required ->
            prefs.edit().apply {
                if (paired) putBoolean(KEY_PAIRED, true) else remove(KEY_PAIRED)
                if (required) putBoolean(KEY_PAIRING_REQUIRED, true) else remove(KEY_PAIRING_REQUIRED)
            }.apply()
        },
        rememberPort = { port ->
            prefs.edit().apply { if (port != null) putInt(KEY_LAST_CONNECT_PORT, port) else remove(KEY_LAST_CONNECT_PORT) }.apply()
        },
        rememberedPort = prefs.getInt(KEY_LAST_CONNECT_PORT, -1).takeIf { it in 1..65535 }
    )
    val pairingTrustState: StateFlow<PairingTrustState> = trust.state
    val isPairingRequired: Boolean
        get() = trust.state.value == PairingTrustState.PAIRING_REQUIRED
    val isShellReady: Boolean
        get() = _state.value == PairingState.CONNECTED && activeConnection != null

    // Blocking shell reads run on recyclable threads so a timed-out read never pins a caller.
    private val shellTimeoutExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "adb-shell-timeout").apply { isDaemon = true }
    }

    private val _failure = MutableStateFlow<AirPairingFailure?>(null)
    val failure: StateFlow<AirPairingFailure?> = _failure.asStateFlow()

    val isPreviouslyPaired: Boolean
        get() = trust.state.value == PairingTrustState.PAIRED && privateKeyFile().exists()

    private var pendingPairingEndpoints = emptyList<InetSocketAddress>()
    private var pairingClient: AirPairingClient? = null
    @Volatile private var activeConnection: AirAdbClient? = null
    @Volatile private var activeEndpoint: ActiveAirEndpoint? = null
    private var pairingTimeoutJob: Job? = null
    private var discoveryTimeoutJob: Job? = null
    private var queuedPairCode: String? = null
    @Volatile private var pairingInput = PairingInput.NOTIFICATION
    // A callback has not established Wi-Fi availability at process startup.
    @Volatile private var wifiTransportAvailable: Boolean? = null
    private val _wirelessTransportReady = MutableStateFlow(false)
    val wirelessTransportReady: StateFlow<Boolean> = _wirelessTransportReady.asStateFlow()

    // Serialize discovery callbacks, attempt completion, and cancellation on the manager.
    private val nsdResolver = AirNsdResolver()
    /** The search for the system's pairing dialog: its instance, its rescan and its generation. */
    private val search = PairingSearch(
        context = context,
        appScope = appScope,
        nsdResolver = nsdResolver,
        log = log,
        lock = this,
        state = { _state.value },
        queuedCode = { queuedPairCode != null },
        pendingEndpoints = { pendingPairingEndpoints.size },
        onEndpoints = { endpoints ->
            val queued = queuedPairCode
            if (queued != null) {
                doExecutePairing(endpoints, queued, rediscoverOnEndpointFailure = false)
            } else {
                pendingPairingEndpoints = endpoints
                moveToAwaitingCode()
            }
        }
    )
    private var pairingAttemptGeneration = 0L
    @Volatile private var wifiNetworkGeneration = 0L
    /** The connection advertisement watched while pairing, kept for the connect that follows. */
    private val earlyWatch = EarlyConnectWatch(
        context = context,
        appScope = appScope,
        nsdResolver = nsdResolver,
        log = log,
        lock = this,
        pairingInProgress = { pairingInProgress() },
        wifiGeneration = { wifiNetworkGeneration },
        wifiUnavailable = { wifiTransportAvailable == false },
        windowMs = EARLY_CONNECT_DISCOVERY_MS
    )
    private val connectionMutex = Mutex()
    /** The attempt being made to open the ADB shell, with the checks on the shell it opened. */
    private val attempt: AdbConnectAttempt by lazy {
        AdbConnectAttempt(
            context = context,
            appScope = appScope,
            nsdResolver = nsdResolver,
            log = log,
            lock = this,
            mutex = connectionMutex,
            records = records,
            loadKey = { loadOrCreateAdbKey() },
            verifiedLocalPort = { records.verified()?.takeIf { _persistenceEnabled.value } },
            wifiAvailable = { wifiTransportAvailable },
            wirelessEnabled = { isWirelessDebuggingEnabled() },
            wifiSettingsPort = { getAdbWifiPort() },
            lastConnectPort = { trust.lastConnectPort },
            persistenceEnabled = { _persistenceEnabled.value },
            secureSettingsGranted = { hasSecureSettingsPermission() },
            restoreWireless = { restoreWirelessDebugging() },
            connecting = { _state.value == PairingState.CONNECTING },
            wifiGeneration = { wifiNetworkGeneration },
            activeConnection = { activeConnection },
            blocked = { isConnectionBlockedByPairingRequirement() },
            suspended = { automaticReconnectSuspended },
            sink = object : AdbConnectAttempt.Sink {
                override fun failed(generation: Long, failure: AirPairingFailure, diagnostic: String) =
                    failConnection(generation, failure, diagnostic)

                override fun pairingRequired(generation: Long, diagnostic: String) =
                    markPairingRequired(generation, diagnostic)

                override fun connected(
                    generation: Long,
                    connection: AirAdbClient,
                    endpoint: ActiveAirEndpoint,
                    uid: Int,
                    connectPort: Int?
                ): Boolean = onAttemptConnected(generation, connection, endpoint, uid, connectPort)
            }
        )
    }

    init {
        if (isPairingRequired) {
            trust.requireNewPairing()
            _failure.value = AirPairingFailure.PAIRING_REQUIRED
        }
        runCatching {
            context.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(ADB_WIFI_ENABLED), false, object : ContentObserver(null) {
                    override fun onChange(selfChange: Boolean) = onWirelessDebuggingChanged()
                }
            )
        }.onFailure { log.event("could not observe Wireless debugging availability: ${it.javaClass.simpleName}") }
    }

    private val adbKeyProtector = AndroidKeystoreAdbKeyProtector()

    private fun privateKeyFile(): File = File(context.filesDir, "adb_key")
    private fun publicKeyFile(): File = File(context.filesDir, "adb_key.pub")

    private fun loadOrCreateAdbKey(replaceInvalidKey: Boolean = false): AirAdbKey =
        AirAdbKey.loadOrCreate(privateKeyFile(), publicKeyFile(), adbKeyProtector, replaceInvalidKey) { error ->
            log.event("local ADB key rejected: ${error.diagnostic}")
        }

    /**
     * Starts looking for the system's pairing dialog, or switches an ongoing search to [input]. An
     * ongoing search keeps its endpoint; one that went quiet is started again.
     */
    @Synchronized
    private fun startDiscovery(input: PairingInput): Boolean {
        if (_state.value in setOf(PairingState.DISCOVERING, PairingState.AWAITING_CODE)) {
            if (input == PairingInput.APP) {
                if (pairingInput != input) {
                    pairingInput = input
                    notificationController.cancel()
                    _failure.value = null
                }
            } else {
                if (!showPairingCodeNotification(alert = false)) return false
                pairingInput = input
            }
            search.resumeWhenQuiet()
            earlyWatch.start()
            return true
        }
        if (_state.value != PairingState.IDLE) return false
        if (input == PairingInput.NOTIFICATION) {
            val availability = notificationController.availability()
            if (availability != AirPairingNotificationAvailability.AVAILABLE) {
                _failure.value = pairingNotificationFailure(availability)
                log.event("pairing discovery withheld: notification=${availability.name.lowercase()}")
                return false
            }
        }
        automaticReconnectSuspended = false
        _failure.value = null
        queuedPairCode = null
        pendingPairingEndpoints = emptyList()
        stopConnectAttempt()
        pairingInput = input
        _state.value = PairingState.DISCOVERING
        log.pairingEvent("pairing discovery started input=${input.name.lowercase()} wireless=${isWirelessDebuggingEnabled()}")
        if (input == PairingInput.APP) {
            notificationController.cancel()
        } else if (!showPairingCodeNotification(alert = false)) {
            // Prepare a silent RemoteInput while foreground so it remains usable if frozen.
            // Alert only after discovering the service opened by the system pairing-code dialog.
            return false
        }
        search.start()
        earlyWatch.start()
        return true
    }

    private fun pairingInProgress(): Boolean =
        _state.value in setOf(PairingState.DISCOVERING, PairingState.AWAITING_CODE, PairingState.PAIRING)

    /**
     * Called as Wireless debugging is opened for pairing. The system gives its code dialog a new port
     * each time it opens, so a found endpoint is dropped and the search starts again.
     */
    @Synchronized
    fun preparePairingSettings() {
        if (_state.value !in setOf(PairingState.DISCOVERING, PairingState.AWAITING_CODE) || queuedPairCode != null) return
        if (pairingInput == PairingInput.NOTIFICATION && !showPairingCodeNotification(alert = false)) return
        pendingPairingEndpoints = emptyList()
        _state.value = PairingState.DISCOVERING
        search.start()
        earlyWatch.start()
    }

    @Synchronized
    fun stopDiscovery() {
        if (!pairingInProgress()) return
        automaticReconnectSuspended = true
        clearPairingAttempt()
        earlyWatch.stop()
        _failure.value = AirPairingFailure.PAIRING_REQUIRED.takeIf { isPairingRequired }
        notificationController.cancel()
        _state.value = PairingState.IDLE
    }

    /** Leaving the in-app code pad ends a search it started, but not a code already submitted. */
    @Synchronized
    fun stopInAppPairing() {
        if (stopsWithInAppPad(pairingInput == PairingInput.NOTIFICATION, queuedPairCode != null, _state.value)) {
            stopDiscovery()
        }
    }

    private fun clearPairingAttempt() {
        pairingAttemptGeneration++
        pairingTimeoutJob?.cancel()
        pairingTimeoutJob = null
        pairingClient?.ignoringFailure { close() }
        pairingClient = null
        discoveryTimeoutJob?.cancel()
        discoveryTimeoutJob = null
        queuedPairCode = null
        pendingPairingEndpoints = emptyList()
        search.stop()
    }

    /**
     * Opens an ADB shell with the trusted key. [restoreWirelessDebugging] turns the system switch
     * back on and is reserved for an explicit user request; background paths never change it.
     */
    @Synchronized
    fun reconnect(restoreWirelessDebugging: Boolean): Boolean = when (reconnectDecision(
        previouslyPaired = isPreviouslyPaired,
        shellReady = isShellReady,
        state = _state.value,
        wifiAvailable = wifiTransportAvailable,
        hasLocalAdbPort = hasLocalAdbPort
    )) {
        ReconnectDecision.NOT_PAIRED -> false
        ReconnectDecision.ALREADY_CONNECTED -> true
        ReconnectDecision.CONNECTING -> true
        ReconnectDecision.BUSY -> false
        ReconnectDecision.WIFI_UNAVAILABLE -> {
            _failure.value = AirPairingFailure.WIFI_UNAVAILABLE
            false
        }
        ReconnectDecision.START -> {
            automaticReconnectSuspended = false
            _failure.value = null
            _state.value = PairingState.CONNECTING
            startConnectDiscovery(restoreWirelessDebugging)
            true
        }
    }

    @Synchronized
    fun onWifiNetworkChanged(trigger: String, wifiAvailable: Boolean) {
        val availabilityChanged = wifiTransportAvailable != wifiAvailable
        wifiTransportAvailable = wifiAvailable
        wifiNetworkGeneration++
        if (pairingInProgress()) {
            earlyWatch.stop()
            earlyWatch.start()
        }
        if (!availabilityChanged) return
        updateWirelessTransportReady()
        if (!isPreviouslyPaired || automaticReconnectSuspended || pairingInProgress()) return
        log.event("wifi transport changed trigger=${trigger.take(40)} available=$wifiAvailable state=${_state.value}")
        // The local channel does not ride on Wi-Fi: a shell on it, or one being opened, carries on.
        if (hasLocalAdbPort && (activeEndpoint?.source == LOCAL_PORT_SOURCE || _state.value == PairingState.CONNECTING)) {
            if (!wifiAvailable && _failure.value == AirPairingFailure.WIFI_UNAVAILABLE) _failure.value = null
            return
        }
        stopConnectAttempt()
        markShellDown("Wi-Fi transport changed")
        if (wifiAvailable || hasLocalAdbPort) {
            _failure.value = null
            _state.value = PairingState.CONNECTING
            startConnectDiscovery(restoreWirelessDebugging = false)
        } else {
            _failure.value = AirPairingFailure.WIFI_UNAVAILABLE
        }
    }

    fun hasSecureSettingsPermission(): Boolean =
        context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    @Synchronized
    private fun onWirelessDebuggingChanged() {
        updateWirelessTransportReady()
        if (!pairingInProgress()) return
        when (isWirelessDebuggingEnabled()) {
            false -> earlyWatch.stop()
            true -> earlyWatch.start()
            null -> Unit
        }
    }

    @Synchronized
    private fun updateWirelessTransportReady() {
        _wirelessTransportReady.value = wifiTransportAvailable == true && isWirelessDebuggingEnabled() != false
    }

    fun isWirelessDebuggingEnabled(): Boolean? = readDebuggingFlag(ADB_WIFI_ENABLED)

    private fun readDebuggingFlag(name: String): Boolean? = runCatching {
        val value = Settings.Global.getInt(context.contentResolver, name)
        when {
            value == 1 -> true
            // Android 17+ can redact debugging flags to 0 for third-party apps; treat 0 as unknown.
            Build.VERSION.SDK_INT >= 37 && value == 0 -> null
            else -> false
        }
    }.getOrNull()

    private fun restoreWirelessDebugging(): Boolean {
        if (!isPreviouslyPaired || wifiTransportAvailable == false || !hasSecureSettingsPermission()) return false
        if (isWirelessDebuggingEnabled() == true) return true
        log.event("wireless debugging restored on user request")
        return runCatching { Settings.Global.putInt(context.contentResolver, ADB_WIFI_ENABLED, 1) }.getOrDefault(false)
    }

    @Synchronized
    fun requestPairingFromNotification(session: String?, input: String?, hasResults: Boolean) {
        fun record(result: String) = log.pairingEvent(
            "pairing notification input result=$result has_results=$hasResults input_length=${input?.length ?: -1}"
        )
        when (pairingInputGate(
            notificationInput = pairingInput == PairingInput.NOTIFICATION,
            sessionMatches = session != null && session == notificationController.currentPairingSession(),
            queuedCodePresent = queuedPairCode != null,
            state = _state.value,
            input = input,
            previouslyPaired = isPreviouslyPaired
        )) {
            PairingInputGate.STALE_SESSION -> record("stale_session")
            PairingInputGate.ALREADY_IN_PROGRESS -> record("already_in_progress")
            PairingInputGate.REJECTED_INPUT -> {
                record(if (!hasResults) "missing_results" else if (input == null) "missing_field" else "invalid_input")
                _failure.value = checkNotNull(pairingInputFailure(input))
                notificationController.cancel()
                showPairingCodeNotification(alert = true)
            }
            PairingInputGate.RESTORED_SESSION -> {
                automaticReconnectSuspended = false
                stopConnectAttempt()
                _state.value = PairingState.DISCOVERING
                record("session_restored")
                requestPairing(checkNotNull(input?.trim()))
            }
            PairingInputGate.ACCEPTED -> {
                record("received")
                requestPairing(checkNotNull(input?.trim()))
            }
        }
    }

    @Synchronized
    fun submitInAppPairingCode(code: String): Boolean {
        if (pairingInput != PairingInput.APP ||
            _state.value !in setOf(PairingState.DISCOVERING, PairingState.AWAITING_CODE)) return false
        if (!isPairingCode(code)) {
            _failure.value = AirPairingFailure.INVALID_PAIRING_CODE
            return false
        }
        log.pairingEvent("pairing app input received")
        requestPairing(code)
        return true
    }

    private fun requestPairing(code: String) {
        if (_state.value !in setOf(PairingState.DISCOVERING, PairingState.AWAITING_CODE)) {
            _failure.value = AirPairingFailure.PAIRING_REQUEST_UNAVAILABLE
            ignoringFailure { notificationController.showPairingUnavailable() }
            return
        }
        _failure.value = null
        earlyWatch.start()
        val endpoints = pendingPairingEndpoints
        if (endpoints.isNotEmpty()) {
            doExecutePairing(endpoints, code, rediscoverOnEndpointFailure = true)
        } else {
            waitForPairingService(code)
        }
    }

    private fun waitForPairingService(code: String) {
        queuedPairCode = code
        pendingPairingEndpoints = emptyList()
        log.pairingEvent("pairing code received; waiting for the pairing endpoint")
        val attemptGeneration = pairingAttemptGeneration
        if (pairingInput == PairingInput.NOTIFICATION) {
            ignoringFailure { notificationController.showPairingWaitingForService(PAIRING_SERVICE_TIMEOUT_MS) }
        }
        // The code is in: show it as pairing while the dialog's endpoint is still being looked for.
        _state.value = PairingState.PAIRING
        if (!search.isRunning) search.start()
        discoveryTimeoutJob?.cancel()
        discoveryTimeoutJob = appScope.launch {
            delay(PAIRING_SERVICE_TIMEOUT_MS)
            synchronized(this@AirModePairingManager) {
                if (pairingAttemptGeneration == attemptGeneration && queuedPairCode != null) {
                    awaitNewPairingCode(
                        AirPairingFailure.PAIRING_SERVICE_NOT_FOUND,
                        "pairing endpoint discovery timed out after code submission"
                    )
                }
            }
        }
    }

    private fun moveToAwaitingCode() {
        // A new dialog was found: an earlier attempt's failure no longer applies.
        _failure.value = null
        if (pairingInput == PairingInput.NOTIFICATION && !showPairingCodeNotification(alert = true)) return
        search.stop()
        _state.value = PairingState.AWAITING_CODE
    }

    private fun showPairingCodeNotification(alert: Boolean): Boolean {
        val postResult = notificationController.showPairingRequest(_failure.value, alert = alert)
        if (postResult.posted) return true
        log.event("pairing code notification unavailable: ${postResult.availability.name.lowercase()} ${postResult.detail.take(160)}")
        stopDiscovery()
        _failure.value = pairingNotificationFailure(postResult.availability)
        return false
    }

    private fun pairingNotificationFailure(availability: AirPairingNotificationAvailability): AirPairingFailure =
        when (availability) {
            AirPairingNotificationAvailability.PERMISSION_REQUIRED -> AirPairingFailure.NOTIFICATION_PERMISSION_REQUIRED
            AirPairingNotificationAvailability.APP_NOTIFICATIONS_DISABLED -> AirPairingFailure.APP_NOTIFICATIONS_DISABLED
            AirPairingNotificationAvailability.CHANNEL_DISABLED -> AirPairingFailure.NOTIFICATION_CHANNEL_DISABLED
            AirPairingNotificationAvailability.POST_FAILED,
            AirPairingNotificationAvailability.AVAILABLE -> AirPairingFailure.NOTIFICATION_POST_FAILED
        }

    /**
     * Ends a failed attempt and waits for a new code. The endpoint is dropped, since a new code means a
     * new dialog and port, so the state is DISCOVERING; the next code or settings visit listens again.
     */
    private fun awaitNewPairingCode(failure: AirPairingFailure, diagnostic: String) {
        clearPairingAttempt()
        earlyWatch.stop()
        _failure.value = failure
        _state.value = PairingState.DISCOVERING
        log.pairingEvent("failure=${failure.name} $diagnostic")
        if (pairingInput == PairingInput.NOTIFICATION) showPairingCodeNotification(alert = true)
    }

    private fun doExecutePairing(
        endpoints: List<InetSocketAddress>,
        code: String,
        rediscoverOnEndpointFailure: Boolean
    ) {
        clearPairingAttempt()
        val attemptGeneration = pairingAttemptGeneration
        _failure.value = null
        if (pairingInput == PairingInput.NOTIFICATION) {
            ignoringFailure { notificationController.showPairingSubmitted(PAIRING_TIMEOUT_MS) }
        }
        _state.value = PairingState.PAIRING
        pairingTimeoutJob = appScope.launch {
            delay(PAIRING_TIMEOUT_MS)
            synchronized(this@AirModePairingManager) {
                if (pairingAttemptGeneration == attemptGeneration) {
                    awaitNewPairingCode(AirPairingFailure.PAIRING_TIMEOUT, "pairing timed out waiting for the system service")
                }
            }
        }
        appScope.launch(Dispatchers.IO) {
            var stage = "local_key"
            val result = runCatching {
                synchronized(this@AirModePairingManager) {
                    if (pairingAttemptGeneration != attemptGeneration) return@launch
                }
                val key = loadOrCreateAdbKey(replaceInvalidKey = true)
                for ((index, endpoint) in endpoints.withIndex()) {
                    val client = synchronized(this@AirModePairingManager) {
                        if (pairingAttemptGeneration != attemptGeneration) return@launch
                        AirPairingClient(endpoint, code, key, heldByApp = { PortOwner.heldByApp(context, it) }) { step ->
                            stage = step
                            log.pairingEvent("pairing stage=$step address=${endpoint.address.localAdbAddressKind()} port=${endpoint.port}")
                        }.also { pairingClient = it }
                    }
                    try {
                        return@runCatching client.pair()
                    } catch (error: PairingEndpointException) {
                        if (index == endpoints.lastIndex) throw error
                    }
                }
                error("No pairing endpoints")
            }
            synchronized(this@AirModePairingManager) {
                if (pairingAttemptGeneration != attemptGeneration) return@launch
                val error = result.exceptionOrNull()
                val ending = pairingEnding(
                    succeeded = result.getOrNull() == true,
                    error = error,
                    stage = stage,
                    rediscoverOnEndpointFailure = rediscoverOnEndpointFailure
                )
                when (ending) {
                    PairingEnding.Accepted -> {
                        val candidates = earlyWatch.candidates
                        earlyWatch.stop()
                        clearPairingAttempt()
                        markPairingTrusted()
                        log.pairingEvent("pairing accepted; connecting to ADB")
                        if (pairingInput == PairingInput.NOTIFICATION) {
                            ignoringFailure { notificationController.showPairingConnecting() }
                        }
                        _state.value = PairingState.CONNECTING
                        startConnectDiscovery(restoreWirelessDebugging = false, afterPairing = true, earlyCandidates = candidates)
                    }
                    PairingEnding.Rediscover -> {
                        clearPairingAttempt()
                        log.pairingEvent("previously discovered pairing endpoint unavailable; rediscovering")
                        waitForPairingService(code)
                    }
                    is PairingEnding.Failed -> awaitNewPairingCode(ending.failure,
                        "pairing failed stage=$stage error=${error?.javaClass?.simpleName} cause=${error?.cause?.javaClass?.simpleName}")
                }
            }
        }
    }

    fun pairingDiagnostics(): String = log.pairingDiagnostics()

    private fun getAdbWifiPort(): Int? = runCatching {
        Settings.Global.getString(context.contentResolver, "adb_wifi_port")?.toIntOrNull()?.takeIf { it in 1..65535 }
    }.getOrNull() ?: readAdbPortProperty("service.adb.tls.port")

    private fun isConnectionBlockedByPairingRequirement(): Boolean =
        !isPreviouslyPaired || _state.value in setOf(PairingState.DISCOVERING, PairingState.AWAITING_CODE, PairingState.PAIRING)

    @Synchronized
    private fun failConnection(generation: Long, failure: AirPairingFailure, diagnostic: String) {
        if (!isCurrentConnectAttempt(generation)) return
        automaticReconnectSuspended = true
        stopConnectAttempt()
        _failure.value = failure
        _state.value = PairingState.IDLE
        log.pairingEvent("failure=${failure.name} $diagnostic")
        ignoringFailure { notificationController.showConnectionFailure(failure) }
    }

    @Synchronized
    private fun markPairingRequired(generation: Long, diagnostic: String) {
        if (!isCurrentConnectAttempt(generation)) return
        automaticReconnectSuspended = true
        stopConnectAttempt()
        trust.requireNewPairing()
        _failure.value = AirPairingFailure.PAIRING_REQUIRED
        _state.value = PairingState.IDLE
        log.pairingEvent("failure=PAIRING_REQUIRED $diagnostic")
        ignoringFailure { notificationController.showPairingRequired() }
    }

    private fun markPairingTrusted(connectPort: Int? = null) = trust.markTrusted(connectPort)

    private fun isCurrentConnectAttempt(generation: Long): Boolean =
        isCurrentAttempt(generation, attempt.currentGeneration, _state.value)

    private fun stopConnectAttempt() = attempt.stop()

    @Synchronized
    private fun markShellDown(message: String, connection: AirAdbClient? = activeConnection) {
        if (connection !== activeConnection) {
            connection?.close()
            return
        }
        activeConnection?.close()
        activeConnection = null
        activeEndpoint = null
        if (_state.value == PairingState.CONNECTED || _state.value == PairingState.CONNECTING) {
            _state.value = PairingState.IDLE
        }
        log.event("shell down: ${message.take(200)}")
    }

    private fun startConnectDiscovery(
        restoreWirelessDebugging: Boolean,
        afterPairing: Boolean = false,
        earlyCandidates: EarlyConnectWatch.Candidates? = null
    ) {
        attempt.start(restoreWirelessDebugging, afterPairing, earlyCandidates)
    }

    private fun onAttemptConnected(
        generation: Long,
        connection: AirAdbClient,
        endpoint: ActiveAirEndpoint,
        uid: Int,
        connectPort: Int?
    ): Boolean {
        if (!isCurrentConnectAttempt(generation)) return false
        activeConnection = connection
        activeEndpoint = endpoint
        markPairingTrusted(connectPort = connectPort)
        _failure.value = null
        log.pairingEvent("ADB shell connected source=${endpoint.source} uid=$uid")
        ignoringFailure { notificationController.showPairingSucceeded() }
        _state.value = PairingState.CONNECTED
        return true
    }

    fun isUsbDebuggingEnabled(): Boolean? = readDebuggingFlag(Settings.Global.ADB_ENABLED)

    fun setPersistenceEnabled(on: Boolean) {
        records.setPersistenceEnabled(on)
        _persistenceEnabled.value = on
        log.event("loopback reuse ${if (on) "enabled" else "disabled"}")
    }

    /**
     * Turns persistence off and closes the local port, by asking adbd to return to USB mode. The port
     * stays recorded when that cannot be confirmed, so it can be closed later.
     */
    suspend fun disablePersistence(): Boolean {
        setPersistenceEnabled(false)
        if (!adbdRestartAllowed()) {
            log.event("local listener close deferred: adbd restart not allowed now")
            return false
        }
        return closeLocalListener()
    }

    /** Closes a port left open by [disablePersistence] while adbd could not be restarted. */
    suspend fun closePendingLocalListener(): Boolean =
        if (localListenerClosePending && adbdRestartAllowed()) closeLocalListener() else false

    private suspend fun closeLocalListener(): Boolean = connectionMutex.withLock {
        val port = records.saved() ?: run {
            records.forgetSaved()
            return@withLock true
        }
        val connection = activeConnection ?: AirAdbClient(LOCAL_ADB_HOST, port, loadOrCreateAdbKey(), allowUserAuthorization = true,
            heldByApp = { PortOwner.heldByApp(context, it) })
        val attempt = runCatching {
            if (connection !== activeConnection) connection.connect()
            val legacyPort = connection.shell("getprop service.adb.tcp.port")
            if (legacyPort.exitCode != 0) return@runCatching false
            if (legacyPort.output.trim().toIntOrNull() != port) return@runCatching true
            val addresses = connection.shell("getprop service.adb.listen_addrs")
            if (addresses.exitCode != 0) return@runCatching false
            if (addresses.output.isNotBlank()) return@runCatching true
            connection.restartUsb()
            repeat(20) {
                if (runCatching { java.net.Socket().use { it.connect(InetSocketAddress(LOCAL_ADB_HOST, port), 250) } }.isFailure) return@runCatching true
                delay(250)
            }
            false
        }
        // The polling loop above suspends, so a cancelled close must not be taken for "not closed".
        attempt.exceptionOrNull()?.let { if (it is CancellationException) throw it }
        val closed = attempt.getOrDefault(false)
        if (connection !== activeConnection) connection.ignoringFailure { close() }
        log.event("local listener close port=$port closed=$closed")
        if (closed) {
            records.forgetSaved()
            markShellDown("local listener closed")
        } else {
            _failure.value = AirPairingFailure.LOCAL_PORT_CLOSE_FAILED
        }
        closed
    }

    /** Runs a command on the live shell. A transport failure closes the connection. */
    fun shell(command: String, timeoutMs: Long = 15_000L): AdbShellResult? {
        val conn = activeConnection ?: return null
        val future = shellTimeoutExecutor.submit<AdbShellResult> { conn.shell(command) }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            markShellDown("shell timeout after ${timeoutMs}ms", conn)
            null
        } catch (error: Exception) {
            if (error is InterruptedException) {
                future.cancel(true)
                Thread.currentThread().interrupt()
            }
            markShellDown("shell error: ${(error.cause ?: error).javaClass.simpleName}", conn)
            null
        }
    }

    /** Closes the shell and stops all reconnection; the monitor keeps running on its own. */
    @Synchronized
    fun disconnect(keepPairingInProgress: Boolean = false) {
        if (keepPairingInProgress && pairingInProgress()) return
        automaticReconnectSuspended = true
        clearPairingAttempt()
        earlyWatch.stop()
        stopConnectAttempt()
        markShellDown("ADB session closed")
        _state.value = PairingState.IDLE
        if (!keepPairingInProgress || !isPairingRequired) notificationController.cancel()
    }

    @Synchronized
    fun resetPairing() {
        disconnect()
        trust.reset()
        records.forgetVerified()
        privateKeyFile().delete()
        publicKeyFile().delete()
        _failure.value = null
    }

    @Synchronized
    fun startRequiredPairing(input: PairingInput): Boolean {
        if (pairingInProgress()) return startDiscovery(input)
        if (isPairingRequired) disconnect()
        return startDiscovery(input)
    }
}

/** The pairing dialog offers six digits; anything else is not a code the system issued. */
internal fun isPairingCode(code: String): Boolean = code.length == 6 && code.all { it in '0'..'9' }
