// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import android.app.ActivityManager
import android.app.AppOpsManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.view.Display
import java.lang.reflect.Proxy

/**
 * Process importance and screen state of a uid at the moment of an event, in the vocabulary of the
 * AppOps history ("pers", "top", "fgsvc", "fg", "bg", "cch", "gone").
 *
 * Events are judged at their own time: [start] seeds a [StateHistory] and keeps it current from the
 * system's own uid importance changes and the screen state, so a call traced a while ago is not
 * judged by where the app is now. Permission accesses take the state AppOps itself recorded for
 * them ([accessState]), the same one the system's privacy record shows.
 *
 * getRunningAppProcesses is used rather than getUidImportance: the latter is itself recorded by
 * AppOps as a usage-stats access, so the monitor would show up in its own record.
 */
internal class UidStates(private val context: Context) {
    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val history = StateHistory()
    private var importanceByUid: Map<Int, Int> = emptyMap()
    private var importanceAt = 0L
    /** After a uid that was not running was looked up, when the next such lookup may happen. */
    private var missRetryAt = 0L
    /** The history is kept current; without it, events fall back to the state when they are handled. */
    @Volatile private var live = false
    private val listeners = ArrayList<Any>()
    /** Told of every importance change the listeners report, as the uid and the state it moved to. */
    @Volatile var onChange: ((uid: Int, state: String) -> Unit)? = null

    val screenOn: Boolean get() = power.isInteractive

    /** Starts keeping the history; if the system refuses the listeners, [stateAt] falls back to [state]. */
    fun start() {
        val now = System.currentTimeMillis()
        val running = runCatching {
            activityManager.runningAppProcesses.orEmpty().groupBy { it.uid }.mapValues { (_, l) -> name(l.minOf { it.importance }) }
        }.getOrDefault(emptyMap())
        history.begin(now, running, screenOn)
        live = runCatching { CUTPOINTS.forEach { listeners += listen(it) } }
            .onFailure { ProbeMain.log("uid importance listener failed: ${it.javaClass.simpleName}") }.isSuccess
        val thread = HandlerThread("screen-state").apply { start() }
        watchScreen(Handler(thread.looper), history)
    }

