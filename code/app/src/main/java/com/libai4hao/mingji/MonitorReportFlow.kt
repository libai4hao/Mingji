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
import com.libai4hao.mingji.data.DayCoverage
import com.libai4hao.mingji.data.MingjiStorage
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.NetworkUsage
import com.libai4hao.mingji.data.NoticeSummary
import com.libai4hao.mingji.data.PackageOwners
import com.libai4hao.mingji.data.Report
import com.libai4hao.mingji.data.ReportBuilder
import com.libai4hao.mingji.data.SessionBook
import com.libai4hao.mingji.data.TrafficCache
import com.libai4hao.mingji.probe.IProbeService
import com.libai4hao.mingji.probe.MonitoringExclusions
import com.libai4hao.mingji.probe.ProbeProtocol
import com.libai4hao.mingji.util.ignoringFailure
import java.io.File
import java.time.ZoneId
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
    private val expectations: () -> Set<Pair<String, String>> = { emptySet() },
    /** Notes a failure for the problem report (the diagnostics export reads its log). */
    private val note: (String, Throwable?) -> Unit = { _, _ -> }
) {
    /** The apps the system has bound as its location providers, as the monitor last read them; kept across restarts. */
    @Volatile private var locationProviders: Set<String> = emptySet()
    @Volatile private var providersReadAt = 0L

    private val builder = ReportBuilder(
        store, rules, Process.myUid(), owners::ownerOf,
        traffic = { from, to ->
            val exclusions = monitoringExclusions.value
            // A live window reads up to its minute (the system buckets traffic by about two hours)
            // and reuses it for a minute; a fixed window keeps its exact end and the same cache.
            trafficCache.readWindow(from, to).filterKeys { uid ->
                !exclusions.hides(uid) && !exclusions.blocks(uid, null, from, to)
            }
        },
        kindOf = appKinds::kindOf,
        attentionRules = attentionRules,
        packagesOfUid = { uid -> owners.packagesOf(uid).filterNot { monitoringExclusions.value.hides(uid, it) } },
        persistentOf = appKinds::persistent,
        locationProviderOf = { pkg -> pkg != null && pkg in locationProviders },
        expectedOf = expectations,
        // Hours classified under another set of system location providers are rebuilt, as rules or exclusions change.
        summarySalt = { locationProviders.sorted().joinToString(",") },
        onHourBuildFailure = { hour, error -> note("hour summary not rebuilt ($hour)", error) }
    )

    private class Built(
        val report: Report, val detail: Report?, val window: Pair<Long, Long>, val spans: List<LongRange>,
        val activity: Activity
    )

    /**
     * The open session's report as the running monitor's card last needed it: [openId] is the
     * session it was built for and [builtAt] when. Reused while the card is not on its own range
     * (see [MonitorRefreshRules.liveCacheReusable]); cleared when the report inputs change or a
     * session opens or ends, so a cache hit always belongs to the same session.
     */
    private class Live(val openId: Long, val activity: Activity, val apps: Int, val builtAt: Long)
    private var liveCache: Live? = null

    private val trafficCache = TrafficCache({ from, to -> usage.byUid(from, to) { true } })
    /** Store data revision the last report was read at; a refresh compares it to skip an unchanged rebuild. */
    @Volatile private var builtDataRevision = Long.MIN_VALUE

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
        liveCache = null
        trafficCache.clear()
        local.update { it.copy(ledger = null, summary = null) }
    }

    /**
     * Shows a session just opened or ended at once, before its report: that is rebuilt under the sync lock,
     * which a sync or another range's rebuild may hold for seconds, and until then the start or stop
     * seemed to have done nothing.
     */
    fun showSessionChange(opened: Boolean) {
        val now = System.currentTimeMillis()
        val latest = chosenSession(now, selected = null)
        liveCache = null
        local.update {
            when {
                // The opened session's range, empty until its first report: it is shown as running.
                opened -> it.copy(range = Range.SESSION, selected = null, session = latest, ledger = null, summary = null,
                    window = now to now, spans = emptyList(), live = null, liveApps = 0, activity = null,
                    shownRange = Range.SESSION, shownSelected = null)
                it.selected == null -> it.copy(session = latest)
                // Another session is on show: only the report of the one just ended changes.
                else -> it
            }
        }
    }

    private fun build(
        range: Range, session: SessionView?, now: Long, sessions: List<MingjiStore.Session>,
        covers: Map<Long, Coverage.Result>, withDetail: Boolean = local.value.detailWanted
    ): Built {
        val window = window(session, now, range)
        val spans = sessions.filter { it.start < window.second && (it.end ?: now) > window.first }
            .flatMap { covers.getValue(it.id).spans }.sortedBy { it.first }
        // With a timeline on screen the full report answers the cards, alerts and overview curve as
        // well, so it is built once instead of building a summary report and then the full one.
        // Otherwise the hourly summary supplies the cards and the overview curve.
        if (withDetail) {
            val detail = builder.report(window.first, window.second, reuseGroups = true, coverage = spans)
            val activity = Activity.of(detail.timeline, detail.attention, detail.apps, window.first, window.second,
                spans, detail.systemSlots, routineKinds = detail.routineKinds)
            // Kept on the summary view so the notice flow reads its figures without walking the timeline again.
            val report = detail.withNotice(NoticeSummary(activity.total, activity.backgroundTotal))
            return Built(report, detail, window, spans, activity)
        }
        val report = builder.report(window.first, window.second, summaryOnly = true, coverage = spans, overview = true)
        // A store without hourly summary falls back to raw records in the report's timeline.
        val chartEntries = report.summaryEntries.ifEmpty { report.timeline }
        val activity = Activity.of(chartEntries, report.attention, report.apps, window.first, window.second,
            spans, report.systemSlots, routineKinds = report.routineKinds)
        return Built(report, null, window, spans, activity)
    }

    /** Rebuilds the report for the range on screen; the caller holds the sync lock. */
    fun rebuild() {
        val now = System.currentTimeMillis()
        val changes = sessionBook.changesSoFar
        // Records are kept for the longest range shown, rolling; older ones go once an hour.
        if (MonitorRefreshRules.pruningDue(now, syncState.prunedAt)) {
            // Daily coverage is worked out before anything is pruned: a day's notes can only be read
            // while they are still held. A failed pass prunes nothing and is tried again next hour.
            val summarised = runCatching { summariseCoverage(now) }
            if (summarised.isSuccess) {
                runCatching { store.prune(daysEndingToday(now, KEPT_DAYS)) }
                    .onFailure { Log.w("MingjiSync", "old records not removed", it) }
                // Daily totals and observation coverage outlive the detail window by months: a trend, not evidence.
                runCatching { store.pruneDaily(DailyAgg.dayOf(daysEndingToday(now, DailyAgg.KEEP_DAYS))) }
                    .onFailure { Log.w("MingjiSync", "old daily totals not removed", it) }
            } else {
                note("daily coverage not summarised", summarised.exceptionOrNull())
            }
            // Next try is next hour either way: a failure retried on every rebuild would repeat the
            // same work every few seconds and bury the one diagnostic line.
            syncState.prunedAt = now
        }
        val revision = store.dataRevision()
        val requested = local.value
        val range = requested.range
        val selected = requested.selected
        // The monitor's notes are read once for every session on record: this build needs the
        // coverage of each overlapping session, of the chosen one and of the open one.
        val sessions = store.sessions()
        val covers = coverages(sessions, now)
        val session = pickSession(sessions, now, selected, covers)
        val current = build(range, session, now, sessions, covers)
        val window = current.window
        // The open session, for the running monitor's card: the same report as the session range shows.
        val open = sessions.firstOrNull()?.takeIf { it.end == null }
        val live: Live? = when {
            // Nothing is open: so is no cache of an ended session, and the figure says so.
            open == null -> {
                liveCache = null
                syncState.liveCostMs = 0L
                null
            }
            // The session range is what this rebuild already built: its report is the card's, and
            // serves as the cached report if the user moves to another range before it goes stale.
            MonitorRefreshRules.liveIsShown(true, range, selected) -> {
                syncState.liveCostMs = 0L
                Live(open.id, current.activity, appsWithRecords(current.report), now).also { liveCache = it }
            }
            // Another range is on screen. The card needs two figures from a full report of the open
            // session; rebuilding it on every rebuild of the range (twice in one refresh when the
            // system's history changed too) doubled the work, so it is kept for LIVE_CACHE_TTL_MS.
            else -> {
                val cached = liveCache
                if (cached != null &&
                    MonitorRefreshRules.liveCacheReusable(sameSession = cached.openId == open.id, ageMs = now - cached.builtAt)) cached
                else {
                    val startedAt = System.currentTimeMillis()
                    val built = build(Range.SESSION, SessionView(open, covers.getValue(open.id), now, latest = true),
                        now, sessions, covers, withDetail = false)
                    syncState.liveCostMs = System.currentTimeMillis() - startedAt
                    Live(open.id, built.activity, appsWithRecords(built.report), now).also { liveCache = it }
                }
            }
        }
        local.update {
            // A session opened or ended meanwhile: the rebuild that follows it shows the report.
            if (!MonitorRefreshRules.rebuildStillApplies(
                    it.range, it.selected, range, selected, changes, sessionBook.changesSoFar
                )) {
                it
            } else {
                it.copy(ledger = current.detail, summary = current.report, session = session, window = window,
                    spans = current.spans, live = live?.activity, liveApps = live?.apps ?: 0,
                    activity = current.activity, shownRange = range, shownSelected = selected)
            }
        }
        builtDataRevision = revision
        syncState.markRebuilt(now, System.currentTimeMillis())
        showIndicator()
    }

    /** True when records changed since the last report build, or the store cannot report a revision. */
    fun dataChanged(): Boolean {
        val current = store.dataRevision()
        return current == Long.MIN_VALUE || current != builtDataRevision
    }

    /** Whether a refresh that pulled nothing new still has a report to build for the view on show. */
    fun needsBuild(): Boolean {
        val l = local.value
        return MonitorRefreshRules.reportNeedsBuild(
            hasReport = l.summary != null || l.ledger != null,
            shownRange = l.shownRange, range = l.range,
            shownSelected = l.shownSelected, selected = l.selected
        )
    }

    /** The apps the running monitor's card counts: those with a record of their own or the system's counts. */
    private fun appsWithRecords(report: Report): Int =
        report.apps.count { a -> a.accesses + a.calls > 0 || a.systemTotal > 0 }

    /**
     * Writes the per-day observation coverage for the days the notes on record say something about.
     * Days still inside the detail window are rewritten from the notes every pass, so a late note can
     * widen a covered stretch; days whose notes have reached the prune boundary keep the row they have.
     */
    private fun summariseCoverage(now: Long) {
        val zone = ZoneId.systemDefault()
        val sessions = store.sessions()
        if (sessions.isEmpty()) return
        val from = sessions.minOf { it.start } - Coverage.MAX_GAP_MS
        val to = sessions.maxOf { it.end ?: now }
        val events = store.monitorEvents(from, to)
        val profileBefore = store.lastMonitorEvent(ProbeProtocol.COLLECTION_CHANGED, from)
        val computed = DayCoverage.compute(sessions, events, profileBefore, now, zone)
        // Prune drops records dated before the local midnight of this day: its own notes are whole
        // and only hand-off notes just before it may be gone, so it is frozen rather than recomputed.
        val cutoffDay = DailyAgg.dayOf(daysEndingToday(now, KEPT_DAYS), zone)
        val rows = DayCoverage.dueRows(computed, store.dayCoverageDays(cutoffDay), cutoffDay, DailyAgg.dayOf(now, zone), now)
        store.saveDayCoverage(rows, cutoffDay)
    }

    /**
     * The report of the open session that began at [since]: the full one on screen when it covers
     * that session and is fresh, else built for the purpose. With [summaryOnly] the built report
     * carries only what the notice flow reads (see [ReportBuilder.report]); a fresh on-screen
     * ledger is returned as it is, since a full report answers the same questions.
     */
    fun sessionReport(since: Long, summaryOnly: Boolean = false): Report {
        val l = local.value
        val now = System.currentTimeMillis()
        val ledger = l.ledger
        if (l.range == Range.SESSION && l.session?.session?.start == since && l.session.latest == true &&
            now - syncState.rebuiltAt < NOTICE_INTERVAL_MS) {
            if (summaryOnly) (l.summary ?: ledger)?.let { return it } else ledger?.let { return it }
        }
        return builder.report(since, now, summaryOnly = summaryOnly)
    }

    /** The picked session, or else the latest; null before the first session. */
    fun chosenSession(now: Long, selected: Long? = local.value.selected): SessionView? {
        val all = store.sessions()
        val picked = selected?.let { id -> all.firstOrNull { it.id == id } } ?: all.firstOrNull() ?: return null
        return SessionView(picked, coverage(picked, now), now, latest = picked.id == all.first().id)
    }

    private fun pickSession(
        sessions: List<MingjiStore.Session>, now: Long, selected: Long?, covers: Map<Long, Coverage.Result>
    ): SessionView? {
        val picked = selected?.let { id -> sessions.firstOrNull { it.id == id } } ?: sessions.firstOrNull() ?: return null
        return SessionView(picked, covers.getValue(picked.id), now, latest = picked.id == sessions.first().id)
    }

    fun coverage(s: MingjiStore.Session, now: Long) =
        Coverage.compute(s.start, s.end, store.monitorEvents(s.start - Coverage.MAX_GAP_MS, s.end ?: now), now)

    /**
     * The coverage of each of [sessions], from one read of the monitor's notes: the notes are read
     * once over the span they all need and each session takes its slice ([coverageFrom]). The build
     * asks for many sessions at once, which used to be one query each. The store returns its notes
     * in time order, which the slices rely on.
     */
    fun coverages(sessions: List<MingjiStore.Session>, now: Long): Map<Long, Coverage.Result> {
        if (sessions.isEmpty()) return emptyMap()
        val events = store.monitorEvents(sessions.minOf { it.start } - Coverage.MAX_GAP_MS, sessions.maxOf { it.end ?: now })
        return sessions.associate { s -> s.id to coverageFrom(s, now, events) }
    }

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

