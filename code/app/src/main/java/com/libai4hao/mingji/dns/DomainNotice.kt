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

/** What the foreground notification of domain recording reports right now. */
internal enum class DomainNoticeState { RUNNING, PRIVATE_DNS_PAUSED, WAITING_NETWORK }

internal fun domainNoticeState(privateDnsPaused: Boolean, waitingForNetwork: Boolean): DomainNoticeState = when {
    privateDnsPaused -> DomainNoticeState.PRIVATE_DNS_PAUSED
    waitingForNetwork -> DomainNoticeState.WAITING_NETWORK
    else -> DomainNoticeState.RUNNING
}

/**
 * The notification state for the decision made when the foreground service starts. Used to start
 * with the paused title immediately when Android's default network requires Private DNS
 * encryption (or networks disagree about it without a known default), or no network with DNS
 * servers is available yet, instead of posting a running title first.
 */
internal fun domainNoticeStateFor(decision: DomainUpstream.Decision<*>): DomainNoticeState = when (decision) {
    is DomainUpstream.Decision.Forward -> DomainNoticeState.RUNNING
    is DomainUpstream.Decision.Waiting -> DomainNoticeState.WAITING_NETWORK
    is DomainUpstream.Decision.Paused, DomainUpstream.Decision.Undecided -> DomainNoticeState.PRIVATE_DNS_PAUSED
}

/**
 * The message last successfully posted. A failed post leaves the remembered message as it was, so
 * the next update for the same state tries to post again instead of taking it as already shown.
 */
internal fun rememberedNoticeMessage(shown: Int, message: Int, posted: Boolean): Int =
    if (posted) message else shown

/** The foreground notification for the user's domain-recording choice and its current operating state. */
object DomainNotice {
    const val RUNNING_ID = 2004
    private const val CHANNEL = "domains"

    fun running(context: Context): Notification = forState(context, DomainNoticeState.RUNNING)

    /** The notification for [state]: the title says whether recording is running or paused. */
    internal fun forState(context: Context, state: DomainNoticeState): Notification =
        build(context, titleRes(state), messageRes(state))

    /** The title resource shown for [state]. */
    internal fun titleRes(state: DomainNoticeState): Int = when (state) {
        DomainNoticeState.RUNNING -> R.string.notification_domains
        DomainNoticeState.PRIVATE_DNS_PAUSED, DomainNoticeState.WAITING_NETWORK -> R.string.notification_domains_paused
    }

    /** The message resource shown for [state], also used to skip reposting an unchanged notification. */
    internal fun messageRes(state: DomainNoticeState): Int = when (state) {
        DomainNoticeState.PRIVATE_DNS_PAUSED -> R.string.notification_domains_private_dns_paused
        DomainNoticeState.WAITING_NETWORK -> R.string.notification_domains_waiting_network
        DomainNoticeState.RUNNING -> R.string.notification_domains_text
    }

    private fun build(context: Context, title: Int, message: Int): Notification {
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
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val line = text.getString(message)
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_monitoring)
            .setContentTitle(text.getString(title))
            .setContentText(line)
            .setStyle(NotificationCompat.BigTextStyle().bigText(line))
            .addAction(R.drawable.ic_notification_stop, text.getString(R.string.notification_domains_stop), stop)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open(context))
            .build()
    }

    private fun open(context: Context): PendingIntent = PendingIntent.getActivity(context, 3,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}