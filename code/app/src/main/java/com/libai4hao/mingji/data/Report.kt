// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

data class AppKey(val uid: Int, val pkg: String?)

/**
 * Counts what went through: a refused attempt gave the app nothing and is counted on the app's own page.
 * [byApp]: event count per app, largest first. [background] counts events while the app was in the
 * background or the screen was off; [last] is the latest event end.
 */
data class CategorySummary(
    val id: String, val count: Int, val byApp: List<Pair<AppKey, Int>>, val background: Int = 0, val last: Long = 0
) {
    val apps: Int get() = byApp.size
}

data class GroupSummary(val id: String, val categories: List<CategorySummary>, val icon: String = "") {
    val count: Int get() = categories.sumOf { it.count }
    val apps: Int get() = categories.flatMap { c -> c.byApp.map { it.first } }.toSet().size
    val background: Int get() = categories.sumOf { it.background }
    val last: Long get() = categories.maxOfOrNull { it.last } ?: 0L
}

/** An item the overview raises, with the apps it concerns, most affected first. */
data class Attention(val id: String, val apps: List<AppKey>)

/** Separates raised attention from items marked as matching expectations, item by item, by package (never uid). */
object SplitAttention {
    class Split(val raised: List<Attention>, val expected: List<Attention>)

    fun of(attention: List<Attention>, marked: Set<Pair<String, String>>): Split {
        if (marked.isEmpty()) return Split(attention.filter { it.apps.isNotEmpty() }, emptyList())
        fun isMarked(id: String, key: AppKey) = key.pkg?.let { (it to id) in marked } == true
        val raised = attention.mapNotNull { item ->
            item.copy(apps = item.apps.filter { !isMarked(item.id, it) }).takeIf { it.apps.isNotEmpty() }
        }
        val expected = attention.mapNotNull { item ->
            item.copy(apps = item.apps.filter { isMarked(item.id, it) }).takeIf { it.apps.isNotEmpty() }
        }
        return Split(raised, expected)
    }
}

data class AppSummary(
    val key: AppKey,
    /** Accesses that went through; refused ones are [denied]. */
    val accesses: Int,
    val calls: Int,
    val categories: List<String>,
    val last: Long,
    val background: Int,
    val denied: Int,
    val destinations: Int,
    val traffic: NetworkUsage.Traffic?,
    /** TCP bytes sent over the recorded connections (lower bound). */
    val uploaded: Long = 0,
    /** Conversations in which the app sent at least the attention threshold while in the background. */
    val sentInBackground: Int = 0,
    val kind: AppKind = AppKind.THIRD_PARTY,
    /** First-level kinds of information the app touched, most frequent first. */
    val groups: List<String> = emptyList(),
    /** The busiest 60 minutes of one category that reached its threshold, counting what went through. */
    val frequent: Peak? = null,
    /** The same over low-sensitivity categories only (the app list and usage records), kept apart. */
    val frequentLow: Peak? = null,
    /** The same for refused attempts: an app trying again and again after being refused. */
    val frequentDenied: Peak? = null,
    /** What the system itself counted over the window's days, per kind of data; empty when it counted nothing. */
    val systemCounts: List<SystemCount> = emptyList()
) {
    /** The system's counts of kinds of data Mingji can name; a maker's own operations are listed, not counted here. */
    val systemBackground: Long get() = systemCounts.filter { !it.vendor }.sumOf { it.bg }
    val systemTotal: Long get() = systemCounts.filter { !it.vendor }.sumOf { it.fg + it.bg }
}

/**
 * How often an app reached one kind of data by the system's own long-term count: in the foreground,
 * in the background, and refused. The system counts every caller, also before monitoring began, but
 * keeps no times.
 */
data class SystemCount(val category: String, val fg: Long, val bg: Long, val rejected: Long) {
    /** [category] is a maker's own operation, such as "vendor:MIUIOP(10036)", whose meaning is not published. */
    val vendor: Boolean get() = isVendor(category)

    companion object {
        fun isVendor(op: String) = op.startsWith("vendor:")
    }
}

/** [count] records of [category] between [from] and [to], all within 60 minutes. */
data class Peak(val category: String, val count: Int, val from: Long, val to: Long)

/**
 * One of the system's own time slots, [from] to [to]: how often [key] used [category] in it by the
 * system's long-term count ([count], refusals left out), [background] of it
 * while not in front. The system keeps these for weeks, also before monitoring began, but only per slot.
 */
data class SystemSlot(val from: Long, val to: Long, val key: AppKey, val category: String, val count: Long, val background: Long)

/** One record or behavior segment of [key], as the cross-app timeline lists it. */
data class LogEntry(val key: AppKey, val item: TimelineItem)

/**
 * [timeline]: every app's records over the window, newest first. [groupOf] maps each category to its
 * first-level kind and [groupIcons] names each kind's symbol.
 */
class Report(
    val from: Long, val groups: List<GroupSummary>, val apps: List<AppSummary>, val attention: List<Attention> = emptyList(),
    val timeline: List<LogEntry> = emptyList(),
    val groupOf: Map<String, String> = emptyMap(),
    val groupIcons: Map<String, String> = emptyMap(),
    /** Kinds of caller whose records are routine system work, folded away unless asked for. */
    val routineKinds: Set<String> = emptySet(),
    /** The system's long-term counts over the window, slot by slot, for kinds of data Mingji can name. */
    val systemSlots: List<SystemSlot> = emptyList(),
    /** How each source of observation was watched over the window (see [ObservationQuality]); a summary-only report leaves it [ObservationQuality.NONE]. */
    val collection: ObservationQuality.Quality = ObservationQuality.NONE,
    /** Apps behind attention items the user marked as matching expectations: shown apart, never counted as raised. */
    val expected: List<Attention> = emptyList(),
    /**
     * Whole local days before the window, summed per day from the months-long daily table: a trend
     * only (no times, no evidence levels), shown apart from what the window itself recorded.
     */
    val earlier: List<DailyAgg.Total> = emptyList(),
    /** Notice totals when the summary path built the report without a timeline; null on full reports. */
    val notice: NoticeSummary? = null,
    /** Synthetic records from the hourly summary, enough for the overview curve without detail records. */
    val summaryEntries: List<LogEntry> = emptyList(),
    /** Latest network record when the summary path did not build a timeline. */
    private val networkLatest: Long? = null,
    /** Per-day observation coverage for the same earlier days as [earlier], so quiet days can be told from unmonitored ones. */
    val earlierCoverage: List<DayCoverage.Row> = emptyList()
) {
    /** Raised with its expected part left out: what every reminder and count uses. */
    val raised: List<Attention> get() = attention
    internal val timelineSource = TimelineSource(timeline, LogEntry::item)
    internal val latestNetwork = networkLatest ?: timeline.firstOrNull { it.item is TimelineItem.NetItem ||
        (it.item as? TimelineItem.Segment)?.head is TimelineItem.NetItem }?.item?.t

    /** The same report with the notification figures attached, once they have been worked out from its timeline. */
    fun withNotice(notice: NoticeSummary): Report = Report(
        from, groups, apps, attention, timeline, groupOf, groupIcons, routineKinds, systemSlots, collection,
        expected, earlier, notice, summaryEntries, networkLatest, earlierCoverage
    )

    val networkApps: List<AppSummary> get() = apps.filter { it.traffic != null || it.destinations > 0 }
        .sortedWith(compareByDescending<AppSummary> { it.sentInBackground }.thenByDescending { it.uploaded }
            .thenByDescending { it.traffic?.total ?: 0L })
}

/**
 * One address an app talked to over a window: how many conversations, when it last did, and the
 * bytes when the platform counts them per connection. [latest] opens the record of the last one.
 */
data class Destination(
    val label: String, val conversations: Int, val last: Long, val sent: Long?, val received: Long?,
    val ports: List<Int>, val latest: TimelineItem.NetItem,
    /** Times the app looked this domain up, when domain recording is on and [label] is that domain. */
    val lookups: Int = 0
)

/**
 * [items]: the app's behaviors, network conversations aside; [groupOf] maps each category to its
 * first-level kind, for filtering. [destinations] and [traffic] tell its network activity.
 */
class AppDetail(
    val items: List<TimelineItem>,
    val groupOf: Map<String, String> = emptyMap(),
    /** Symbol of each first-level kind, by kind id. */
    val groupIcons: Map<String, String> = emptyMap(),
    /** Per kind of data, most worrying first. */
    val summaries: List<BehaviorSummary> = emptyList(),
    /** The app is a caller whose records are routine system work. */
    val routine: Boolean = false,
    /** Addresses contacted, latest first. */
    val destinations: List<Destination> = emptyList(),
    /** Bytes the system counted for the app over the window. */
    val traffic: NetworkUsage.Traffic? = null,
    /**
     * Domains the app looked up but was not seen connecting to (a prefetch, a failed lookup, or a
     * connection too short to see), most often first; looked-up domains it did reach are counted on
     * their [destinations]. Empty unless domain recording is on.
     */
    val lookedUpOnly: List<DomainSummary> = emptyList(),
    /** The system's own counts over the window's days, most first. */
    val systemCounts: List<SystemCount> = emptyList(),
    /** Every package that runs under the app's uid, when more than one does: records by uid alone cannot tell them apart. */
    val sharedUid: List<String> = emptyList(),
    /** The window the detail was read over: its chart and its counts take the same one. */
    val from: Long = 0L,
    val to: Long = Long.MAX_VALUE
) {
    internal val timelineSource = TimelineSource(items) { it }
}

sealed interface TimelineItem {
    val t: Long

    /** [calls]: method calls of the same action, counted as this access (see [Overlap]). */
    data class AccessItem(
        val access: MingjiStore.Access, val category: String, val calls: List<MingjiStore.Call> = emptyList()
    ) : TimelineItem {
        override val t get() = access.t
    }

    /** A traced request whose outcome the Binder trace cannot see. */
    data class CallItem(val call: MingjiStore.Call, val category: String) : TimelineItem {
        override val t get() = call.t
    }

