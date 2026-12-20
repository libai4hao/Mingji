// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sent by the system once this app has been updated or the phone has started; picks an open
 * monitoring session up again when the chosen way can start the monitor without asking anyone, and
 * sets domain recording up again when the user left it on.
 */
class ResumeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val trigger = when (intent.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> "app update"
            Intent.ACTION_BOOT_COMPLETED -> "boot"
            else -> return
        }
        // Domain recording needs nothing but the user's standing choice, so it is set up first: it
        // takes no part in the monitoring session, whose answer this broadcast has to wait for.
        val app = context.applicationContext as MingjiApp
        app.domains.resume()
        val pending = goAsync()
        // Let the broadcast go as soon as the monitor is launched: its answer is a broadcast too, and
        // reaches this process only after this one is finished.
        val done = AtomicBoolean(false)
        val finish = { if (done.compareAndSet(false, true)) pending.finish() }
        // A reconnection can take longer than a receiver may hold its broadcast, and the system then
        // ends this one with an ANR: it is let go after [BROADCAST_BUDGET_MS] at the latest, while the
        // start goes on in the controller, which picks an open session up again on its own triggers.
        app.appScope.launch {
            delay(BROADCAST_BUDGET_MS)
            finish()
        }
        app.appScope.launch {
            // The controller is only built once the local record could be opened; a record that
            // cannot be opened safely is reported in the app, not resumed into.
            val state = app.storeState.first { it !is MingjiApp.StoreState.Opening }
            if (state !is MingjiApp.StoreState.Ready) { finish(); return@launch }
            app.controller.resumeInterrupted(trigger, finish).invokeOnCompletion { finish() }
        }
    }

    private companion object {
        /** Short of the roughly 10 s after which the system gives up on a receiver that still holds its broadcast. */
        const val BROADCAST_BUDGET_MS = 8_000L
    }
}
