// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import android.util.Log
import com.libai4hao.mingji.MonitorController.Busy
import com.libai4hao.mingji.MonitorController.Problem
import com.libai4hao.mingji.adb.NetworkAdb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Owns the monitor's lifecycle state: whether a start or stop is under way, how many resumes are
 * waiting for the monitor to offer itself, the last problem, the network ADB endpoint check and
 * retry job, and the notice runtime state with its background update job. [MonitorSessionFlow]
 * drives the start, resume and stop steps; the controller drives notice display; this object keeps
 * their shared state in one place.
 */
internal class MonitorLifecycle(private val scope: CoroutineScope) {
    data class State(val busy: Busy? = null, val awaiting: Int = 0, val problem: Problem? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    val current: State get() = _state.value

    private var networkCheckJob: Job? = null
    private val _networkCheck = MutableStateFlow(MonitorController.NetworkCheck())
    val networkCheck: StateFlow<MonitorController.NetworkCheck> = _networkCheck.asStateFlow()
    private var networkRetry: Job? = null

    /** The session start the running notice was shown for; null while no running notice is posted. */
    @Volatile var shownSince: Long? = null
        private set
    /** Whether the interruption notice was already posted, so a later retry does not repeat it. */
    @Volatile var networkInterruptionNotified = false
        private set
    /** Whether the app is currently in front; background notice updates pull only when it is not. */
    @Volatile var appVisible = false
        private set
    /** Minimum delay between background notice updates, stretched when summarizing is expensive. */
    @Volatile var noticeIntervalMs = 60_000L
        private set
    private var noticeJob: Job? = null

    fun update(transform: (State) -> State) {
        _state.update(transform)
    }

    fun clearProblem() {
        _state.update { it.copy(problem = null) }
    }

    fun updateProblem(transform: (Problem?) -> Problem?) {
        _state.update { it.copy(problem = transform(it.problem)) }
    }

    /** Claims the single busy slot for [busy], clearing the last problem; false when work is already under way. */
    fun claim(busy: Busy): Boolean {
        var claimed = false
        _state.update { s ->
            (s.busy == null).also { claimed = it }.let { if (it) s.copy(busy = busy, problem = null) else s }
        }
        return claimed
    }

    /** Releases the busy slot and records how the work ended. */
    fun finish(problem: Problem?) {
        _state.update { it.copy(busy = null, problem = problem) }
    }

    /** Registers one resume waiting for the monitor, unless a start or stop is under way. */
    fun beginAwaiting(): Boolean {
        var began = false
        _state.update { s ->
            (s.busy == null).also { began = it }.let { if (it) s.copy(awaiting = s.awaiting + 1) else s }
        }
        return began
    }

    fun endAwaiting() {
        _state.update { if (it.awaiting > 0) it.copy(awaiting = it.awaiting - 1) else it }
    }

    suspend fun awaitIdle() {
        state.first { it.busy == null }
    }

    suspend fun awaitIdle(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { awaitIdle() } != null

    /**
     * Runs the network endpoint check on the main thread so its result reaches the UI without a
     * detour. A cancelled check stays cancelled; a failing one is reported as unavailable.
     */
    fun checkNetwork(task: suspend () -> NetworkAdb.Result, onResult: suspend (NetworkAdb.Result) -> Unit) {
        if (_networkCheck.value.pending) return
        _networkCheck.value = MonitorController.NetworkCheck(pending = true)
        networkCheckJob = scope.launch(Dispatchers.Main.immediate) {
            val result = try {
                task()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("MingjiSync", "Network ADB check failed", error)
                NetworkAdb.Result.Unavailable
            }
            onResult(result)
            _networkCheck.value = MonitorController.NetworkCheck(result = result)
        }
    }

    fun resetNetworkCheck() {
        networkCheckJob?.cancel()
        _networkCheck.value = MonitorController.NetworkCheck()
    }

    /** Records a result from a start attempt unless a newer check replaced the snapshot it began with. */
    fun recordNetworkResult(previous: MonitorController.NetworkCheck, result: NetworkAdb.Result) {
        _networkCheck.compareAndSet(previous, MonitorController.NetworkCheck(result = result))
    }

    fun markNoticeShown(since: Long?) {
        shownSince = since
    }

    fun resetNoticeState() {
        shownSince = null
        networkInterruptionNotified = false
    }

    fun setNetworkInterruptionNotified(value: Boolean) {
        networkInterruptionNotified = value
    }

    fun setAppVisible(visible: Boolean) {
        appVisible = visible
    }

    fun setNoticeInterval(ms: Long) {
        noticeIntervalMs = ms
    }

    /**
     * While the persistent notification is shown and its summary or alerts are wanted, the record is
     * pulled about once a minute when the screen is on, and the notifications follow it.
     */
    @Synchronized
    fun followNotices(wanted: Boolean, update: suspend () -> Unit) {
        if (!wanted) {
            noticeJob?.cancel()
            noticeJob = null
        } else if (noticeJob?.isActive != true) {
            noticeJob = scope.launch(Dispatchers.IO) {
                while (true) {
                    delay(noticeIntervalMs)
                    runCatching { update() }.onFailure {
                            // Cancellation ends the follower: never log it as a failed update and keep looping.
                            if (it is CancellationException) throw it
                            Log.w("MingjiSync", "notice update failed", it)
                        }
                }
            }
        }
    }

    /** Retries a briefly unavailable local endpoint while [shouldContinue] holds, with growing pauses. */
    @Synchronized
    fun scheduleNetworkRetry(canSchedule: () -> Boolean, shouldContinue: () -> Boolean, retry: suspend () -> Unit) {
        if (networkRetry?.isActive == true || !canSchedule()) return
        networkRetry = scope.launch(Dispatchers.IO) {
            for (pause in RETRY_PAUSES_MS) {
                delay(pause)
                if (!shouldContinue()) break
                retry()
            }
        }
    }

    private companion object {
        val RETRY_PAUSES_MS = listOf(5_000L, 15_000L, 30_000L)
    }
}