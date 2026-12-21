// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import android.util.Log
import com.libai4hao.mingji.MonitorController.Busy
import com.libai4hao.mingji.MonitorController.Problem
import com.libai4hao.mingji.access.Access
import com.libai4hao.mingji.access.AccessMethod
import com.libai4hao.mingji.access.ShizukuShell
import com.libai4hao.mingji.adb.AirModePairingManager
import com.libai4hao.mingji.adb.AirModePairingManager.PairingState
import com.libai4hao.mingji.adb.AirModePairingManager.PairingTrustState
import com.libai4hao.mingji.adb.NetworkAdb
import com.libai4hao.mingji.data.MingjiStorage
import com.libai4hao.mingji.data.MingjiSync
import com.libai4hao.mingji.probe.IProbeService
import com.libai4hao.mingji.probe.ProbeClient
import com.libai4hao.mingji.util.ignoringFailure
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs the monitor's session lifecycle: starting it over any access method, resuming an interrupted
 * session, checking/retrying the network ADB endpoint, and stopping or ending a session. The shared
 * lifecycle and sync state live in [MonitorLifecycle] and [MonitorSyncState]; this class only sequences
 * the steps and calls back into the controller for bookkeeping that belongs to the app UI (opening a
 * session, showing notices, rebuilding the report).
 */
