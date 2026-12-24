// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import android.content.Context
import android.content.SharedPreferences
import android.os.PowerManager
import android.os.SystemClock
import com.libai4hao.mingji.MonitorController.Busy
import com.libai4hao.mingji.MonitorController.Local
import com.libai4hao.mingji.MonitorController.Notices
import com.libai4hao.mingji.data.Attention
import com.libai4hao.mingji.data.AttentionAlerts
import com.libai4hao.mingji.data.AttentionRules
import com.libai4hao.mingji.data.MingjiStorage
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.NoticeSummary
import com.libai4hao.mingji.data.SessionBook
import com.libai4hao.mingji.probe.IProbeService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** How often the notifications follow the record in the background, at the least. */
internal const val NOTICE_INTERVAL_MS = 60_000L
internal const val KEY_NOTICE_PERSISTENT = "notice_persistent"
internal const val KEY_NOTICE_SUMMARY = "notice_summary"
internal const val KEY_NOTICE_ALERTS = "notice_alerts"
private const val KEY_ALERTED_SESSION = "alerted_session"
private const val KEY_ALERTED = "alerted"

/**
 * Owns the persistent notice, its summary and attention alerts: deciding when it is shown or removed,
 * following the record in the background, and turning the notice switches on or off. Runtime flags and
 * the background job belong to [MonitorLifecycle]; the report for a notice comes from [MonitorReportFlow].
 */