    data class ProcessItem(val start: MingjiStore.ProcessStart) : TimelineItem {
        override val t get() = start.t
    }

    /** Repeated records of one behavior, newest first; [head] stands for them in lists. */
    data class Segment(val members: List<TimelineItem>) : TimelineItem {
        val head: TimelineItem get() = members.first()
        val first: Long = members.minOf { it.t }
        override val t: Long = members.maxOf { it.t }
        val count: Int = members.sumOf(Segments::count)
        internal val actionSamples = members.distinctBy(TimelineItem::actionKey)
        internal val destinations = members.mapNotNull { (it as? NetItem)?.label }.distinct()
        internal val network = (head as? NetItem)?.let { summarizeNetwork(members.filterIsInstance<NetItem>()) }
        internal val sameActionCalls = members.filterIsInstance<AccessItem>().asSequence().flatMap { it.calls.asSequence() }
            .groupingBy { "${it.iface}.${it.method}" }.fold(0) { total, call -> total + call.count }
        internal val pages by lazy { TimelinePages.from(members) { it } }
    }

    /** Something the user did to the app from here: disabled, enabled, uninstalled, removed or restored it. */
    data class ActionItem(val action: MingjiStore.UserAction) : TimelineItem {
        override val t get() = action.t
    }

    /**
     * A conversation with a destination and its circumstances. [sentInBackground]: the app sent at
     * least the attention threshold while in the background. [label] is the domain looked up for the
     * address when one was recorded, else the address itself.
     */
    data class NetItem(
        val connection: MingjiStore.Connection, val label: String, val sentInBackground: Boolean
    ) : TimelineItem {
        override val t get() = connection.t
    }
}

internal fun TimelineItem.actionKey(): List<String> = when (this) {
    is TimelineItem.AccessItem -> listOf("access", access.op)
    is TimelineItem.CallItem -> listOf("call", call.iface, call.method)
    is TimelineItem.ActionItem -> listOf("action", action.action)
    else -> emptyList()
}

private fun summarizeNetwork(nets: List<TimelineItem.NetItem>): TimelineItem.NetItem {
    if (nets.size == 1) return nets.single()
    var sent: Long? = null
    var received: Long? = null
    var sentUnattended: Long? = null
    var count = 0
    var flagged = false
    var unattended: TimelineItem.NetItem? = null
    for (net in nets) {
        val connection = net.connection
        connection.sent?.let { sent = (sent ?: 0L) + it }
        connection.received?.let { received = (received ?: 0L) + it }
        connection.sentUnattended?.let { sentUnattended = (sentUnattended ?: 0L) + it }
        count += connection.count
        flagged = flagged || net.sentInBackground
        if (unattended == null && ReportBuilder.isUnattended(connection.state, connection.screen)) unattended = net
    }
    val base = unattended ?: nets.first()
    return base.copy(connection = base.connection.copy(count = count, sent = sent, received = received,
        sentUnattended = sentUnattended), sentInBackground = flagged)
}

/**
 * Builds report views from the store. [ownerOf] maps a calling process to its package; [excludedUid]
 * is this app, which is not part of its own record.
 */