internal class MonitorSessionFlow(
    private val scope: CoroutineScope,
    private val lifecycle: MonitorLifecycle,
    private val syncState: MonitorSyncState,
    private val pairing: AirModePairingManager,
    private val networkAdb: NetworkAdb,
    private val probe: ProbeClient,
    private val access: Access,
    private val store: MingjiStorage,
    private val sync: MingjiSync,
    private val manageLock: Mutex,
    private val probeState: StateFlow<IProbeService?>,
    private val probeService: () -> IProbeService?,
    private val probeConfiguration: () -> String,
    private val ownPermissionsCommand: () -> String,
    private val openSessionIfNone: () -> Unit,
    private val showIndicator: () -> Unit,
    private val endSession: (Long) -> Unit,
    private val showSessionChanged: (Boolean) -> Unit,
    private val refresh: () -> Unit,
    private val note: (String, Throwable?) -> Unit
) {
    fun ensureNetworkAdbChecked() {
        if (lifecycle.networkCheck.value.result == null) checkNetworkAdb()
    }

    /** Selecting the method checks the local endpoint without opening an Android authorization prompt. */
    fun checkNetworkAdb(port: Int? = null, authorize: Boolean = false) {
        if (access.method.value != AccessMethod.NETWORK) return
        lifecycle.checkNetwork({ networkAdb.use(port, allowAuthorization = authorize) }) { result ->
            if (result is NetworkAdb.Result.Ready) {
                networkAdb.rememberPort(result.port)
                lifecycle.updateProblem { if (MonitorNoticeRules.isNetworkProblem(it)) null else it }
                resumeInterrupted("network ADB configured")
            }
        }
    }

    /** Retry a briefly unavailable local endpoint while this process remains alive. */
    private fun scheduleNetworkRetry() {
        lifecycle.scheduleNetworkRetry(
            canSchedule = { store.sessions().any { it.end == null } },
            shouldContinue = {
                probeService() == null && access.method.value == AccessMethod.NETWORK &&
                    lifecycle.current.problem == Problem.NETWORK_UNAVAILABLE
            },
            retry = { resumeInterrupted("network ADB retry").join() }
        )
    }

    /**
     * When a session is still open but no monitor is connected (after an app update, a restart of the
     * phone, or a monitor that was ended), starts it again the way it was started, so an interruption
     * does not silently end monitoring. A monitor that only lost touch with the app offers itself
     * again within seconds, so this waits a moment first. Only a channel that needs nobody is used:
     * Wireless debugging is not turned on unasked, and a root or Shizuku prompt is not opened.
     * [launched] is given by a receiver holding its broadcast open, and runs once that may be let go.
     */
    fun resumeInterrupted(trigger: String, launched: (() -> Unit)? = null): Job = scope.launch(Dispatchers.IO) {
        resumeInterruptedNow(trigger, launched)
    }

    suspend fun resumeInterruptedNow(
        trigger: String,
        launched: (() -> Unit)? = null,
        requireWirelessTransport: Boolean = false
    ) {
        // Shown as under way from the first moment, not only once a start goes out.
        var waiting = false
        // A held broadcast may be let go from either this wait or the launched start; release it once.
        val release: (() -> Unit)? = launched?.let { callback ->
            val done = AtomicBoolean(false)
            val once: () -> Unit = { if (done.compareAndSet(false, true)) callback() }
            once
        }
        val stopWaiting = {
            if (waiting) {
                waiting = false
                lifecycle.endAwaiting()
            }
        }
        try {
            if (probeService() != null || !store.hasOpenSession()) return
            waiting = lifecycle.beginAwaiting()
            // A monitor restarted by its supervisor, or still offering itself, gets there first. Not while
            // a broadcast is held ([launched]): until it is let go no offer reaches this process, so the
            // start goes out at once and lets it go.
            if (launched == null) withTimeoutOrNull(RESUME_DELAY_MS) { probeState.first { it != null } }
            val skip = ResumeRules.skipReason(
                running = probeService() != null,
                busy = lifecycle.current.busy?.name,
                openSession = store.hasOpenSession(),
                requireWirelessTransport = requireWirelessTransport,
                wirelessTransportReady = pairing.wirelessTransportReady.value,
                method = access.method.value,
                unattended = canStartUnattended()
            )
            Log.i(TAG, "resume ($trigger): ${skip ?: "starting"}")
            if (skip != null) return
            beginMonitorStart(
                restoreWirelessDebugging = false,
                launched = release ?: {},
                resumeOpenSession = true,
                requireWirelessTransport = requireWirelessTransport
            )
            // The start shows itself from here on.
            stopWaiting()
            // Held until the start is settled, so the process is not let go halfway.
            lifecycle.awaitIdle(CONNECT_TIMEOUT_MS + START_TIMEOUT_MS)
        } finally {
            stopWaiting()
            release?.invoke()
        }
    }

    /**
     * Starts the monitor the chosen way. [launched] runs once the start command has gone out, before
     * waiting for the monitor to answer (or when it never goes out): a broadcast receiver holding its
     * broadcast open must let it go then, since the monitor answers with a broadcast of its own, which
     * the system delivers to this process only after the one held.
     */
    fun startMonitor(restoreWirelessDebugging: Boolean = true, launched: () -> Unit = {}) =
        beginMonitorStart(restoreWirelessDebugging, launched)

    private fun beginMonitorStart(
        restoreWirelessDebugging: Boolean,
        launched: () -> Unit,
        resumeOpenSession: Boolean = false,
        requireWirelessTransport: Boolean = false
    ) {
        // Each start path releases the broadcast once the launch command went out, and the finally
        // below covers early returns and failures; [launched] must run only once either way.
        val done = AtomicBoolean(false)
        val launchOnce: () -> Unit = { if (done.compareAndSet(false, true)) launched() }
        // Claimed in one step: a resume and a tap arriving together must not both start one.
        if (!lifecycle.claim(Busy.STARTING)) return launchOnce()
        scope.launch(Dispatchers.IO) {
            val method = access.method.value
            var problem: Problem? = null
            try {
                // Recheck after claiming Busy.STARTING so a finished session cannot be reopened.
                if (resumeOpenSession && !MonitorStartRules.resumeAllowed(
                        hasOpenSession = store.hasOpenSession(),
                        unattended = canStartUnattended(method),
                        method = method,
                        wirelessTransportReady = pairing.wirelessTransportReady.value,
                        requireWirelessTransport = requireWirelessTransport
                    )) return@launch
                if (probeService() != null) {
                    openSessionIfNone()
                    return@launch
                }
                problem = when (method) {
                    AccessMethod.WIRELESS -> startOverWireless(restoreWirelessDebugging, launchOnce)
                    AccessMethod.NETWORK -> startOverNetwork(launchOnce)
                    AccessMethod.ROOT -> startOverRoot(launchOnce)
                    AccessMethod.SHIZUKU -> startOverShizuku(launchOnce)
                }
                if (problem == null || probeService() != null) openSessionIfNone()
            } finally {
                launchOnce()
                // A monitor that answered after the wait ran out still counts as started.
                val settled = MonitorStartRules.settledProblem(
                    problem, probeService() != null, access.method.value != method
                )
                lifecycle.finish(settled)
                when (MonitorStartRules.afterStart(access.method.value, settled)) {
                    MonitorStartRules.Indicator.NONE -> Unit
                    MonitorStartRules.Indicator.SHOW -> showIndicator()
                    MonitorStartRules.Indicator.SHOW_AND_RETRY -> {
                        showIndicator()
                        scheduleNetworkRetry()
                    }
                }
            }
        }
    }

    /** Over Wireless debugging (or its local channel): connect, start, and let ADB go again. */
    private suspend fun startOverWireless(restoreWirelessDebugging: Boolean, launched: () -> Unit): Problem? {
        try {
            if (!pairing.isShellReady) {
                // Not set off (Wi-Fi gone, pairing under way): nothing will connect, so do not wait for it.
                if (!pairing.reconnect(restoreWirelessDebugging = restoreWirelessDebugging)) return Problem.CONNECT
                withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
                    combine(pairing.state, pairing.failure) { state, failure ->
                        state == PairingState.CONNECTED || failure != null
                    }.first { it }
                }
                if (!pairing.isShellReady) return Problem.CONNECT
            }
            val grants = pairing.shell(ownPermissionsCommand()) ?: return Problem.CONNECT
            if (grants.exitCode != 0) Log.w(TAG, "Wireless ADB optional grants not all applied (exit ${grants.exitCode})")
            val start = pairing.shell(probe.startCommand(probeConfiguration())) ?: return Problem.CONNECT
            if (start.exitCode != 0) {
                Log.w(TAG, "Wireless ADB probe launch exited with ${start.exitCode}")
                return Problem.START_COMMAND
            }
            launched()
            return waitForProbe()
        } finally {
            // The monitor does not depend on ADB; never keep the session open.
            pairing.disconnect(keepPairingInProgress = true)
        }
    }

    private suspend fun startOverNetwork(launched: () -> Unit): Problem? {
        val previousCheck = lifecycle.networkCheck.value
        var launchExitCode = 0
        val result = try {
            networkAdb.use { shell ->
                val grants = shell.shell(ownPermissionsCommand())
                if (grants.exitCode != 0) Log.w(TAG, "Network ADB optional grants not all applied (exit ${grants.exitCode})")
                launchExitCode = shell.shell(probe.startCommand(probeConfiguration())).exitCode
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Network ADB could not start the monitor", error)
            return Problem.START
        }
        if (!previousCheck.pending && access.method.value == AccessMethod.NETWORK) {
            lifecycle.recordNetworkResult(previousCheck, result)
        }
        // A ready connection is remembered before the launch result is judged, as before.
        if (result is NetworkAdb.Result.Ready) networkAdb.rememberPort(result.port)
        val failure = MonitorStartRules.networkProblem(result, launchExitCode)
        if (failure != null) {
            if (failure == Problem.START_COMMAND) {
                Log.w(TAG, "Network ADB probe launch exited with $launchExitCode")
            }
            return failure
        }
        launched()
        return waitForProbe()
    }

    private suspend fun startOverRoot(launched: () -> Unit): Problem? {
        val command = ownPermissionsCommand() + "\n" + probe.startCommand(probeConfiguration(), stopWhenDeveloperOff = false)
        if (!access.root.shell(command, PROBE_SHELL_MS)) return Problem.START
        launched()
        return waitForProbe()
    }

    private suspend fun startOverShizuku(launched: () -> Unit): Problem? {
        val shizuku = access.shizuku
        return manageLock.withLock {
            try {
                when (val identity = shizuku.shell("id -u", PROBE_SHELL_MS)) {
                    is ShizukuShell.Result.Failed -> return@withLock identity.reason.startProblem(Problem.SHIZUKU_SHELL)
                    is ShizukuShell.Result.Completed -> if (identity.exitCode != 0 || identity.output.trim() != "2000") {
                        Log.w(SHIZUKU_TAG, "Shell identity check failed (exit=${identity.exitCode})")
                        return@withLock Problem.SHIZUKU_SHELL
                    }
                }
                // These optional grants can be refused even when the shell can start the monitor.
                when (val grants = shizuku.shell(ownPermissionsCommand(), PROBE_SHELL_MS)) {
                    is ShizukuShell.Result.Failed -> Log.w(SHIZUKU_TAG, "Optional grants failed: ${grants.reason}")
                    is ShizukuShell.Result.Completed -> if (grants.exitCode != 0) {
                        Log.w(SHIZUKU_TAG, "Optional grants exited with ${grants.exitCode}")
                    }
                }
                // Started with root, the monitor keeps running when developer options are off.
                val stopWhenDeveloperOff = !shizuku.refresh().root
                when (val start = shizuku.shell(probe.startCommand(probeConfiguration(), stopWhenDeveloperOff), START_TIMEOUT_MS)) {
                    is ShizukuShell.Result.Failed -> return@withLock start.reason.startProblem(Problem.START_COMMAND)
                    is ShizukuShell.Result.Completed -> if (start.exitCode != 0) {
                        Log.w(SHIZUKU_TAG, "Probe launch exited with ${start.exitCode}")
                        return@withLock Problem.START_COMMAND
                    }
                }
                launched()
                waitForProbe().also {
                    if (it != null) Log.w(SHIZUKU_TAG, "Probe did not reply within ${START_TIMEOUT_MS}ms")
                }
            } finally {
                shizuku.release()
            }
        }
    }

    private suspend fun waitForProbe(): Problem? =
        if (withTimeoutOrNull(START_TIMEOUT_MS) { probeState.first { it != null } } == null) Problem.START_NO_REPLY else null

    /** Whether the chosen way can start the monitor without asking the user anything. */
    private fun canStartUnattended(method: AccessMethod = access.method.value): Boolean =
        MonitorStartRules.canStartUnattended(
            method,
            pairing.pairingTrustState.value == PairingTrustState.PAIRED,
            networkAdb.savedPort.value,
            access.root.wasReady,
            access.shizuku.refresh().ready
        )

    /** Ends the session; the monitor stops if it runs (after an interruption it may not). */
    fun stopMonitor() {
        if (!lifecycle.claim(Busy.STOPPING)) return
        scope.launch(Dispatchers.IO) {
            // Not a child of this wait: a monitor that hangs instead of failing would otherwise hold the
            // stop for good. Past the limit the stop counts as unconfirmed, and the session can be ended.
            val work = scope.async(Dispatchers.IO) {
                runCatching {
                    // The lock is waited for only as long as the stop itself may take: a change that holds it
                    // and stopped answering must not leave this stop queued for good. The wait owns the lock:
                    // a cancel that lands once the lock is taken still runs the release in the same block.
                    withTimeoutOrNull(STOP_TIMEOUT_MS) {
                        manageLock.lock()
                        try {
                            val service = probeService() ?: return@withTimeoutOrNull false
                            val partial = syncState.withLock {
                                val traceIncomplete = service.finishRecording()
                                sync.pullEvents(service)
                                traceIncomplete
                            }
                            service.shutdown()
                            check(withTimeoutOrNull(5_000) { probeState.first { it == null }; true } == true)
                            partial
                        } finally {
                            manageLock.unlock()
                        }
                    } ?: throw java.util.concurrent.TimeoutException("another change holds the management lock")
                }.onFailure { if (it is CancellationException) throw it }
            }
            val stopped = withTimeoutOrNull(STOP_TIMEOUT_MS) { work.await() }
                ?: Result.failure(java.util.concurrent.TimeoutException("monitor did not finish in ${STOP_TIMEOUT_MS / 1000}s"))
            val problem = stopProblem(answered = stopped.isSuccess, traceIncomplete = stopped.getOrNull() == true)
            if (stopped.isFailure) {
                Log.w(TAG, "Could not finish monitoring", stopped.exceptionOrNull())
                note("stop not confirmed", stopped.exceptionOrNull())
                lifecycle.finish(problem)
                return@launch
            }
            val now = System.currentTimeMillis()
            endSession(now)
            showSessionChanged(false)
            showIndicator()
            lifecycle.finish(problem)
            refresh()
            // Closing a legacy listener can restart adbd, so wait until the session is finished.
            if (probeService() == null) ignoringFailure { pairing.closePendingLocalListener() }
        }
    }

    /**
     * After a stop that could not confirm the last records were saved, ends the session all the same:
     * the monitor is asked to stop without waiting for it, and what was saved before is kept. Otherwise
     * a monitor that no longer answers as it should leaves a session that can never be ended.
     */
    fun endAnyway() {
        if (!lifecycle.claim(Busy.STOPPING)) return
        scope.launch(Dispatchers.IO) {
            // Not awaited: the monitor this is for may not answer at all.
            probeService()?.let { service ->
                scope.launch(Dispatchers.IO) { runCatching { service.shutdown() }.onFailure { note("shutdown not accepted", it) } }
            }
            note("session ended without confirming the last records", null)
            val now = System.currentTimeMillis()
            endSession(now)
            showSessionChanged(false)
            showIndicator()
            lifecycle.finish(Problem.ENDED_UNCONFIRMED)
            refresh()
        }
    }

    private companion object {
        const val TAG = "MingjiSync"
        const val SHIZUKU_TAG = "MingjiShizuku"
        const val CONNECT_TIMEOUT_MS = 30_000L
        const val RESUME_DELAY_MS = 3_000L
        const val START_TIMEOUT_MS = 15_000L
        const val PROBE_SHELL_MS = 30_000L
    }
}