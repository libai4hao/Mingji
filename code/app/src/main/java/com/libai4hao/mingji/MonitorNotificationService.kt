// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps the persistent notification while a monitoring session runs: how long it has run, the
 * session's summary when the user wants it, a tap to open the record and an action to stop. The
 * monitor itself runs outside the app; this only shows it. What it says is built by [MonitorNotice].
 */
class MonitorNotificationService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (MonitorNotice.isStop(intent)) {
            val app = application as MingjiApp
            when (app.storeState.value) {
                is MingjiApp.StoreState.Ready -> app.controller.stopMonitor()
                MingjiApp.StoreState.Opening -> app.appScope.launch {
                    val state = app.storeState.first { it !is MingjiApp.StoreState.Opening }
                    if (state is MingjiApp.StoreState.Ready) app.controller.stopMonitor()
                }
                is MingjiApp.StoreState.Unavailable -> Unit
            }
            stop()
            return START_NOT_STICKY
        }
        val running = shown ?: MonitorNotice.Running(System.currentTimeMillis(), SystemClock.elapsedRealtime(), null)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        // From the background the system may refuse the foreground service. The notice is then shown
        // as a plain one, which keeps the stop button, rather than taking the app down with it.
        val foreground = runCatching {
            ServiceCompat.startForeground(this, MonitorNotice.RUNNING_ID, MonitorNotice.running(this, running), type)
        }.isSuccess
        foregroundShown = foreground
        if (!foreground) {
            MonitorNotice.update(this, running)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        foregroundShown = false
        super.onDestroy()
    }

    private fun stop() {
        foregroundShown = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        /** What the notification shows now; null while it is not shown. */
        @Volatile private var shown: MonitorNotice.Running? = null
        /** Whether the foreground service holds the notice, rather than it being a plain one. */
        @Volatile private var foregroundShown = false
        private val lock = Any()

        /** Whether the notice is held by the foreground service rather than shown as a plain one. */
        fun isForeground(): Boolean = foregroundShown

        /** Shows the notification for [running]; refused while the app is in the background. */
        fun show(context: Context, running: MonitorNotice.Running): Boolean = synchronized(lock) {
            shown = running
            runCatching { context.startForegroundService(Intent(context, MonitorNotificationService::class.java)) }
                .onFailure { shown = null }.isSuccess
        }

        /** Shows the notification for [running] as a plain one, for when the foreground service is refused. */
        fun showPlain(context: Context, running: MonitorNotice.Running) = synchronized(lock) {
            shown = running
            foregroundShown = false
            MonitorNotice.update(context, running)
        }

        /** Changes what the shown notification says; nothing when it is not shown for the same session. */
        fun update(context: Context, since: Long, change: (MonitorNotice.Running) -> MonitorNotice.Running) = synchronized(lock) {
            val current = shown?.takeIf { it.since == since } ?: return@synchronized
            val updated = change(current)
            if (updated == current) return@synchronized
            shown = updated
            MonitorNotice.update(context, updated)
        }

        fun hide(context: Context) = synchronized(lock) {
            // A plain notice is not held by the service, so it is taken down here.
            val plain = shown != null && !foregroundShown
            shown = null
            foregroundShown = false
            context.stopService(Intent(context, MonitorNotificationService::class.java))
            if (plain) MonitorNotice.cancelRunning(context)
        }
    }
}
