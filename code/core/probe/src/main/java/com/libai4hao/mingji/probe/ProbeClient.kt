// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * App-side handle to the monitor. It only receives the binder the monitor offers.
 *
 * The broadcast permission (DUMP) only says a sender could deliver a binder, not that it is the
 * monitor: an app granted DUMP could offer one of its own. To tell them apart the app hands every
 * offered binder a fresh token in the one-way attach() and adopts it only when the token is called
 * back with TOKEN_HELLO from the shell uid. That uid is the kernel's record of the caller, so an
 * ordinary app's binder cannot produce it. Handshakes run off the main thread and never make a
 * blocking call into an unverified binder: a binder that never answers only lets the local wait
 * expire.
 */
class ProbeClient(private val context: Context) {
    private val _service = MutableStateFlow<IProbeService?>(null)
    val service: StateFlow<IProbeService?> = _service.asStateFlow()

    /** The token the adopted monitor holds. Kept referenced: a collected binder reads as the app dying. */
    @Volatile private var activeToken: AppToken? = null
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "mingji-probe-handshake").apply { isDaemon = true }
    }
    private val offers = Any()
    private var busy = false
    private var pendingOffer: IBinder? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val binder = validate(intent) ?: return
            // An adopted monitor is kept until its binder dies; linkToDeath clears _service and the
            // monitor re-offers. Never ping or call into an offered binder on the main thread.
            if (_service.value != null) return
            val pending = synchronized(offers) {
                if (_service.value != null) return
                pendingOffer = binder
                if (busy) return
                busy = true
                goAsync()
            }
            try {
                worker.execute { drain(pending) }
            } catch (error: RejectedExecutionException) {
                synchronized(offers) { busy = false; pendingOffer = null }
                pending.finish()
                Log.w(TAG, "monitor handshake not scheduled: ${error.javaClass.simpleName}")
            }
        }
    }

    /**
     * A fresh token goes to the offered binder in a one-way call; the monitor greets it with
     * TOKEN_HELLO from the shell uid. The accepted token stays referenced while its monitor is
     * adopted, so it is not collected and read by the monitor as the app dying.
     */
    private fun adopt(binder: IBinder) {
        val service = IProbeService.Stub.asInterface(binder)
        val token = AppToken()
        if (runCatching { service.attach(token) }.isFailure) {
            Log.w(TAG, "monitor binder rejected: attach failed")
            return
        }
        if (!token.awaitGreeting(ProbeProtocol.HANDSHAKE_TIMEOUT_MS)) {
            Log.w(TAG, "monitor binder rejected: no greeting from the shell uid")
            return
        }
        val dead = AtomicBoolean(false)
        runCatching {
            check(service.protocolVersion() == ProbeProtocol.VERSION) { "protocol mismatch" }
            binder.linkToDeath({
                dead.set(true)
                if (_service.value?.asBinder() === binder) {
                    _service.value = null
                    activeToken = null
                }
            }, 0)
        }.onSuccess {
            activeToken = token
            _service.value = service
            // The monitor can die between linkToDeath and this assignment; its callback then saw an
            // empty _service, so clear the dead service here instead of keeping it forever.
            if (dead.get() && _service.value?.asBinder() === binder) {
                _service.value = null
                activeToken = null
            }
        }.onFailure {
            Log.w(TAG, "monitor binder rejected: ${it.javaClass.simpleName}")
        }
    }

    private fun drain(pending: BroadcastReceiver.PendingResult) {
        var released = false
        try {
            while (true) {
                val offer = synchronized(offers) {
                    val next = pendingOffer
                    pendingOffer = null
                    if (next == null) {
                        busy = false
                        released = true
                        null
                    } else {
                        next
                    }
                } ?: break
                if (_service.value == null) adopt(offer)
            }
        } finally {
            if (!released) synchronized(offers) { busy = false; pendingOffer = null }
            pending.finish()
        }
    }

    /** Registered once per process; the sender must hold DUMP, which the shell user has. */
    fun register() {
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(ProbeProtocol.ACTION_READY),
            ProbeProtocol.SENDER_PERMISSION, null, ContextCompat.RECEIVER_EXPORTED
        )
    }

    fun startCommand(config: String, stopWhenDeveloperOff: Boolean = true): String =
        ProbeLaunch.startCommand(
            context.applicationInfo.sourceDir, context.packageName, config, stopWhenDeveloperOff
        )

    private fun validate(intent: Intent): IBinder? = try {
        val extras = intent.extras
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        when {
            intent.action != ProbeProtocol.ACTION_READY || extras == null -> null
            extras.getInt(ProbeProtocol.EXTRA_UID, -1) != ProbeProtocol.SHELL_UID -> null
            extras.getInt(ProbeProtocol.EXTRA_PROTOCOL, -1) != ProbeProtocol.VERSION -> null
            extras.getString(ProbeProtocol.EXTRA_SOURCE) != context.applicationInfo.sourceDir -> null
            extras.getLong(ProbeProtocol.EXTRA_UPDATED_AT, -1L) != info.lastUpdateTime -> null
            else -> extras.getBinder(ProbeProtocol.EXTRA_BINDER)
        }
    } catch (error: RuntimeException) {
        Log.w(TAG, "ignored invalid monitor offer: ${error.javaClass.simpleName}")
        null
    }

    private companion object {
        const val TAG = "MingjiProbe"
    }
}

/** The token handed to one offered monitor; its greeting from the shell uid resolves [awaitGreeting]. */
internal class AppToken : Binder() {
    private val greeted = CountDownLatch(1)

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != ProbeProtocol.TOKEN_HELLO) return super.onTransact(code, data, reply, flags)
        if (ProbeProtocol.isMonitorGreeting(code, Binder.getCallingUid())) greeted.countDown()
        return true
    }

    fun awaitGreeting(timeoutMs: Long): Boolean = greeted.await(timeoutMs, TimeUnit.MILLISECONDS)
}
