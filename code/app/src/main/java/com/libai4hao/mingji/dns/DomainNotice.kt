// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.libai4hao.mingji.MainActivity
import com.libai4hao.mingji.R

/**
 * The notification that keeps domain recording in the foreground: what is being recorded and a
 * button that stops it. It is the service's own, independent of the monitoring session's.
 */
object DomainNotice {
    const val RUNNING_ID = 2004
    private const val CHANNEL = "domains"

    fun running(context: Context): Notification {
        val text = ContextCompat.getContextForLanguage(context)
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(text.getString(R.string.notification_channel_domains))
                .setShowBadge(false)
                .build()
        )
        val stop = PendingIntent.getService(context, 2,
            Intent(context, DomainVpnService::class.java).setAction(DomainVpnService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val line = text.getString(R.string.notification_domains_text)
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_monitoring)
            .setContentTitle(text.getString(R.string.notification_domains))
            .setContentText(line)
            .setStyle(NotificationCompat.BigTextStyle().bigText(line))
            .addAction(R.drawable.ic_notification_stop, text.getString(R.string.notification_domains_stop), stop)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            // No app and no domain is named, so the lock screen may show it as it is.
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open(context))
            .build()
    }

    private fun open(context: Context): PendingIntent = PendingIntent.getActivity(context, 3,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}