class ReportBuilder(
    private val store: MingjiStorage,
    private val rules: AccessRules,
    private val excludedUid: Int,
    private val ownerOf: (uid: Int, process: String?) -> String?,
    private val traffic: (from: Long, to: Long) -> Map<Int, NetworkUsage.Traffic> = { _, _ -> emptyMap() },
    private val kindOf: (AppKey) -> AppKind = { AppKind.THIRD_PARTY },
    private val attentionRules: AttentionRules? = null,
    /** The packages that run under a uid. */
    private val packagesOfUid: (uid: Int) -> List<String> = { emptyList() },
    /** Whether [pkg] is a persistent system app, always running as part of the system (the status bar, the phone service). */
    private val persistentOf: (pkg: String?) -> Boolean = { false },
    /** Whether [pkg] is bound by the system as one of its location providers. */
    private val locationProviderOf: (pkg: String?) -> Boolean = { false },
    /** The (package, attention item) pairs marked as matching expectations: kept out of [Report.attention]. */
    private val expectedOf: () -> Set<Pair<String, String>> = { emptySet() },
    /** Device facts that affect classification (for example the current location providers). */
    private val summarySalt: () -> String = { "" },
    /** An hour rebuild failed (sync or background); reported once per failed attempt (the next try waits a minute). */
    private val onHourBuildFailure: (Long, Throwable) -> Unit = { _, _ -> }
) {
    private data class GroupedRecords(val inputs: List<TimelineItem>, val records: List<TimelineItem>)
    private val groupedByWindow = LinkedHashMap<Long, Map<AppKey, GroupedRecords>>()
    private val earlierCache = HashMap<String, Earlier>()

    /**
     * Merged conversations from one start time, as of the store's connection revision they were read
     * at. [coversLatest] is true when the store held nothing newer than [to], so a later report with
     * the same start and a later end reads the same rows; live windows move [to] on every refresh.
     */
    private class ConnectionCacheEntry(
        val revision: Long, val to: Long, val coversLatest: Boolean,
        val byUid: Map<Int, List<MingjiStore.Connection>>
    )
    private val connectionCacheLock = Any()
    private val connectionCache = object : LinkedHashMap<Long, ConnectionCacheEntry>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ConnectionCacheEntry>?) = size > 4
    }

    /** The trend before a window, as of the store's daily revision it was read at. */
    private class Earlier(val revision: Long, val totals: List<DailyAgg.Total>)

    internal fun clearGroupCache() {
        synchronized(groupedByWindow) { groupedByWindow.clear() }
        synchronized(earlierCache) { earlierCache.clear() }
        synchronized(connectionCacheLock) { connectionCache.clear() }
        synchronized(namesCacheLock) { namesCache.clear() }
    }

    /**
     * Domain names from the store's lookups covering the window starting at [from], cached by the
     * store's DNS revision and that window start (lookback included). The table only grows while a
     * revision stays put, so rows above the last rowid read are fetched incrementally and added to
     * the cached collector; the built index is kept until a row arrives. A newer revision (a prune
     * that dropped rows, which may also renumber the rest) or another window start reads the
     * window from scratch. Lookups read may lie past the window's end; such a lookup cannot name a
     * connection inside the window (its answer time is later than the connection, and matches are
     * searched by answer time up to the connection), so keeping it changes no label. A store that
     * cannot name a DNS revision is read with [MingjiStorage.forEachLookup] every time.
     */
    private class NamesCacheEntry(val revision: Long, val windowStart: Long) {
        var lastRowId = 0L
        val collector = DomainNames.Collector()
        var built: DomainNames? = null
    }
    private val namesCacheLock = Any()
    private val namesCache = object : LinkedHashMap<Long, NamesCacheEntry>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, NamesCacheEntry>?) = size > 2
    }

    private fun namesFor(from: Long, to: Long): DomainNames {
        val windowStart = from - DomainNames.LOOKBACK_MS
        val revision = store.dnsRevision()
        if (revision == Long.MIN_VALUE) return readNames(windowStart, to)
        synchronized(namesCacheLock) {
            var cached = namesCache[windowStart]
            if (cached == null || cached.revision != revision) {
                cached = NamesCacheEntry(revision, windowStart)
                namesCache[windowStart] = cached
            }
            val entry: NamesCacheEntry = cached
            val last = store.forEachLookupAfter(entry.lastRowId, windowStart) { entry.collector.add(it) }
                ?: return readNames(windowStart, to)
            if (last != entry.lastRowId) {
                entry.lastRowId = last
                entry.built = entry.collector.build()
            }
            return entry.built ?: entry.collector.build().also { entry.built = it }
        }
    }

    /** All lookups of the window read straight from the store; the path for stores without a DNS revision. */
    private fun readNames(windowStart: Long, to: Long): DomainNames =
        DomainNames.Collector().also { names -> store.forEachLookup(windowStart, to) { names.add(it) } }.build()

    /**
     * Connections of [from]..[to], lookup traffic left out, merged into conversations per uid.
     * A store that can name a connection revision (one that changes on every insert and prune)
     * lets a warm rebuild reuse the merge, also when an unchanged live window merely moves [to]
     * forward; a store that cannot (the default) reads them every time.
     * Labels are not part of the cache: domain lookups and rules are applied by the caller, and
     * exclusions invalidate the builder's caches through [clearGroupCache].
     */
    private fun reportConnections(from: Long, to: Long): Map<Int, List<MingjiStore.Connection>> {
        // Read the revision before anything else: if the table changes after this point the next
        // report sees a newer revision, so an entry stored under this one cannot be stale.
        val revision = store.connectionsRevision()
        if (revision != Long.MIN_VALUE) {
            val cached = synchronized(connectionCacheLock) { connectionCache[from] }
            if (cached != null && cached.revision == revision &&
                (to == cached.to || (cached.coversLatest && to > cached.to))) return cached.byUid
        }
        val raw = HashMap<Int, MutableList<MingjiStore.Connection>>()
        store.forEachConnection(from, to) { connection ->
            if (connection.uid == excludedUid || isLookupTraffic(connection)) return@forEachConnection
            raw.getOrPut(connection.uid) { ArrayList() } += connection
        }
        val merged = raw.mapValues { (_, list) -> NetCorrelation.conversations(list) }
        if (revision != Long.MIN_VALUE) {
            val coversLatest = store.latestConnectionTime() <= to
            synchronized(connectionCacheLock) {
                connectionCache[from] = ConnectionCacheEntry(revision, to, coversLatest, merged)
            }
        }
        return merged
    }

    /**
     * Whole local days before [from], summed per day. The daily totals only change when the store
     * writes one (a late record counted into an old day, a prune, a backfill); every other rebuild
     * of the same day reuses what was last read. Exclusions and a zone change clear or miss it.
     */
    private fun earlier(from: Long): List<DailyAgg.Total> {
        val zone = java.time.ZoneId.systemDefault()
        val key = DailyAgg.dayOf(from, zone) + "|" + zone.id
        val revision = store.dailyRevision()
        synchronized(earlierCache) { earlierCache[key]?.takeIf { it.revision == revision }?.let { return it.totals } }
        val totals = DailyAgg.earlier(store, from, zone)
        synchronized(earlierCache) {
            if (earlierCache.size >= 8) earlierCache.clear()
            earlierCache[key] = Earlier(revision, totals)
        }
        return totals
    }

    /** What counts as the system's record of a kind of data: the same answer every time it is asked. */
    private val recordedAsCache = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    private fun recordedAs(category: String): Set<String> =
        recordedAsCache.getOrPut(category) { rules.recordedAs(category) }

    /** Running totals for one kind of data, so a long window is never held record by record. */
    private class CategoryAcc {
        var count = 0
        var background = 0
        var last = 0L

        // Insertion-ordered, so per-app totals keep the order in which their first record appeared.
        val byKey = LinkedHashMap<AppKey, Int>()
    }

    /**
     * Totals per kind of data, added up batch after batch of records: a report built uid by uid adds
     * each uid's rows as it reads them instead of holding the whole window.
     */
    internal class CategoryTotals {
        private val accs = HashMap<String, CategoryAcc>()

        fun add(
            accesses: List<Pair<MingjiStore.Access, String>>,
            calls: List<Pair<MingjiStore.Call, String>>,
            callKey: (MingjiStore.Call) -> AppKey
        ) {
            fun count(category: String, key: AppKey, count: Int, end: Long, unattended: Boolean) {
                val acc = accs.getOrPut(category) { CategoryAcc() }
                acc.count += count
                if (unattended) acc.background += count
                acc.byKey.merge(key, count, Int::plus)
                if (end > acc.last) acc.last = end
            }
            for ((access, category) in accesses) {
                // A refused attempt gave the app nothing, wherever it was: it joins no category's totals.
                if (access.denied) continue
                count(category, AppKey(access.uid, access.pkg), access.count, maxOf(access.t, access.end),
                    isUnattended(access.state, access.screen))
            }
            for ((call, category) in calls) {
                count(category, callKey(call), call.count, maxOf(call.t, call.end), isUnattended(call.state, call.screen))
            }
        }

        fun summaries(): Map<String, CategorySummary> = accs.mapValues { (id, acc) ->
            CategorySummary(id, acc.count, acc.byKey.map { it.key to it.value }
                // Ties go by uid, so adding the slices in a different order cannot reorder them.
                .sortedWith(compareByDescending<Pair<AppKey, Int>> { it.second }.thenBy { it.first.uid }.thenBy { it.first.pkg ?: "" }),
                acc.background, acc.last)
        }
    }

    /** Calls left to count on their own, accesses, and the calls each access absorbed as the same action. */
    private class Classified(
        val calls: List<Pair<MingjiStore.Call, String>>,
        val accesses: List<Pair<MingjiStore.Access, String>>,
        val absorbed: Map<MingjiStore.Access, List<MingjiStore.Call>> = emptyMap()
    )

    /**
     * Builds a full report of the window [from, to]: every app, the category and kind totals, the
     * timeline and the trend before it. With [summaryOnly] it builds only what the notice flow reads
     * (see [NoticeSummary] and [Report.attention]): the same [Report.from], [Report.apps],
     * [Report.attention], [Report.expected], [Report.systemSlots], [Report.routineKinds] and a
     * [Report.timeline] of the unmerged records. Category totals, groups, user actions, collection
     * gaps, the trend and the group cache are left out, and the timeline is not sorted: the notice
     * figures and alerts are identical to a full report's, but the result is not for display as a
     * report. Without [overview], the figures the notice reads never use domain names, so lookups
     * are not read at all and [AppSummary.destinations] counts raw addresses instead of domains.
     * [coverage] are the stretches the monitor ran inside the window, when the caller has
     * already worked them out from the sessions on record; null reads them here.
     */
    fun report(
        from: Long, to: Long, reuseGroups: Boolean = false, summaryOnly: Boolean = false,
        coverage: List<LongRange>? = null, overview: Boolean = false
    ): Report {
        // Interactive ranges may overlap. Two snapshots cover the selected range and the running session.
        // Exports and notification-only reports do not need to retain their raw grouping inputs.
        val previous = if (reuseGroups && !summaryOnly) synchronized(groupedByWindow) { groupedByWindow[from] }.orEmpty() else emptyMap()
        val next = if (reuseGroups && !summaryOnly) HashMap<AppKey, GroupedRecords>() else null
        // One uid at a time: a long window then never holds every row at once. A refusal, a call and
        // the call it was paired with all belong to one uid, so nothing is decided across batches.
        // Lookups and connections are read one row at a time and only what can be named or shown is
        // kept: the positive answers per address, and the connections of each app. Lookup traffic is
        // left out as it never names a destination conversation. A notice-only report needs neither
        // names nor the connection labels built from them, so it skips reading lookups altogether.
        val names = if (summaryOnly && !overview) DomainNames(emptyList()) else namesFor(from, to)
        val connections = HashMap<AppKey, MutableList<MingjiStore.Connection>>()
        for ((uid, merged) in reportConnections(from, to)) {
            val into = connections.getOrPut(AppKey(uid, ownerOf(uid, null))) { ArrayList() }
            for (connection in merged) into += persistent(connection)
        }
        val trafficByKey = traffic(from, to).filterKeys { it >= 0 && it != excludedUid }.entries
            .groupBy({ AppKey(it.key, ownerOf(it.key, null)) }, { it.value })
            .mapValues { (_, list) -> list.reduce(NetworkUsage.Traffic::plus) }

        val opCounts = store.opCounts(from, to).filter { it.uid != excludedUid }.groupBy { AppKey(it.uid, it.pkg) }
        val systemByKey = opCounts.mapValues { systemCounts(it.value, from, to) }.filterValues { it.isNotEmpty() }
        if (summaryOnly && store.supportsHourSummary) {
            return summaryReport(from, to, names, connections, trafficByKey, opCounts, systemByKey, coverage, overview)
        }
        val categories = CategoryTotals()
        val timeline = ArrayList<LogEntry>()
        val facts = HashMap<AppKey, AppFacts>()
        val seen = HashSet<AppKey>()
        fun addApp(data: Classified, key: AppKey, accesses: List<Pair<MingjiStore.Access, String>>, calls: List<Pair<MingjiStore.Call, String>>) {
            seen += key
            val contacts = connections[key].orEmpty()
            val nets = labelConversations(contacts, names)
            val inputs = records(accesses, calls, nets, emptyList(), data)
            // The notice flow unpacks segments again (Activity.of, SystemShare.extras), so merging
            // them there was work thrown away: summaryOnly keeps the records as they are.
            val group = when {
                summaryOnly -> GroupedRecords(inputs, inputs)
                else -> (previous[key]?.takeIf { it.inputs == inputs } ?: GroupedRecords(inputs, Segments.merge(inputs)))
                    .also { next?.put(key, it) }
            }
            group.records.mapTo(timeline) { LogEntry(key, it) }
            val bucket = SummaryBucket(storeEvents = false)
            for ((access, category) in accesses) bucket.addAccess(access, category)
            for ((call, category) in calls) bucket.addCall(call, category)
            // The full path already has the records: count their peaks directly instead of keeping
            // one HourSummaryEvent per record only to turn it back into (time, count) pairs.
            val peaks = attentionRules?.let { r ->
                PeakSet(
                    frequent = peak(accesses, calls, denied = false, rules = r, exclude = r.lowSensitivityCategories),
                    frequentLow = peak(accesses, calls, denied = false, rules = r, only = r.lowSensitivityCategories),
                    frequentDenied = peak(accesses, calls, denied = true, rules = r)
                )
            }
            facts[key] = AppFacts(key, bucket, nets, peaks)
        }
        for (uid in store.uids(from, to)) {
            val rows = ArrayList<MingjiStore.Access>()
            // A session that began before the window and still runs into it takes part in matching
            // as context, as it does for an hourly summary, but is never counted in this window.
            store.forEachAccessSpanningBefore(from, from - HourSummaryRow.PAD_MS, uid) { rows += it }
            val contextRows = rows.size
            rows += store.accesses(from, to, uid)
            val data = classify(rows, store.calls(from, to, uid))
            val counted = if (contextRows == 0) data else Classified(
                data.calls, data.accesses.filter { it.first.t >= from }, data.absorbed
            )
            if (!summaryOnly) categories.add(counted.accesses, counted.calls, ::callKey)
            val accessesByKey = counted.accesses.groupBy { AppKey(it.first.uid, it.first.pkg) }
            val callsByKey = counted.calls.groupBy { callKey(it.first) }
            for (key in accessesByKey.keys + callsByKey.keys) {
                addApp(counted, key, accessesByKey[key].orEmpty(), callsByKey[key].orEmpty())
            }
        }
        // Apps known from their traffic or from the system's counts alone hold no record of their own.
        for (key in connections.keys + trafficByKey.keys + systemByKey.keys) {
            if (key !in seen) addApp(Classified(emptyList(), emptyList()), key, emptyList(), emptyList())
        }
        val sorted = assemble(facts, systemByKey, opCounts, trafficByKey, to)
        val totals = if (summaryOnly) emptyMap() else categories.summaries()
        val groups = if (summaryOnly) emptyList() else rules.groups.mapNotNull { g ->
            g.categories.mapNotNull { totals[it] }.sortedByDescending { it.count }.takeIf { it.isNotEmpty() }
                ?.let { GroupSummary(g.id, it, g.icon) }
        }
        if (!summaryOnly) {
            store.userActions(from, to).filter(::showAction).mapTo(timeline) { LogEntry(AppKey(it.uid, it.pkg), TimelineItem.ActionItem(it)) }
            timeline.sortByDescending { it.item.t }
        }
        if (next != null) synchronized(groupedByWindow) {
            groupedByWindow.remove(from)
            groupedByWindow[from] = next
            if (groupedByWindow.size > 2) groupedByWindow.remove(groupedByWindow.keys.first())
        }
        val systemSlots = systemSlotsOf(opCounts)
        // Marked items keep their records and their place in rankings; only the raised list leaves them out.
        val marked = expectedOf()
        val split = SplitAttention.of(attention(sorted), marked)
        return Report(from, groups, sorted, split.raised, timeline, categoryGroups(),
            groupIcons(), attentionRules?.routineKinds.orEmpty(), systemSlots,
            collectionOf(from, to, coverage, enabled = !summaryOnly), split.expected,
            if (summaryOnly) emptyList() else earlier(from))
    }

    private class PeakSet(val frequent: Peak?, val frequentLow: Peak?, val frequentDenied: Peak?)

    /** One app's facts, the same whether read from a full classification or from hourly summary rows. */
    private class AppFacts(
        val key: AppKey,
        val bucket: SummaryBucket?,
        val nets: List<TimelineItem.NetItem>,
        val peaks: PeakSet?
    )

    /** Builds and orders every app summary from the facts, shared by the full and the summary report. */
    private fun assemble(
        facts: Map<AppKey, AppFacts>,
        systemByKey: Map<AppKey, List<SystemCount>>,
        opCounts: Map<AppKey, List<MingjiStore.OpCount>>,
        trafficByKey: Map<AppKey, NetworkUsage.Traffic>,
        to: Long
    ): List<AppSummary> = facts.values
        // Ties keep a stable order whichever path built the facts, independent of map iteration.
        .sortedWith(compareBy<AppFacts> { it.key.uid }.thenBy { it.key.pkg ?: "" })
        .map { appSummary(it.key, it.bucket, it.nets, systemByKey, opCounts, trafficByKey, to, it.peaks) }
        .sortedWith(APP_ORDER)

    /** Every app's summary from its facts, shared by the full and the summary report. */
    private fun appSummary(
        key: AppKey,
        bucket: SummaryBucket?,
        nets: List<TimelineItem.NetItem>,
        systemByKey: Map<AppKey, List<SystemCount>>,
        opCounts: Map<AppKey, List<MingjiStore.OpCount>>,
        trafficByKey: Map<AppKey, NetworkUsage.Traffic>,
        to: Long,
        peaks: PeakSet? = null
    ): AppSummary {
        val weights = bucket?.cats.orEmpty().mapValues { (_, c) -> c.accesses + c.denied + c.calls }
        // Ties go by category name, the same order whichever path built the facts.
        val categories = weights.entries.sortedWith(
            compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }
        ).map { it.key }
        val last = maxOf(bucket?.lastT ?: 0L, nets.maxOfOrNull { it.connection.end } ?: 0L)
        return AppSummary(
            key = key,
            accesses = bucket?.accesses ?: 0,
            calls = bucket?.calls ?: 0,
            categories = categories,
            last = last.takeIf { it > 0 }
                // Known only from the system's counts: the end of the last day it counted anything.
                ?: opCounts[key]?.maxOfOrNull { minOf(it.to, to) } ?: 0L,
            background = bucket?.background ?: 0,
            denied = bucket?.denied ?: 0,
            destinations = nets.map { it.label }.toSet().size,
            traffic = trafficByKey[key],
            uploaded = nets.sumOf { it.connection.sent ?: 0L },
            sentInBackground = nets.count { it.sentInBackground },
            kind = kindOf(key),
            groups = (categories + systemByKey[key].orEmpty().filter { !it.vendor }.map { it.category })
                .mapNotNull { rules.groupOf(it)?.id }.distinct(),
            systemCounts = systemByKey[key].orEmpty(),
            frequent = peaks?.frequent,
            frequentLow = peaks?.frequentLow,
            frequentDenied = peaks?.frequentDenied
        )
    }

    private fun systemSlotsOf(opCounts: Map<AppKey, List<MingjiStore.OpCount>>): List<SystemSlot> =
        opCounts.flatMap { (key, rows) ->
            rows.mapNotNull { r ->
                val category = rules.categoryOf(r.op) ?: return@mapNotNull null
                if (r.op in rules.activeOnlyOps || r.op in rules.callConfirmedOps) return@mapNotNull null
                SystemSlot(r.from, r.to, key, category, r.fg + r.bg, r.bg).takeIf { it.count > 0 }
            }
        }

    private fun groupIcons(): Map<String, String> = rules.groups.associate { it.id to it.icon }

    private fun collectionOf(from: Long, to: Long, coverage: List<LongRange>?, enabled: Boolean): ObservationQuality.Quality =
        if (!enabled) ObservationQuality.NONE else ObservationQuality.over(
            from, to, coverage ?: watchedWithin(from, to),
            store.lastMonitorEvent(com.libai4hao.mingji.probe.ProbeProtocol.COLLECTION_CHANGED, from),
            store.monitorEvents(from, to)
        )

    /** One category's totals inside [SummaryBucket] (raw classified slice or cached hour rows). */
    private class CatBucket {
        var accesses = 0
        var denied = 0
        var background = 0
        var calls = 0
        var lastT = 0L
        val events = ArrayList<HourSummaryEvent>()
        val deniedEvents = ArrayList<Pair<Long, Int>>()
    }

    /** One app's totals over a summary window, kept per category so peaks can be rebuilt exactly. */
    private class SummaryBucket(private val storeEvents: Boolean = true) {
        val cats = LinkedHashMap<String, CatBucket>()

        private fun cat(category: String) = cats.getOrPut(category) { CatBucket() }

        fun add(row: HourSummaryRow) {
            val c = cat(row.category)
            c.accesses += row.accesses
            c.denied += row.denied
            c.background += row.background
            c.calls += row.calls
            if (row.lastT > c.lastT) c.lastT = row.lastT
            c.events += row.events
            c.deniedEvents += row.deniedEvents
        }

        fun addAccess(a: MingjiStore.Access, category: String) {
            val c = cat(category)
            val unattended = isUnattended(a.state, a.screen)
            if (a.denied) {
                c.denied += a.count
                if (storeEvents) c.deniedEvents += a.t to a.count
            } else {
                c.accesses += a.count
                if (unattended) c.background += a.count
                if (storeEvents) c.events += HourSummaryEvent(a.t, a.count, background = unattended)
            }
            val end = maxOf(a.t, a.end)
            if (end > c.lastT) c.lastT = end
        }

        fun addCall(call: MingjiStore.Call, category: String) {
            val c = cat(category)
            val unattended = isUnattended(call.state, call.screen)
            c.calls += call.count
            if (unattended) c.background += call.count
            if (storeEvents) c.events += HourSummaryEvent(call.t, call.count, background = unattended, call = true)
            val end = maxOf(call.t, call.end)
            if (end > c.lastT) c.lastT = end
        }

        val accesses: Int get() = cats.values.sumOf { it.accesses }
        val denied: Int get() = cats.values.sumOf { it.denied }
        val background: Int get() = cats.values.sumOf { it.background }
        val calls: Int get() = cats.values.sumOf { it.calls }
        val lastT: Long get() = cats.values.maxOfOrNull { it.lastT } ?: 0L

        /**
         * The busiest 60 minutes among these events that reached their thresholds, or null. A
         * category whose events add up to less than its threshold cannot reach it in any window,
         * so it is skipped before its pairs are built and sorted.
         */
        fun peak(denied: Boolean, rules: AttentionRules, exclude: Set<String> = emptySet(), only: Set<String>? = null): Peak? {
            var best: Peak? = null
            var bestRatio = 0.0
            for ((category, c) in cats) {
                if (category in exclude || (only != null && category !in only)) continue
                val threshold = rules.thresholdFor(category)
                val peak = if (denied) {
                    val list = c.deniedEvents
                    if (list.isEmpty() || list.sumOf { it.second.toLong() } < threshold) continue
                    busiestHour(category, list)
                } else {
                    val events = c.events
                    if (events.isEmpty() || events.sumOf { it.count.toLong() } < threshold) continue
                    busiestHour(category, events.map { it.t to it.count })
                }
                if (peak == null || peak.count < threshold) continue
                val ratio = peak.count.toDouble() / threshold
                if (best == null || ratio > bestRatio) {
                    best = peak
                    bestRatio = ratio
                }
            }
            return best
        }

        /**
         * The non-denied records as log entries whose category [keep] accepts, enough for
         * [SystemShare] to apply its slot rule.
         */
        fun entries(key: AppKey, keep: (String) -> Boolean = { true }): List<LogEntry> = cats.flatMap { (category, c) ->
            if (!keep(category)) emptyList() else c.events.map { e ->
                val state = if (e.background) "bg" else "fg"
                val screen = !e.background
                val item = if (e.call) {
                    TimelineItem.CallItem(MingjiStore.Call(e.t, e.t, key.uid, 0, null, "summary", category,
                        e.count, state, screen), category)
                } else {
                    TimelineItem.AccessItem(MingjiStore.Access(e.t, e.t, "summary", key.uid, key.pkg, null,
                        e.count, state, screen, 0, false, "live"), category, emptyList())
                }
                LogEntry(key, item)
            }
        }
    }

    private val hourSummaryLock = Any()

    /** Hours queued for the background hour builder; [summaryBuildLock] guards the queue and worker flag. */
    private val summaryBuildLock = Any()
    private val summaryBuildQueue = java.util.TreeSet<Long>()
    private var summaryBuildVersion: String? = null
    private var summaryBuildRunning = false
    /** Hours whose rebuild failed recently, retried after a minute instead of every refresh. */
    private val failedHourUntil = HashMap<Long, Long>()

    /**
     * The summary read path: totals for notices and alerts come from the classified hourly table for
     * complete hours inside the window, and from a raw classification only for the partial ends (or
     * a window with no complete hour). It builds the same [Report.apps], attention, system slots and
     * notice totals as a full report, with no timeline, groups or collection gaps.
     */
    private fun summaryReport(
        from: Long, to: Long, names: DomainNames, connections: Map<AppKey, MutableList<MingjiStore.Connection>>,
        trafficByKey: Map<AppKey, NetworkUsage.Traffic>, opCounts: Map<AppKey, List<MingjiStore.OpCount>>,
        systemByKey: Map<AppKey, List<SystemCount>>, coverage: List<LongRange>?, overview: Boolean
    ): Report {
        val buckets = summaryBuckets(from, to)
        val facts = HashMap<AppKey, AppFacts>()
        val seen = HashSet<AppKey>()
        val netsByKey = HashMap<AppKey, List<TimelineItem.NetItem>>()
        fun addApp(key: AppKey, bucket: SummaryBucket?) {
            seen += key
            val contacts = connections[key].orEmpty()
            val nets = labelConversations(contacts, names)
            netsByKey[key] = nets
            val peaks = bucket?.let { b ->
                attentionRules?.let { r ->
                    PeakSet(
                        frequent = b.peak(denied = false, r, exclude = r.lowSensitivityCategories),
                        frequentLow = b.peak(denied = false, r, only = r.lowSensitivityCategories),
                        frequentDenied = b.peak(denied = true, r)
                    )
                }
            }
            facts[key] = AppFacts(key, bucket, nets, peaks)
        }
        for ((key, bucket) in buckets) addApp(key, bucket)
        for (key in connections.keys + trafficByKey.keys + systemByKey.keys) if (key !in seen) addApp(key, null)
        val sorted = assemble(facts, systemByKey, opCounts, trafficByKey, to)
        val systemSlots = systemSlotsOf(opCounts)
        val routine = attentionRules?.routineKinds.orEmpty()
        val routineKeys = sorted.filter { it.kind.id in routine }.map { it.key }.toSet()
        val split = SplitAttention.of(attention(sorted), expectedOf())
        // The system-share rule only reads the (app, category) pairs the system's own slots cover:
        // a notice-only report builds just those synthetic records and leaves every other one out.
        val wanted = if (overview) null else systemSlots.mapTo(HashSet()) { it.key to it.category }
        val synthetic = buckets.flatMap { (key, bucket) ->
            bucket.entries(key) { category -> wanted == null || (key to category) in wanted }
        }
        // The notice adds what the system's own counts hold beyond the records in each slot, by the
        // same rule the chart uses; the synthetic entries come from the hourly summary's events.
        val extras = SystemShare.extras(synthetic, systemSlots, from, to, routineKeys)
        val notice = NoticeSummary(
            (sorted.sumOf { it.accesses + it.calls } + extras.sumOf { it.count }).toInt(),
            (sorted.filter { it.kind.id !in routine }.sumOf { it.background } + extras.sumOf { it.background }).toInt()
        )
        val entries = if (overview) synthetic + netsByKey.flatMap { (key, nets) ->
            nets.map { LogEntry(key, it) }
        } else emptyList()
        val totals = if (overview) {
            val counts = HashMap<String, Int>()
            val backgrounds = HashMap<String, Int>()
            val lasts = HashMap<String, Long>()
            val byApp = HashMap<String, HashMap<AppKey, Int>>()
            for ((key, bucket) in buckets) for ((category, c) in bucket.cats) {
                val count = c.accesses + c.calls
                if (count == 0) continue
                counts.merge(category, count, Int::plus)
                backgrounds.merge(category, c.background, Int::plus)
                byApp.getOrPut(category) { HashMap() }.merge(key, count, Int::plus)
                val last = maxOf(c.lastT, c.events.maxOfOrNull { it.t } ?: 0L)
                if (last > lasts[category].orZero()) lasts[category] = last
            }
            counts.mapValues { (id, count) ->
                CategorySummary(id, count, byApp[id]!!.map { it.key to it.value }.sortedWith(
                    compareByDescending<Pair<AppKey, Int>> { it.second }.thenBy { it.first.uid }.thenBy { it.first.pkg ?: "" }),
                    backgrounds[id] ?: 0, lasts[id] ?: 0L)
            }
        } else emptyMap()
        val groups = if (overview) rules.groups.mapNotNull { g ->
            g.categories.mapNotNull { totals[it] }.sortedByDescending { it.count }.takeIf { it.isNotEmpty() }
                ?.let { GroupSummary(g.id, it, g.icon) }
        } else emptyList()
        val collection = collectionOf(from, to, coverage, enabled = overview)
        return Report(
            from, groups, sorted, split.raised, emptyList(), categoryGroups(),
            groupIcons(), routine, systemSlots,
            collection, split.expected, if (overview) earlier(from) else emptyList(), notice, entries,
            netsByKey.values.flatten().maxOfOrNull { it.t },
            if (overview) earlierCoverage(from) else emptyList()
        )
    }

    private fun earlierCoverage(from: Long): List<DayCoverage.Row> {
        val date = java.time.Instant.ofEpochMilli(from).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        return store.dayCoverage(
            date.minusDays(DayCoverage.KEEP_DAYS.toLong()).toString(),
            date.minusDays(1).toString()
        )
    }

    private fun Long?.orZero(): Long = this ?: 0L

    private fun summaryBuckets(from: Long, to: Long): Map<AppKey, SummaryBucket> {
        val hourMs = HourSummaryRow.HOUR_MS
        val firstFull = if (Math.floorMod(from, hourMs) == 0L) from else HourSummaryRow.hourOf(from) + hourMs
        val lastFullEnd = HourSummaryRow.hourOf(to)
        val buckets = HashMap<AppKey, SummaryBucket>()
        fun merge(source: Map<AppKey, SummaryBucket>) {
            for ((key, b) in source) {
                val target = buckets.getOrPut(key) { SummaryBucket() }
                for ((category, c) in b.cats) {
                    val tc = target.cats.getOrPut(category) { CatBucket() }
                    tc.accesses += c.accesses; tc.denied += c.denied; tc.background += c.background
                    tc.calls += c.calls; if (c.lastT > tc.lastT) tc.lastT = c.lastT
                    tc.events += c.events; tc.deniedEvents += c.deniedEvents
                }
            }
        }
        if (firstFull < lastFullEnd) {
            val ready = prepareHourSummaries(firstFull, lastFullEnd)
            val pad = HourSummaryRow.PAD_MS
            // Merged in time order (head partial hour, whole hours, tail), so each bucket's events
            // come out sorted and the system-share rule keeps them without sorting again.
            if (from < firstFull) {
                val contextTo = minOf(to, firstFull + pad)
                merge(rawBuckets(from, firstFull, from, contextTo) { it >= from && it < firstFull })
            }
            var hour = firstFull
            while (hour < lastFullEnd) {
                if (hour in ready) {
                    var end = hour + hourMs
                    while (end < lastFullEnd && end in ready) end += hourMs
                    val cached = HashMap<AppKey, SummaryBucket>()
                    for (row in store.hourSummaryRows(hour, end)) {
                        cached.getOrPut(row.appKey) { SummaryBucket() }.add(row)
                    }
                    merge(cached)
                    hour = end
                } else {
                    // Not built yet (queued in the background): classify these hours from raw records
                    // with the same context an hour build would use, so the totals stay exact meanwhile.
                    // Long blocks are classified a day at a time so a dense 30-day fallback never
                    // holds the whole window's records in memory at once.
                    var end = hour + hourMs
                    while (end < lastFullEnd && end !in ready) end += hourMs
                    var segFrom = hour
                    while (segFrom < end) {
                        val segEnd = minOf(segFrom + RAW_FALLBACK_CHUNK_HOURS * hourMs, end)
                        merge(rawBuckets(segFrom, segEnd - 1, segFrom - pad, segEnd - 1 + pad) {
                            it >= segFrom && it < segEnd
                        })
                        segFrom = segEnd
                    }
                    hour = end
                }
            }
            if (lastFullEnd <= to) {
                val contextFrom = maxOf(from, lastFullEnd - pad)
                merge(rawBuckets(lastFullEnd, to, contextFrom, to) { it >= lastFullEnd && it <= to })
            }
        } else {
            merge(rawBuckets(from, to, from, to) { it >= from && it <= to })
        }
        return buckets
    }

    /**
     * Classifies raw rows in [contextFrom]..[contextTo] and keeps only records accepted by [keep]:
     * context on either side of a partial hour keeps cross-boundary overlap and call matching intact.
     */
    private fun rawBuckets(
        segmentFrom: Long, segmentTo: Long, contextFrom: Long, contextTo: Long, keep: (Long) -> Boolean
    ): Map<AppKey, SummaryBucket> {
        if (segmentFrom > segmentTo) return emptyMap()
        val buckets = HashMap<AppKey, SummaryBucket>()
        for (uid in store.uids(contextFrom, contextTo)) {
            val rows = ArrayList<MingjiStore.Access>()
            // Sessions that began before the context and still run into it match calls and absorb
            // them as they do in a full report; keep() below sees their start is outside the kept
            // range, so they are never counted as records of this segment or hour.
            store.forEachAccessSpanningBefore(contextFrom, contextFrom - HourSummaryRow.PAD_MS, uid) { rows += it }
            rows += store.accesses(contextFrom, contextTo, uid)
            val data = classify(rows, store.calls(contextFrom, contextTo, uid))
            // Both lists are in time order; adding them merged keeps each bucket's events sorted.
            var ai = 0
            var ci = 0
            while (ai < data.accesses.size || ci < data.calls.size) {
                if (ci >= data.calls.size || (ai < data.accesses.size && data.accesses[ai].first.t <= data.calls[ci].first.t)) {
                    val (access, category) = data.accesses[ai++]
                    if (!keep(access.t)) continue
                    buckets.getOrPut(AppKey(access.uid, access.pkg)) { SummaryBucket() }.addAccess(access, category)
                } else {
                    val (call, category) = data.calls[ci++]
                    if (!keep(call.t)) continue
                    buckets.getOrPut(callKey(call)) { SummaryBucket() }.addCall(call, category)
                }
            }
        }
        return buckets
    }

    /**
     * Prepares cached hourly rows for whole hours in [fromHour]..[toHour) and answers which hours
     * are ready to read. Built and clean hours are ready at once; hours with no raw row at all are
     * marked built by one query instead of being classified one by one; a few missing or dirty hours
     * are rebuilt here as before. When many hours need building (a rule, exclusion or provider change
     * discards them all), the newest hour is rebuilt here and the rest are queued for a background
     * worker, newest first; until an hour is built the caller classifies it from raw records, so
     * every report stays exact meanwhile.
     */
    private fun prepareHourSummaries(fromHour: Long, toHour: Long): Set<Long> {
        val version = HourSummaryRow.version(rules, store.exclusions, summarySalt())
        val failures = ArrayList<Pair<Long, Throwable>>()
        val ready = synchronized(hourSummaryLock) {
            if (store.hourSummaryVersion() != version) {
                store.resetHourSummaries(version)
                synchronized(summaryBuildLock) { failedHourUntil.clear() }
            }
            val ready = HashSet<Long>()
            val missing = ArrayList<Long>()
            val built = store.hourSummaryBuiltHours(fromHour, toHour)
            val dirty = store.hourSummaryDirtyHours(fromHour, toHour)
            var hour = fromHour
            while (hour < toHour) {
                if (hour in built && hour !in dirty) ready += hour else missing += hour
                hour += HourSummaryRow.HOUR_MS
            }
            if (missing.isEmpty()) return@synchronized ready
            // One query over the raw tables skips every hour that holds nothing to summarise.
            val nonEmpty = store.hoursWithRows(missing.first(), missing.last() + HourSummaryRow.HOUR_MS)
            if (nonEmpty != null) {
                val empty = missing.filter { it !in nonEmpty }
                if (empty.isNotEmpty()) {
                    val marked = store.markHoursBuiltEmpty(empty)
                    if (marked.isNotEmpty()) {
                        ready += marked
                        missing.removeAll(marked)
                    }
                    if (missing.isEmpty()) return@synchronized ready
                }
            }
            val now = System.currentTimeMillis()
            if (missing.size <= SYNC_BUILD_LIMIT) {
                for (h in missing) {
                    if (hourBuildSuppressed(h, now)) continue
                    if (rebuildHourOrRecordFailure(h, failures)) ready += h
                }
            } else {
                // The newest hour is what the running session and today's views read first: build it here.
                val newest = missing.removeAt(missing.lastIndex)
                if (!hourBuildSuppressed(newest, now) && rebuildHourOrRecordFailure(newest, failures)) {
                    ready += newest
                } else {
                    missing += newest
                }
                scheduleHourBuilds(missing, version)
            }
            ready
        }
        for ((hour, error) in failures) onHourBuildFailure(hour, error)
        return ready
    }

    /** Whether a recent failure put [hour] in its retry cooldown; called while holding [hourSummaryLock]. */
    private fun hourBuildSuppressed(hour: Long, now: Long): Boolean = synchronized(summaryBuildLock) {
        if (failedHourUntil.isNotEmpty()) failedHourUntil.entries.removeAll { it.value <= now }
        (failedHourUntil[hour] ?: 0L) > now
    }

    /**
     * Rebuilds one hour for the calling thread; a failure is recorded for a retry after [HOUR_BUILD_RETRY_MS]
     * instead of escaping into the report caller. Called while holding [hourSummaryLock].
     */
    private fun rebuildHourOrRecordFailure(hour: Long, failures: MutableList<Pair<Long, Throwable>>): Boolean {
        val result = runCatching { store.rebuildHourSummary(hour) { computeHourRows(hour) } }
        val error = result.exceptionOrNull() ?: return result.getOrDefault(false)
        synchronized(summaryBuildLock) {
            failedHourUntil[hour] = System.currentTimeMillis() + HOUR_BUILD_RETRY_MS
        }
        failures += hour to error
        return false
    }

    /** Queues hours for the background worker; called while holding [hourSummaryLock]. */
    private fun scheduleHourBuilds(hours: List<Long>, version: String) {
        synchronized(summaryBuildLock) {
            val now = System.currentTimeMillis()
            if (failedHourUntil.isNotEmpty()) failedHourUntil.entries.removeAll { it.value <= now }
            if (summaryBuildVersion != version) {
                summaryBuildQueue.clear()
                summaryBuildVersion = version
            }
            val eligible = hours.filter { (failedHourUntil[it] ?: 0L) <= now }
            if (eligible.isEmpty()) return
            summaryBuildQueue.addAll(eligible)
            if (!summaryBuildRunning) {
                summaryBuildRunning = true
                val thread = Thread(::runHourBuilds, "mingji-hour-summary")
                thread.isDaemon = true
                thread.start()
            }
        }
    }

    /**
     * Builds queued hours one by one, newest first, with a short pause between them so other work is
     * not starved. An hour already built clean is skipped; a superseded version or a failed build
     * ends the run (only a queue still belonging to the failed version is dropped), and the next
     * summary request queues what is still missing again.
     */
    private fun runHourBuilds() {
        while (true) {
            val hour: Long
            val version: String
            synchronized(summaryBuildLock) {
                if (summaryBuildQueue.isEmpty()) {
                    summaryBuildRunning = false
                    return
                }
                val v = summaryBuildVersion
                if (v == null) {
                    summaryBuildQueue.clear()
                    summaryBuildRunning = false
                    return
                }
                hour = summaryBuildQueue.pollLast()
                version = v
            }
            var stop = false
            var failure: Throwable? = null
            synchronized(hourSummaryLock) {
                if (store.hourSummaryVersion() != version) {
                    stop = true
                } else {
                    val end = hour + HourSummaryRow.HOUR_MS
                    val built = store.hourSummaryBuiltHours(hour, end)
                    val dirty = store.hourSummaryDirtyHours(hour, end)
                    if (hour !in built || hour in dirty) {
                        val result = runCatching { store.rebuildHourSummary(hour) { computeHourRows(hour) } }
                        failure = result.exceptionOrNull()
                        if (failure != null) stop = true
                    }
                }
            }
            failure?.let { error ->
                synchronized(summaryBuildLock) { failedHourUntil[hour] = System.currentTimeMillis() + HOUR_BUILD_RETRY_MS }
                onHourBuildFailure(hour, error)
            }
            if (stop) {
                synchronized(summaryBuildLock) {
                    if (summaryBuildVersion == version) {
                        summaryBuildQueue.clear()
                    }
                    if (summaryBuildQueue.isEmpty()) {
                        summaryBuildRunning = false
                        return
                    }
                }
            } else {
                try {
                    Thread.sleep(BUILD_GAP_MS)
                } catch (_: InterruptedException) {
                    synchronized(summaryBuildLock) { summaryBuildRunning = false }
                    return
                }
            }
        }
    }

    /**
     * Classifies one hour with a small context on each side, keeping records whose start is inside
     * it. The hour's rows and their context are read once for every uid and grouped in memory, so
     * an hour with many apps costs a fixed number of queries instead of four per app; classification
     * still runs per uid, so the result matches the per-uid path. Only this single-hour path batches:
     * the day-chunked raw fallback in [rawBuckets] keeps reading one uid at a time to bound memory.
     */
    private fun computeHourRows(hour: Long): List<HourSummaryRow> {
        val end = hour + HourSummaryRow.HOUR_MS
        val pad = HourSummaryRow.PAD_MS
        val contextFrom = hour - pad
        val contextTo = end + pad
        val accesses = HashMap<Int, MutableList<MingjiStore.Access>>()
        // Sessions that began before the context and still run into it match calls and absorb
        // them as they do in a full report; the range check below sees their start is outside the
        // kept range, so they are never counted as records of this hour.
        store.forEachAccessSpanningBefore(contextFrom, contextFrom - HourSummaryRow.PAD_MS, null) { row ->
            accesses.getOrPut(row.uid) { ArrayList() } += row
        }
        store.forEachAccess(contextFrom, contextTo, null) { row ->
            accesses.getOrPut(row.uid) { ArrayList() } += row
        }
        val calls = HashMap<Int, MutableList<MingjiStore.Call>>()
        store.forEachCall(contextFrom, contextTo, null) { call ->
            calls.getOrPut(call.uid) { ArrayList() } += call
        }
        val buckets = HashMap<AppKey, SummaryBucket>()
        for (uid in store.uids(contextFrom, contextTo)) {
            val data = classify(accesses[uid].orEmpty(), calls[uid].orEmpty())
            // Both lists are in time order; adding them merged keeps each bucket's events sorted.
            var ai = 0
            var ci = 0
            while (ai < data.accesses.size || ci < data.calls.size) {
                if (ci >= data.calls.size || (ai < data.accesses.size && data.accesses[ai].first.t <= data.calls[ci].first.t)) {
                    val (access, category) = data.accesses[ai++]
                    if (access.t < hour || access.t >= end) continue
                    buckets.getOrPut(AppKey(access.uid, access.pkg)) { SummaryBucket() }.addAccess(access, category)
                } else {
                    val (call, category) = data.calls[ci++]
                    if (call.t < hour || call.t >= end) continue
                    buckets.getOrPut(callKey(call)) { SummaryBucket() }.addCall(call, category)
                }
            }
        }
        return buckets.flatMap { (key, bucket) ->
            bucket.cats.map { (category, c) ->
                HourSummaryRow(hour, key.uid, key.pkg.orEmpty(), category, c.accesses, c.denied, c.background,
                    c.calls, c.lastT, c.events, c.deniedEvents)
            }
        }
    }

    /**
     * The stretches the monitor ran inside [from]..[to], from the sessions on record and their
     * notes: the coverage [ObservationQuality] is told about when the caller has not handed it over.
     */
    private fun watchedWithin(from: Long, to: Long): List<LongRange> {
        val overlapping = store.sessions().filter { it.start < to && (it.end ?: to) > from }
        if (overlapping.isEmpty()) return emptyList()
        return overlapping.flatMap { session ->
            Coverage.compute(session.start, session.end,
                store.monitorEvents(session.start - Coverage.MAX_GAP_MS, session.end ?: to), to).spans
        }
    }

    fun detail(key: AppKey, from: Long, to: Long): AppDetail {
        val data = classify(store.accesses(from, to, key.uid), store.calls(from, to, key.uid))
        val ownsUidTraffic = key.uid != excludedUid && ownerOf(key.uid, null) == key.pkg
        val contacts = if (ownsUidTraffic) store.connections(from, to, key.uid).filterNot(::isLookupTraffic).map(::persistent) else emptyList()
        val accessRows = data.accesses.filter { it.first.pkg == key.pkg }
        val callRows = data.calls.filter { ownerOf(it.first.uid, it.first.process) == key.pkg }
        val names = DomainNames(store.lookups(from - DomainNames.LOOKBACK_MS, to))
        val nets = conversations(contacts, names)
        val starts = store.processStarts(from, to, key.uid)
            .filter { it.appKey == key }
        // Behaviors and network activity are told apart: a connection is not something the app read.
        val actions = key.pkg?.let { store.userActions(from, to, it) }.orEmpty().filter(::showAction).map { TimelineItem.ActionItem(it) }
        val items = (Segments.merge(records(accessRows, callRows, emptyList(), starts, data)) + actions).sortedByDescending { it.t }
        val routine = kindOf(key).id in attentionRules?.routineKinds.orEmpty()
        // Network activity is one list: where it connected, each with the lookups of its domain, then
        // what it only looked up.
        val domains = if (ownsUidTraffic) domains(store.lookups(from, to, key.uid)).associateBy { it.domain } else emptyMap()
        val destinations = nets.groupBy { it.label }.map { (label, list) ->
            val latest = list.maxBy { it.connection.end }
            Destination(label, list.size, latest.connection.end, sumOrNull(list.map { it.connection.sent }),
                sumOrNull(list.map { it.connection.received }), list.map { it.connection.port }.distinct().sorted(), latest,
                lookups = domains[label]?.lookups ?: 0)
        }.sortedByDescending { it.last }
        val reached = destinations.map { it.label }.toSet()
        val traffic = if (ownsUidTraffic) traffic(from, to)[key.uid] else null
        return AppDetail(items, categoryGroups(), rules.groups.associate { it.id to it.icon },
            Behavior.summaries(items, routine), routine, destinations, traffic,
            domains.values.filter { it.domain !in reached }.sortedWith(compareByDescending<DomainSummary> { it.lookups }.thenByDescending { it.last }),
            systemCounts = key.pkg?.let { pkg -> systemCounts(store.opCounts(from, to, key.uid).filter { it.pkg == pkg }, from, to) }.orEmpty(),
            sharedUid = if (key.uid < 0) emptyList() else packagesOfUid(key.uid).sorted().takeIf { it.size > 1 }.orEmpty(),
            from = from, to = to)
    }

    private fun showAction(action: MingjiStore.UserAction): Boolean = store.exclusions.let {
        !it.hides(action.uid, action.pkg) && !it.blocks(action.uid, action.pkg, action.t)
    }

    /** The system's counts per kind of data, most first; operations outside every kind are left out. */
    private fun systemCounts(rows: List<MingjiStore.OpCount>, from: Long, to: Long): List<SystemCount> =
        rows.mapNotNull { inWindow(it, from, to) }.mapNotNull { r -> (rules.categoryOf(r.op) ?: r.op.takeIf(SystemCount::isVendor))?.let { it to r } }
            .groupBy({ it.first }, { it.second })
            .map { (category, list) -> list.filter { it.op !in rules.activeOnlyOps && it.op !in rules.callConfirmedOps }.let { used ->
                SystemCount(category, used.sumOf { it.fg }, used.sumOf { it.bg }, list.sumOf { rejected(it) })
            } }
            .filter { it.fg + it.bg + it.rejected > 0 }
            // Kinds of data first, then the maker's own operations.
            .sortedWith(compareBy<SystemCount> { it.vendor }.thenByDescending { it.fg + it.bg + it.rejected })

    /** [r]'s share inside [from, to], cut by time as [SystemShare] cuts a slot; null when none of it is. */
    private fun inWindow(r: MingjiStore.OpCount, from: Long, to: Long): MingjiStore.OpCount? {
        val a = maxOf(r.from, from)
        val b = minOf(r.to, to)
        if (r.to <= r.from) return r.takeIf { r.from in from..to }
        if (a >= b) return null
        if (a == r.from && b == r.to) return r
        fun cut(n: Long) = n * (b - r.from) / (r.to - r.from) - n * (a - r.from) / (r.to - r.from)
        // Uses cut as one, so they add up to what the chart places for the slot.
        val uses = cut(r.fg + r.bg)
        val bg = cut(r.bg).coerceIn(0L, uses)
        val rejected = cut(r.fgRejected + r.bgRejected)
        val bgRejected = cut(r.bgRejected).coerceIn(0L, rejected)
        return r.copy(fg = uses - bg, bg = bg, fgRejected = rejected - bgRejected, bgRejected = bgRejected,
            durationMs = cut(r.durationMs))
    }

    /** Refusals of sensitive operations the system actually recorded. */
    private fun rejected(r: MingjiStore.OpCount): Long {
        // A check refused nothing the app asked for; what a maker's own operation guards is not published.
        if (r.op in rules.checkedOps || r.op in rules.activeOnlyOps || SystemCount.isVendor(r.op)) return 0
        return r.fgRejected + r.bgRejected
    }

    private fun domains(lookups: List<MingjiStore.Lookup>): List<DomainSummary> =
        lookups.groupBy { it.domain }.map { (domain, list) ->
            DomainSummary(domain, list.sumOf { it.count }, list.maxOf { it.end }, list.any { it.rcode == 0 && it.answers.isNotEmpty() })
        }.sortedWith(compareByDescending<DomainSummary> { it.lookups }.thenByDescending { it.last })

    private fun sumOrNull(values: List<Long?>): Long? = values.filterNotNull().takeIf { it.isNotEmpty() }?.sum()

    /** One application's classified records before segment grouping. */
    private fun records(
        accessRows: List<Pair<MingjiStore.Access, String>>,
        callRows: List<Pair<MingjiStore.Call, String>>,
        nets: List<TimelineItem.NetItem>,
        starts: List<MingjiStore.ProcessStart>,
        data: Classified
    ): List<TimelineItem> {
        val accesses = accessRows.map { TimelineItem.AccessItem(it.first, it.second, data.absorbed[it.first].orEmpty()) }
        val calls = callRows.map { TimelineItem.CallItem(it.first, it.second) }
        return accesses + calls + starts.map { TimelineItem.ProcessItem(it) } + nets
    }

    private fun categoryGroups(): Map<String, String> =
        rules.groups.flatMap { g -> g.categories.map { it to g.id } }.toMap()

    /**
     * One app's connections as conversations, each labeled with a prior lookup or its address and marked when the app sent at
     * least the threshold while in the background. Conversations are related by address first and
     * labeled afterwards, so skipping lookups only changes labels (and the destinations count), not
     * which contacts merge or how many conversations sent in the background. Only what was measured
     * is told: nothing is guessed about what was sent or why.
     */
    private fun conversations(contacts: List<MingjiStore.Connection>, names: DomainNames): List<TimelineItem.NetItem> =
        labelConversations(NetCorrelation.conversations(contacts), names)

    /** Labels conversations that are already merged by [NetCorrelation], keeping their time order. */
    private fun labelConversations(merged: List<MingjiStore.Connection>, names: DomainNames): List<TimelineItem.NetItem> {
        val threshold = attentionRules?.sentInBackgroundBytes ?: AttentionRules.DEFAULT_SENT_IN_BACKGROUND_BYTES
        return merged.map { c ->
            val label = names.domainOf(c.uid, c.addr, c.t) ?: c.addr
            TimelineItem.NetItem(c, label, sentInBackground = (c.sentUnattended ?: 0L) >= threshold)
        }.sortedBy { it.t }
    }

    private fun attention(apps: List<AppSummary>): List<Attention> = attentionRules?.items.orEmpty().mapNotNull { item ->
        val measure: (AppSummary) -> Int = when (item.id) {
            // The monitor's count, or the system's when it counted more (it also covers time the monitor
            // was not running); never both added up, as they overlap.
            AttentionRules.BACKGROUND -> { a -> maxOf(a.background.toLong(), a.systemBackground).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
            AttentionRules.SENT_IN_BACKGROUND -> { a -> a.sentInBackground }
            AttentionRules.FREQUENT -> { a -> a.frequent?.count ?: 0 }
            AttentionRules.FREQUENT_LOW -> { a -> a.frequentLow?.count ?: 0 }
            AttentionRules.FREQUENT_DENIED -> { a -> a.frequentDenied?.count ?: 0 }
            else -> return@mapNotNull null
        }
        Attention(item.id, apps.filter { it.kind.id in item.kinds && measure(it) > 0 }.sortedByDescending(measure).map { it.key })
    }

    private fun classify(accessRows: List<MingjiStore.Access>, callRows: List<MingjiStore.Call>): Classified {
        val serving = attentionRules?.onBehalfAttributions.orEmpty()
        // A location provider locating whichever app asked: that app's own access is noted as well.
        val locating = attentionRules?.locationProviderCategories.orEmpty()
        // Work done for another app is that app's access, recorded for it as well: left out here.
        val recordedAccesses = accessRows.filter { it.uid != excludedUid }.filter { countsAsUse(it, rules) }
            .map { if (persistentOf(it.pkg)) it.copy(state = PERSISTENT) else it }
            .mapNotNull { row -> rules.categoryOf(row.op)?.let { row to it } }
            .filterNot { (a, c) -> a.proxied || a.attr in serving || c in locating && locationProviderOf(a.pkg) }
        // The privacy record shows only what went through.
        // Asked per call below; the index answers it by time instead of walking every access of the app.
        // It keeps only what went through: a refused access, or one without a package name, never counts.
        val near = AccessIndex(recordedAccesses, MATCH_MS)
        // A call the monitor could not tie to any caller tells nothing about anyone: left out.
        val traced = callRows.filter { it.uid != excludedUid && it.uid >= 0 }
            .map { if (persistentOf(ownerOf(it.uid, it.process))) it.copy(state = PERSISTENT) else it }.mapNotNull { call ->
            val category = rules.categoryOfCall(call.iface, call.method) ?: return@mapNotNull null
            val key = callKey(call)
            if (category in locating && locationProviderOf(key.pkg)) return@mapNotNull null
            // Where the system records a kind of data whenever it hands it over, a call its record does
            // not show around then may have returned nothing (a clipboard read from the background, a
            // media query for the app's own files, a last location not yet known): what it got cannot
            // be told, so it is left out.
            val recordedAs = recordedAs(category)
            if (recordedAs.isNotEmpty() && !near.any(key, recordedAs, call.t, call.end)) return@mapNotNull null
            call to category
        }
        // A note the system also makes when it only checks an app's rights (usage access, asked while
        // the app reads its own traffic) says what the app may read, not what it read: it counts only
        // beside a traced call of the same kind of data. The calls are indexed by app and kind, so
        // the check does not walk every call of the app for each such note.
        var confirmIndex: CallIndex? = null
        val accesses = recordedAccesses.filter { (a, c) ->
            if (a.op !in rules.callConfirmedOps) return@filter true
            val index = confirmIndex ?: CallIndex(traced, MATCH_MS, ::callKey).also { confirmIndex = it }
            index.any(AppKey(a.uid, a.pkg), c, a.t, maxOf(a.end, a.t))
        }
        val overlap = Overlap.absorb(accesses.filterNot { it.first.denied }, traced,
            ownerOf = { callKey(it).pkg }, recordedAs = ::recordedAs)
        return Classified(overlap.calls, accesses, overlap.absorbed)
    }

    private fun callKey(call: MingjiStore.Call) = AppKey(call.uid, ownerOf(call.uid, call.process))

    /** A persistent system app is part of the system wherever its process stands; nothing it sends is sent while not in use. */
    private fun persistent(c: MingjiStore.Connection): MingjiStore.Connection =
        if (persistentOf(ownerOf(c.uid, null))) c.copy(state = PERSISTENT, sentUnattended = c.sentUnattended?.let { 0L }) else c

    companion object {
        private const val MATCH_MS = 60_000L
        private const val HOUR_MS = 3_600_000L

        /** App order shared by both the full and the summary report. */
        private val APP_ORDER = compareByDescending<AppSummary> { it.sentInBackground }
            .thenByDescending { it.background }
            .thenByDescending { it.systemBackground }
            .thenByDescending { it.accesses + it.calls }.thenByDescending { it.traffic?.total ?: 0L }
            // Ties go by uid, so reading the window one uid at a time cannot reorder them.
            .thenBy { it.key.uid }.thenBy { it.key.pkg ?: "" }
        /** More missing hours than this are rebuilt in the background instead of on the calling thread. */
        private const val SYNC_BUILD_LIMIT = 4
        /** Pause between two background hour builds so report reads and sync writes are not starved. */
        private const val BUILD_GAP_MS = 5L
        private const val RAW_FALLBACK_CHUNK_HOURS = 24
        private const val HOUR_BUILD_RETRY_MS = 60_000L

        /**
         * The app was not in front of the user: one kept up by a foreground service (a notification is
         * all that shows), or a background, cached or gone process. A persistent system process (the status bar,
         * the phone service) is part of the system on screen, not an app working behind the user. Only
         * "top" and "fg" (visible, or serving what is on screen, such as the keyboard) count as in use.
         */
        fun isBackground(state: String?) = state in UNATTENDED_STATES

        /**
         * Not in use: in the background, or with the screen off. A persistent system process is the
         * system itself, so neither applies to it.
         */
        fun isUnattended(state: String?, screen: Boolean?): Boolean =
            state != PERSISTENT && (isBackground(state) || screen == false)

        const val PERSISTENT = "pers"

        /**
         * Whether an access tells what the app did. The system notes some operations when it only checks
         * an app's rights while serving something else: a refusal of those refused nothing the app asked
         * for, and for an operation used only while active, a plain note is such a check.
         */
        fun countsAsUse(row: MingjiStore.Access, rules: AccessRules): Boolean {
            if (!row.allowed && !row.denied) return false
            if (row.denied && row.op in rules.checkedOps) return false
            if (row.op in rules.activeOnlyOps) return row.source == "active" || row.source == "system" && row.end > row.t
            return true
        }

        /**
         * DNS on port 53, to the network's resolver or to the domain recorder's own address: a
         * lookup, not a place the app went. The system resolver sends it on the app's behalf; the
         * lookup itself is told by domain recording when that is on.
         */
        fun isLookupTraffic(c: MingjiStore.Connection): Boolean =
            c.port == 53 || c.addr.startsWith(DOMAIN_RECORDER_PREFIX) || isClosingTail(c)

        /**
         * The kernel lists a socket its app already closed under uid 0 while it finishes; the monitor
         * now skips these, but records from before show them as root's, with nothing sent or received.
         */
        private fun isClosingTail(c: MingjiStore.Connection): Boolean =
            c.uid == 0 && (c.sent ?: 0L) == 0L && (c.received ?: 0L) == 0L

        /** The private addresses of the domain recorder's VPN (see DomainVpnService). */
        private const val DOMAIN_RECORDER_PREFIX = "10.215.173."

        /** The 60 minutes with the most of [category], from (time, count) records; null for none. */
        fun busiestHour(category: String, records: List<Pair<Long, Int>>): Peak? {
            val sorted = records.sortedBy { it.first }
            var start = 0
            var sum = 0
            var best: Peak? = null
            for (i in sorted.indices) {
                sum += sorted[i].second
                while (sorted[i].first - sorted[start].first >= HOUR_MS) sum -= sorted[start++].second
                if (sum > (best?.count ?: 0)) best = Peak(category, sum, sorted[start].first, sorted[i].first)
            }
            return best
        }
        private val UNATTENDED_STATES = setOf("fgsvc", "bg", "cch", "gone")

        /**
         * Totals per category over one window, counted as the records are read rather than kept as one
         * object per record: a long window holds hundreds of thousands of them, and nothing here needs
         * them once counted. A refused attempt gave the app nothing, wherever it was, so it joins no
         * category's totals (it is counted per app instead).
         *
         * [callKey] attributes a call to the app that made it, which its uid alone does not always say.
         */
        internal fun categorySummaries(
            accesses: List<Pair<MingjiStore.Access, String>>,
            calls: List<Pair<MingjiStore.Call, String>>,
            callKey: (MingjiStore.Call) -> AppKey = { AppKey(it.uid, it.process) }
        ): Map<String, CategorySummary> = CategoryTotals().also { it.add(accesses, calls, callKey) }.summaries()

        /**
         * The busiest 60 minutes of any category among one app's records that reached its threshold, the
         * one furthest past it; null when none did. [denied] picks refused attempts (accesses only, as a
         * call is never refused).
         */
        internal fun peak(
            accesses: List<Pair<MingjiStore.Access, String>>,
            calls: List<Pair<MingjiStore.Call, String>>,
            denied: Boolean,
            rules: AttentionRules,
            exclude: Set<String> = emptySet(),
            /** When present, only these categories count; an empty set therefore matches none. */
            only: Set<String>? = null
        ): Peak? {
            fun kept(category: String) = category !in exclude && (only == null || category in only)
            // Totals first, without building a (time, count) pair per record: a category below its
            // threshold can never reach it in any 60 minutes, so its pairs are never built.
            val totals = LinkedHashMap<String, Long>()
            for ((access, category) in accesses) {
                if (access.denied != denied || !kept(category)) continue
                totals.merge(category, access.count.toLong(), Long::plus)
            }
            if (!denied) for ((call, category) in calls) {
                if (kept(category)) totals.merge(category, call.count.toLong(), Long::plus)
            }
            val passing = LinkedHashMap<String, Long>()
            for ((category, total) in totals) {
                if (total >= rules.thresholdFor(category)) passing[category] = total
            }
            if (passing.isEmpty()) return null
            val byCategory = LinkedHashMap<String, MutableList<Pair<Long, Int>>>()
            for (category in passing.keys) byCategory[category] = ArrayList()
            for ((access, category) in accesses) {
                if (access.denied != denied || !kept(category) || category !in passing) continue
                byCategory.getValue(category) += access.t to access.count
            }
            if (!denied) for ((call, category) in calls) {
                if (!kept(category) || category !in passing) continue
                byCategory.getValue(category) += call.t to call.count
            }
            var best: Peak? = null
            var bestRatio = 0.0
            for ((category, list) in byCategory) {
                val peak = busiestHour(category, list)?.takeIf { it.count >= rules.thresholdFor(category) } ?: continue
                val ratio = peak.count.toDouble() / rules.thresholdFor(category)
                if (best == null || ratio > bestRatio) {
                    best = peak
                    bestRatio = ratio
                }
            }
            return best
        }

        /** The same peak rule applied to already classified (time, count) events per category. */
        internal fun peakEvents(
            events: Map<String, List<Pair<Long, Int>>>,
            rules: AttentionRules,
            exclude: Set<String> = emptySet(),
            only: Set<String>? = null
        ): Peak? = events.mapNotNull { (category, list) ->
            if (category in exclude || (only != null && category !in only) || list.isEmpty()) return@mapNotNull null
            val threshold = rules.thresholdFor(category)
            // No 60 minutes can hold more than the category's total: skip building and sorting it.
            if (list.sumOf { it.second.toLong() } < threshold) return@mapNotNull null
            busiestHour(category, list)?.takeIf { it.count >= threshold }
        }.maxByOrNull { it.count.toDouble() / rules.thresholdFor(it.category) }
    }
}