    /**
     * Keeps the screen state in [history] from display callbacks when the system delivers them, with a
     * slow poll behind them. A listener the system accepts but never calls is caught by that poll:
     * the missed change is recorded and the watch drops back to polling every second.
     */
    private fun watchScreen(handler: Handler, history: StateHistory) {
        val watch = ScreenStateWatch()
        watch.begin(screenOn)
        val displayManager = runCatching { context.getSystemService(DisplayManager::class.java) }.getOrNull()
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY && watch.callback(screenOn)) {
                    history.recordScreen(System.currentTimeMillis(), screenOn)
                }
            }
        }
        var listening = displayManager != null && runCatching { displayManager.registerDisplayListener(listener, handler) }
            .onFailure { ProbeMain.log("display listener failed: ${it.javaClass.simpleName}") }.isSuccess
        watch.listenerRegistered(listening)
        val tick = object : Runnable {
            override fun run() {
                val state = screenOn
                val poll = watch.poll(state)
                if (poll.record) history.recordScreen(System.currentTimeMillis(), state)
                if (!poll.listenerReliable && listening) {
                    runCatching { displayManager?.unregisterDisplayListener(listener) }
                    listening = false
                }
                handler.postDelayed(this, poll.nextDelayMs)
            }
        }
        handler.postDelayed(tick, ScreenStateWatch.POLL_MS)
    }

    /** The uid's state at [t], from the history when it covers [t]. */
    fun stateAt(uid: Int, t: Long): String = (if (live) history.stateAt(uid, t) else null) ?: state(uid)

    fun screenAt(t: Long): Boolean = history.screenAt(t) ?: screenOn

    /**
     * The state AppOps recorded with the latest access of [op] by [uid]/[pkg], if that access lies
     * within [MATCH_MS] of [t]; otherwise the state from the history.
     */
    fun accessState(op: String, uid: Int, pkg: String?, t: Long): String =
        pkg?.let { runCatching { recordedState(op, uid, it, t) }.getOrNull() } ?: stateAt(uid, t)

    private fun recordedState(op: String, uid: Int, pkg: String, t: Long): String? {
        val forPackage = AppOpsManager::class.java.getMethod("getOpsForPackage", Int::class.java, String::class.java, Array<String>::class.java)
        val packages = forPackage.invoke(appOps, uid, pkg, arrayOf(op)) as? List<*> ?: return null
        val entry = packages.firstNotNullOfOrNull { p -> (p!!.javaClass.getMethod("getOps").invoke(p) as List<*>).firstOrNull() } ?: return null
        val lastAccess = entry.javaClass.getMethod("getLastAccessTime", Int::class.java, Int::class.java, Int::class.java)
        val (uidState, time) = UID_STATES.map { (code, _) -> code to (lastAccess.invoke(entry, code, code, OP_FLAGS_ALL) as Long) }
            .maxBy { it.second }
        if (time <= 0 || kotlin.math.abs(time - t) > MATCH_MS) return null
        return UID_STATES.getValue(uidState)
    }

    private fun listen(cutpoint: Int): Any {
        val type = Class.forName("android.app.ActivityManager\$OnUidImportanceListener")
        val listener = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            when (method.name) {
                "onUidImportance" -> {
                    // A maker changing the callback's argument shape must cost one state update, not
                    // the monitor: the supervisor would otherwise restart it in a loop.
                    runCatching {
                        val uid = args[0] as Int
                        val state = name(args[1] as Int)
                        history.record(uid, System.currentTimeMillis(), state)
                        onChange?.invoke(uid, state)
                    }.onFailure {
                        ParseFailures.record("uidImportance")
                        ProbeMain.log("uid importance callback failed: ${it.javaClass.simpleName}")
                    }
                    null
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.get(0)
                "toString" -> "UidImportanceListener($cutpoint)"
                else -> null
            }
        }
        ActivityManager::class.java.getMethod("addOnUidImportanceListener", type, Int::class.java)
            .invoke(activityManager, listener, cutpoint)
        return listener
    }

    /** The state now, from a process list kept for [CACHE_MS]. */
    @Synchronized
    fun state(uid: Int): String {
        val now = System.currentTimeMillis()
        // A process that started after the cached list was taken is looked up once more. A uid that
        // is not running has no such moment: it is looked up again only after a short pause, so
        // callers outside the monitor's process do not each repeat the whole process list.
        if (refetchDue(now, importanceAt, uid in importanceByUid, missRetryAt)) {
            importanceByUid = runCatching {
                activityManager.runningAppProcesses.orEmpty()
                    .groupBy { it.uid }.mapValues { (_, list) -> list.minOf { it.importance } }
            }.getOrDefault(emptyMap())
            importanceAt = now
            missRetryAt = if (uid in importanceByUid) 0L else now + MISS_RETRY_MS
        }
        return importanceByUid[uid]?.let(::name) ?: StateHistory.GONE
    }

    private fun name(importance: Int): String = when {
        importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "top"
        importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "fgsvc"
        importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE -> "fg"
        importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "bg"
        importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE -> "cch"
        else -> StateHistory.GONE
    }

    internal companion object {
        const val CACHE_MS = 2_000L
        const val MISS_RETRY_MS = 500L
        /** How far apart an access event and the access AppOps recorded may be to be the same one. */
        const val MATCH_MS = 10_000L
        /** AppOpsManager.OP_FLAGS_ALL: self, proxy and proxied accesses alike. */
        const val OP_FLAGS_ALL = 0x1F
        /** Importance boundaries between the states [name] tells apart; one listener each. */
        val CUTPOINTS = listOf(
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED - 1,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE - 1
        )
        /** AppOpsManager.UID_STATE_* codes and their names in the AppOps history. */
        val UID_STATES = linkedMapOf(
            100 to "pers", 200 to "top", 300 to "fgsvc", 400 to "fgsvc", 500 to "fg", 600 to "bg", 700 to "cch"
        )

        /** Whether the process list is read again: past [CACHE_MS], or for an absent uid past its retry pause. */
        fun refetchDue(now: Long, takenAt: Long, uidKnown: Boolean, missRetryAt: Long): Boolean =
            now - takenAt > CACHE_MS || (!uidKnown && now >= missRetryAt)
    }
}
