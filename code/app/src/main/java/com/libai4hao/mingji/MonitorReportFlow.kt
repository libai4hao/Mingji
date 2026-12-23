// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import android.os.Process
import android.util.Log
import com.libai4hao.mingji.MonitorController.Local
import com.libai4hao.mingji.MonitorController.Range
import com.libai4hao.mingji.MonitorController.SessionView
import com.libai4hao.mingji.data.AccessRules
import com.libai4hao.mingji.data.Activity
import com.libai4hao.mingji.data.AppDetail
import com.libai4hao.mingji.data.AppKinds
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.AttentionRules
import com.libai4hao.mingji.data.Coverage
import com.libai4hao.mingji.data.DailyAgg
import com.libai4hao.mingji.data.MingjiStorage
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.NetworkUsage
import com.libai4hao.mingji.data.PackageOwners
import com.libai4hao.mingji.data.Report
import com.libai4hao.mingji.data.ReportBuilder
import com.libai4hao.mingji.data.SessionBook
import com.libai4hao.mingji.probe.IProbeService
import com.libai4hao.mingji.probe.MonitoringExclusions
import com.libai4hao.mingji.util.ignoringFailure
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Owns report construction: the [ReportBuilder] and its location-provider facts, building a report
 * for the selected range, rebuilding the screen's state under the sync lock, showing a session
 * change immediately, and building the report of an open session for the notice flow. The controller
 * keeps the sync orchestration and passes the shared state flows in.
 */