/**
 * The coverage of session [s] from notes read for several sessions at once ([MonitorReportFlow.coverages]);
 * [events] are in time order. Takes the same slice [MonitorReportFlow.coverage] reads for [s] alone:
 * notes from [Coverage.MAX_GAP_MS] before its start (the monitor notes it started just before) up to
 * its end, or now while it is open, both bounds included.
 */
internal fun coverageFrom(s: MingjiStore.Session, now: Long, events: List<MingjiStore.MonitorEvent>): Coverage.Result {
    val from = s.start - Coverage.MAX_GAP_MS
    val to = s.end ?: now
    return Coverage.compute(s.start, s.end, events.subList(firstAtOrAfter(events, from), firstAfter(events, to)), now)
}

/** The first index whose note is at or after [t], by binary search on the note's time. */
private fun firstAtOrAfter(events: List<MingjiStore.MonitorEvent>, t: Long): Int {
    var low = 0
    var high = events.size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (events[middle].t < t) low = middle + 1 else high = middle
    }
    return low
}

/** The first index whose note is after [t], by binary search on the note's time. */
private fun firstAfter(events: List<MingjiStore.MonitorEvent>, t: Long): Int {
    var low = 0
    var high = events.size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (events[middle].t <= t) low = middle + 1 else high = middle
    }
    return low
}