internal class MonitorNoticeFlow(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settings: SharedPreferences,
    private val store: MingjiStorage,
    private val attentionRules: AttentionRules,
    private val lifecycle: MonitorLifecycle,
    private val syncState: MonitorSyncState,
    private val local: MutableStateFlow<Local>,
    private val sessionBook: SessionBook,
    private val reportFlow: MonitorReportFlow,
    private val networkMethod: () -> Boolean,
    private val probeService: () -> IProbeService?,
    private val configure: (IProbeService) -> Unit,
    /** Pulls the monitor's own records; the flag also reads the system's access record and counts. */
    private val pullLiveChanges: (IProbeService, Boolean) -> Boolean
) {
    private val power = context.getSystemService(PowerManager::class.java)

    /** The session and the last report rebuild the notice's report was built for. */
    private var builtSince: Long? = null
    private var builtRebuildAt: Long = -1L

    fun setNoticePersistent(on: Boolean) = setNotices(local.value.notices.copy(persistent = on))

    fun setNoticeSummary(on: Boolean) = setNotices(local.value.notices.copy(summary = on))

    fun setNoticeAlerts(on: Boolean) = setNotices(local.value.notices.copy(alerts = on))

    private fun setNotices(notices: Notices) {
        val before = local.value.notices
        settings.edit().putBoolean(KEY_NOTICE_PERSISTENT, notices.persistent).putBoolean(KEY_NOTICE_SUMMARY, notices.summary)
            .putBoolean(KEY_NOTICE_ALERTS, notices.alerts).apply()
        local.update { it.copy(notices = notices) }
        scope.launch(Dispatchers.IO) {
            // Alerts turned on are for what comes next: everything raised so far counts as seen.
            if (notices.alerts && !before.alerts) store.sessions().firstOrNull { it.end == null }?.let { open ->
                markAlerted(open.start, AttentionAlerts.keys(reportFlow.sessionReport(open.start, summaryOnly = true).attention))
            }
            if (!notices.alerts) MonitorNotice.cancelAlerts(context)
            showIndicator()
            // The summary appears or goes at once, not at the next pull.
            if (notices.summary != before.summary) lifecycle.shownSince?.let { since ->
                val summary = noticeSummary(since)
                MonitorNotificationService.update(context, since) { it.copy(summary = summary) }
            }
        }
    }

    /** Posts the notification again, for when it was posted before notifications were allowed. */
    fun reshowIndicator() {
        lifecycle.resetNoticeState()
        scope.launch(Dispatchers.IO) { showIndicator() }
    }

    /**
     * The persistent notification follows the monitor: shown while it runs within an open session and
     * the user wants it, removed otherwise. Refreshes correct the timer from newly imported monitor
     * events. When the monitor stops under the open session it was shown for, a notice says so instead.
     */
    @Synchronized
    fun showIndicator() {
        val open = sessionBook.openSession()
        val running = probeService() != null
        val status = local.value
        val lifecycleState = lifecycle.current
        val on = status.notices.persistent
        val network = networkMethod()
        if (MonitorNoticeRules.clearsInterruptionFlag(running, open != null, on)) lifecycle.setNetworkInterruptionNotified(false)
        val session = open?.takeIf { running && on }
        if (session == null) {
            val shownSince = lifecycle.shownSince
            if (shownSince != null) {
                MonitorNotificationService.hide(context)
                if (MonitorNoticeRules.postsStopNotice(
                        network, on, open != null, running, shownSince, open?.start,
                        stopping = lifecycleState.busy == Busy.STOPPING
                    )) {
                    MonitorNotice.postInterrupted(context)
                }
                lifecycle.markNoticeShown(null)
            }
            // At boot there may be no previous running notification. Only notify once the
            // unattended recovery has failed, and deduplicate later retries of this interruption.
            if (MonitorNoticeRules.postsInterruption(
                    network, on, open != null, running, lifecycleState.busy != null,
                    lifecycle.networkInterruptionNotified, lifecycleState.problem
                )) {
                lifecycle.setNetworkInterruptionNotified(
                    MonitorNotice.postInterrupted(context, MonitorNoticeRules.interruptionMessage(lifecycleState.problem))
                )
            }
        } else {
            MonitorNotice.cancelInterrupted(context)
            val since = session.start
            val base = noticeChronometerBase(session)
            if (since == lifecycle.shownSince) {
                MonitorNotificationService.update(context, since) { it.copy(chronometerBase = base) }
            } else {
                // A foreground service may be refused while the app is in the background: the notice is
                // then shown as a plain one, which keeps the stop button, and is made a foreground
                // service again the next time the app is in use.
                val notice = MonitorNotice.Running(since, base, noticeSummary(since))
                if (!MonitorNotificationService.show(context, notice)) MonitorNotificationService.showPlain(context, notice)
                lifecycle.markNoticeShown(since)
            }
        }
        if (open == null || !on) MonitorNotice.cancelInterrupted(context)
        if (open == null) MonitorNotice.cancelAlerts(context)
        lifecycle.followNotices(lifecycle.shownSince != null && local.value.notices.live) { updateNotices() }
    }

    /** Refreshes the summary of the shown notice after report inputs changed (for example, exclusions). */
    fun refreshSummaryIfShown() {
        lifecycle.shownSince?.let { since ->
            val summary = noticeSummary(since)
            MonitorNotificationService.update(context, since) { it.copy(summary = summary) }
        }
    }

    /** The summary for the notification of the session that began at [since], when the user wants one. */
    private fun noticeSummary(since: Long): NoticeSummary? =
        if (local.value.notices.summary) NoticeSummary.of(reportFlow.sessionReport(since, summaryOnly = true), System.currentTimeMillis()) else null

    /** The chronometer uses elapsed realtime, seeded with the same covered duration as the session UI. */
    private fun noticeChronometerBase(session: MingjiStore.Session): Long {
        val now = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        return elapsed - reportFlow.coverage(session, now).coveredMs
    }

    private suspend fun updateNotices() {
        val since = lifecycle.shownSince ?: return
        if (power?.isInteractive == false) return
        val service = probeService() ?: return
        val started = System.currentTimeMillis()
        syncState.withLock {
            // In the background only the monitor's own spool is read: no dumpsys of the system's
            // access record while the user is in another app.
            val changed = if (!lifecycle.appVisible) {
                configure(service)
                val pulled = pullLiveChanges(service, false)
                syncState.markLivePulled(pulled)
                pulled
            } else false
            // A quiet stretch rebuilds nothing: only new records, a new session or a report the app
            // rebuilt meanwhile call for a fresh one. The summary counts what is in the report, so
            // holding the last one while nothing came in shows the same figures.
            if (MonitorNoticeRules.noticeReportDue(changed, builtSince, since, builtRebuildAt, syncState.rebuiltAt)) {
                builtSince = since
                builtRebuildAt = syncState.rebuiltAt
                // Only the two summary figures and the raised items are read here: the report is built
                // without the parts a notice never shows (segments, groups, trend, user actions).
                val report = reportFlow.sessionReport(since, summaryOnly = true)
                val notices = local.value.notices
                if (notices.summary) {
                    val summary = NoticeSummary.of(report, System.currentTimeMillis())
                    MonitorNotificationService.update(context, since) { it.copy(summary = summary) }
                }
                if (notices.alerts) alert(since, report.attention)
            }
        }
        // A long session costs more to summarize; give the phone a breather in proportion.
        lifecycle.setNoticeInterval(maxOf(NOTICE_INTERVAL_MS, (System.currentTimeMillis() - started) * 20))
    }

    /** Alerts the apps newly raised in the session that began at [since], once each per item. */
    private fun alert(since: Long, attention: List<Attention>) {
        val notify = attentionRules.items.filter { it.notify }.map { it.id }.toSet()
        val fresh = AttentionAlerts.fresh(attention, notify, alerted(since))
        if (fresh.isEmpty()) return
        fresh.forEach { item ->
            attention.firstOrNull { it.id == item.id }?.let { MonitorNotice.postAlert(context, it, item.apps) }
        }
        markAlerted(since, alerted(since) + AttentionAlerts.keys(fresh))
    }

    /** What was alerted in the session that began at [since]; kept for the latest session only. */
    private fun alerted(since: Long): Set<String> =
        if (settings.getLong(KEY_ALERTED_SESSION, 0L) == since) settings.getStringSet(KEY_ALERTED, null).orEmpty() else emptySet()

    private fun markAlerted(since: Long, keys: Set<String>) {
        settings.edit().putLong(KEY_ALERTED_SESSION, since).putStringSet(KEY_ALERTED, keys).apply()
    }
}