internal class MonitorReportFlow(
    private val filesDir: File,
    private val store: MingjiStorage,
    private val rules: AccessRules,
    private val owners: PackageOwners,
    private val usage: NetworkUsage,
    private val appKinds: AppKinds,
    private val attentionRules: AttentionRules,
    private val monitoringExclusions: StateFlow<MonitoringExclusions>,
    private val syncState: MonitorSyncState,
    private val sessionBook: SessionBook,
    private val local: MutableStateFlow<Local>,
    private val showIndicator: () -> Unit,
    /** The (package, attention item) pairs marked as matching expectations; read on every report build. */
    private val expectations: () -> Set<Pair<String, String>> = { emptySet() }
) {
    /** The apps the system has bound as its location providers, as the monitor last read them; kept across restarts. */
    @Volatile private var locationProviders: Set<String> = emptySet()
    @Volatile private var providersReadAt = 0L

    private val builder = ReportBuilder(
        store, rules, Process.myUid(), owners::ownerOf,
        traffic = { from, to ->
            val exclusions = monitoringExclusions.value
            usage.byUid(from, to) { uid -> !exclusions.hides(uid) && !exclusions.blocks(uid, null, from, to) }
        },
        kindOf = appKinds::kindOf,
        attentionRules = attentionRules,
        packagesOfUid = { uid -> owners.packagesOf(uid).filterNot { monitoringExclusions.value.hides(uid, it) } },
        persistentOf = appKinds::persistent,
        locationProviderOf = { pkg -> pkg != null && pkg in locationProviders },
        expectedOf = expectations
    )

    private class Built(val report: Report, val window: Pair<Long, Long>, val spans: List<LongRange>, val activity: Activity)

    /** What the last run left of the location providers; does not replace a read the monitor already answered. */
    fun loadSavedProviders() {
        runCatching { File(filesDir, LOCATION_PROVIDERS_FILE).readText() }.getOrNull()
            ?.takeIf { providersReadAt == 0L }?.let { locationProviders = readLocationProviders(it) }
    }

    /** Reads the location providers again when the last read is old; a read that fails leaves them as they were. */
    fun refreshLocationProviders(service: IProbeService) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (providersReadAt != 0L && now - providersReadAt < PROVIDERS_MAX_AGE_MS) return
        // A failed read is not an empty answer: it is tried again at the next refresh, not waited out.
        val json = runCatching { service.locationProviders() }.getOrNull() ?: return
        providersReadAt = now
        locationProviders = readLocationProviders(json)
        ignoringFailure { File(filesDir, LOCATION_PROVIDERS_FILE).writeText(json) }
    }

    fun invalidateCache() {
        builder.clearGroupCache()
        local.update { it.copy(ledger = null) }
    }

    /**
     * Shows a session just opened or ended at once, before its report: that is rebuilt under the sync lock,
     * which a sync or another range's rebuild may hold for seconds, and until then the start or stop
     * seemed to have done nothing.
     */
    fun showSessionChange(opened: Boolean) {
        val now = System.currentTimeMillis()
        val latest = chosenSession(now, selected = null)
        local.update {
            when {
                // The opened session's range, empty until its first report: it is shown as running.
                opened -> it.copy(range = Range.SESSION, selected = null, session = latest, ledger = null,
                    window = now to now, spans = emptyList(), live = null, liveApps = 0, activity = null,
                    shownRange = Range.SESSION)
                it.selected == null -> it.copy(session = latest)
                // Another session is on show: only the report of the one just ended changes.
                else -> it
            }
        }
    }

    private fun build(range: Range, session: SessionView?, now: Long): Built {
        val window = window(session, now, range)
        val report = builder.report(window.first, window.second, reuseGroups = true)
        val spans = store.sessions().filter { it.start < window.second && (it.end ?: now) > window.first }
            .flatMap { coverage(it, now).spans }.sortedBy { it.first }
        val activity = Activity.of(report.timeline, report.attention, report.apps, window.first, window.second, spans,
            report.systemSlots, routineKinds = report.routineKinds)
        return Built(report, window, spans, activity)
    }

    /** Rebuilds the report for the range on screen; the caller holds the sync lock. */
    fun rebuild() {
        val now = System.currentTimeMillis()
        val changes = sessionBook.changesSoFar
        // Records are kept for the longest range shown, rolling; older ones go once an hour.
        if (MonitorRefreshRules.pruningDue(now, syncState.prunedAt)) {
            runCatching { store.prune(daysEndingToday(now, KEPT_DAYS)) }
                .onFailure { Log.w("MingjiSync", "old records not removed", it) }
            // Daily totals outlive the detail window by months: a trend, not evidence.
            runCatching { store.pruneDaily(DailyAgg.dayOf(daysEndingToday(now, DailyAgg.KEEP_DAYS))) }
                .onFailure { Log.w("MingjiSync", "old daily totals not removed", it) }
            syncState.prunedAt = now
        }
        val requested = local.value
        val range = requested.range
        val selected = requested.selected
        val session = chosenSession(now, selected)
        val current = build(range, session, now)
        val window = current.window
        // The open session, for the running monitor's card: the same curve as the session range shows.
        val open = store.sessions().firstOrNull()?.takeIf { it.end == null }
        val live = when {
            // Nothing was built apart this time: the figure says so, instead of keeping the last one.
            open == null -> {
                syncState.liveCostMs = 0L
                null
            }
            MonitorRefreshRules.liveIsShown(true, range, selected) -> {
                syncState.liveCostMs = 0L
                current
            }
            // A second, full report of the open session, kept only for the card's two figures and its
            // curve: timed apart from the range's own report, since it is the one that can be dropped.
            else -> {
                val startedAt = System.currentTimeMillis()
                build(Range.SESSION, SessionView(open, coverage(open, now), now, latest = true), now)
                    .also { syncState.liveCostMs = System.currentTimeMillis() - startedAt }
            }
        }
        local.update {
            // A session opened or ended meanwhile: the rebuild that follows it shows the report.
            if (!MonitorRefreshRules.rebuildStillApplies(
                    it.range, it.selected, range, selected, changes, sessionBook.changesSoFar
                )) {
                it
            } else {
                it.copy(ledger = current.report, session = session, window = window, spans = current.spans,
                    live = live?.activity, liveApps = live?.report?.apps?.count { a -> a.accesses + a.calls > 0 || a.systemTotal > 0 } ?: 0,
                    activity = current.activity, shownRange = range)
            }
        }
        syncState.markRebuilt(now, System.currentTimeMillis())
        showIndicator()
    }

    /** The report of the open session that began at [since]: the one on screen when it covers that session and is fresh, else built for the purpose. */
    fun sessionReport(since: Long): Report {
        val l = local.value
        val now = System.currentTimeMillis()
        val ledger = l.ledger
        if (ledger != null && l.range == Range.SESSION && l.session?.session?.start == since && l.session.latest == true &&
            now - syncState.rebuiltAt < NOTICE_INTERVAL_MS) return ledger
        return builder.report(since, now)
    }

    /** The picked session, or else the latest; null before the first session. */
    fun chosenSession(now: Long, selected: Long? = local.value.selected): SessionView? {
        val all = store.sessions()
        val picked = selected?.let { id -> all.firstOrNull { it.id == id } } ?: all.firstOrNull() ?: return null
        return SessionView(picked, coverage(picked, now), now, latest = picked.id == all.first().id)
    }

    fun coverage(s: MingjiStore.Session, now: Long) =
        Coverage.compute(s.start, s.end, store.monitorEvents(s.start - Coverage.MAX_GAP_MS, s.end ?: now), now)

    /** The time the report covers: one session, or a span reaching back from now. */
    fun window(session: SessionView?, now: Long, range: Range = local.value.range): Pair<Long, Long> =
        reportWindow(range, session, now, KEPT_DAYS)

    fun detail(key: AppKey): AppDetail {
        val now = System.currentTimeMillis()
        val (from, to) = window(chosenSession(now), now)
        return builder.detail(key, from, to)
    }

    fun report(from: Long, to: Long): Report = builder.report(from, to)

    fun exportWindow(range: Range?, now: Long): Pair<Long, Long> =
        if (range == null) 0L to now else window(chosenSession(now), now, range)

    private companion object {
        /** Days of records kept, the longest range shown included. */
        const val KEPT_DAYS = 30
        const val LOCATION_PROVIDERS_FILE = "location_providers.json"
        const val PROVIDERS_MAX_AGE_MS = 10 * 60_000L

        /** The packages of a monitor's location-provider list; empty for none or anything unreadable. */
        fun readLocationProviders(json: String?): Set<String> = runCatching {
            val a = org.json.JSONArray(json ?: return emptySet())
            (0 until a.length()).map { a.getJSONObject(it).getString("pkg") }.toSet()
        }.getOrDefault(emptySet())
    }
}