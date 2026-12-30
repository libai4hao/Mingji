// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.MonitorController.Problem
import com.libai4hao.mingji.MonitorController.Range
import com.libai4hao.mingji.R
import com.libai4hao.mingji.access.unavailable
import com.libai4hao.mingji.adb.AirModePairingManager.PairingState
import com.libai4hao.mingji.adb.messageRes
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.AppKind
import com.libai4hao.mingji.data.AttentionRules
import com.libai4hao.mingji.data.LogEntry
import com.libai4hao.mingji.data.TimelineItem
import com.libai4hao.mingji.startProblem
import com.libai4hao.mingji.ui.icons.MingjiIcons
import com.libai4hao.mingji.ui.theme.AppShapes
import com.libai4hao.mingji.ui.theme.Ink
import com.libai4hao.mingji.ui.theme.StatusWarning

@Composable
internal fun HomeScreen(
    controller: MonitorController,
    labels: AppLabels,
    timelineSnapshot: TimelineSnapshot<LogEntry>,
    onOpenGroup: (String) -> Unit,
    onOpenAttention: (String) -> Unit,
    onOpenLog: (LogEntry) -> Unit,
    onOpenApp: (AppKey) -> Unit,
    onOpenPairing: () -> Unit,
    onOpenNetwork: () -> Unit
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val pairingFlow = state.method == com.libai4hao.mingji.access.AccessMethod.WIRELESS &&
        state.pairingState in setOf(PairingState.DISCOVERING, PairingState.AWAITING_CODE, PairingState.PAIRING)
    // Ready to start by the chosen way: paired, root granted, or Shizuku allowed.
    val paired = state.ready
    val ledger = state.ledger
    // Cards, tabs and the overview read the hourly summary; only the timeline needs detail records.
    val summary = state.summary ?: ledger
    var view by rememberSaveable { mutableStateOf(HomeView.TIMELINE.name) }
    // A view saved by a build that named it differently shows the timeline rather than crashing.
    val shownView = HomeView.entries.firstOrNull { it.name == view } ?: HomeView.TIMELINE
    LaunchedEffect(shownView) { controller.setDetailWanted(shownView == HomeView.TIMELINE) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { controller.setDetailWanted(false) } }
    val list = rememberLazyListState()
    val restoringScroll = remember { list.firstVisibleItemIndex > 0 }
    // Routine system work is listed like everything else; it is only never marked as needing a look.
    val routineKeys = remember(summary) {
        summary?.apps.orEmpty().filter { it.kind.id in summary?.routineKinds.orEmpty() }.map { it.key }.toSet()
    }
    var filter by rememberSaveable { mutableStateOf(TimelineFilter.ALL.name) }
    var rankName by rememberSaveable { mutableStateOf(AppRank.ALL.name) }
    val rank = AppRank.entries.firstOrNull { it.name == rankName } ?: AppRank.ALL
    var rankAll by rememberSaveable { mutableStateOf(false) }
    var routineOpen by rememberSaveable { mutableStateOf(false) }
    val selectedFilter = TimelineFilter.entries.firstOrNull { it.name == filter } ?: TimelineFilter.ALL
    val filterQuery = state.shownRange to selectedFilter
    val timeline = if (shownView == HomeView.TIMELINE && ledger != null) {
        rememberTimeline(controller, ledger.timelineSource, filterQuery, list,
            snapshot = timelineSnapshot, reuseKey = state.shownRange) {
            selectedFilter.matches(it.item)
        }
    } else null
    val toggled = rememberToggledDays(state.range, filter)
    val activity = state.activity
    // The curve grows at its end while the monitor runs and the range reaches now.
    // The range the report was built for: the picked one runs ahead while it is rebuilt.
    val built = state.shownRange
    val live = state.running && (built != Range.SESSION || state.sessionOpen)
    var picked by remember(built, state.window.first, activity?.buckets?.stepMs) { mutableStateOf<Int?>(null) }
    val days = rememberTimelineDays(timeline?.days.orEmpty(), toggled.value)
    val bottom = 32.dp + LocalTabBarInset.current
    val density = LocalDensity.current
    var filterSpacing by rememberSaveable(built) { mutableIntStateOf(0) }
    var switchingFilter by rememberSaveable(built) { mutableStateOf(false) }
    LaunchedEffect(timeline, filterQuery) {
        if (!switchingFilter || timeline == null || timelineSnapshot.query != filterQuery) return@LaunchedEffect
        // Wait for the new rows to lay out before trimming space a short result needs below it.
        withFrameNanos {}
        withFrameNanos {}
        val layout = list.layoutInfo
        val last = layout.visibleItemsInfo.firstOrNull { it.index == layout.totalItemsCount - 2 }
        val gap = last?.let { layout.viewportEndOffset - it.offset - it.size - with(density) { bottom.roundToPx() } }
        filterSpacing = (gap ?: 0).coerceIn(0, filterSpacing)
        switchingFilter = false
    }

    val scrolled by remember { androidx.compose.runtime.derivedStateOf { list.canScrollBackward } }
    HidingTopBar(stringResource(R.string.tab_monitor), scrolled) { top ->
    if (shownView == HomeView.TIMELINE && timeline == null && timelineSnapshot.index == null && restoringScroll) {
        return@HidingTopBar
    }
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        state = list,
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = top + PageTopGap, bottom = bottom)
    ) {
        // The monitoring service: running, interrupted, or ready to start once Wireless debugging is paired.
        val session = state.session
        item {
            // Never empty, even in the first frame before the card is measured: the list holds its place
            // by the first row it can see, and would otherwise keep the next one there and push the card
            // (with its progress and messages) above the screen as it grows.
            Box(Modifier.fillMaxWidth().heightIn(min = 1.dp)) {
                when {
                    state.sessionOpen && state.running && !pairingFlow && (state.problem == null || state.problem == Problem.STOP) -> SessionStrip(state, controller)
                    state.sessionOpen && !state.running &&
                        (paired || state.method == com.libai4hao.mingji.access.AccessMethod.NETWORK) && !pairingFlow && session != null ->
                        InterruptedCard(state, session, controller, onOpenNetwork)
                    else -> ServiceCard(state, controller, pairingFlow, paired, onOpenPairing, onOpenNetwork)
                }
            }
        }

        item {
            Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
                Segmented(
                    Range.entries.map { rangeLabel(it, session) },
                    selected = state.range.ordinal,
                    onSelect = { controller.setRange(Range.entries[it]) },
                    modifier = Modifier.fillMaxWidth()
                )
                RangeSwitchProgress(state.switching, Modifier.padding(top = 4.dp))
            }
        }

        if (summary == null || summary.apps.isEmpty()) {
            // Nothing recorded yet: the status above already says what to do, so only a running
            // monitor adds a word here.
            if (state.running) {
                item { Spacer(Modifier.height(24.dp)) }
                item { EmptyCard(stringResource(R.string.record_empty_running)) }
            }
            return@LazyColumn
        }

        if (activity != null) item {
            Surface(shape = AppShapes.Card, color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth().padding(top = RANGE_GAP)) {
                ActivityCard(activity, built, live, picked, { picked = it })
            }
        }

        item {
            Box(Modifier.padding(top = RANGE_GAP)) {
                AttentionCard(summary.attention, onOpenAttention, activity, expectedCount = summary.expected.sumOf { it.apps.size })
            }
        }

        if (summary.earlier.isNotEmpty()) item(key = "earlier-trend") {
            Box(Modifier.padding(top = RANGE_GAP)) { EarlierTrendCard(summary.earlier, summary.earlierCoverage) }
        }

        if (summary.collection.leftOut) item(key = "collection-note") {
            CollectionNotice(summary.collection, Modifier.padding(top = RANGE_GAP))
        }

        item {
            ViewTabs(
                HomeView.entries.map { stringResource(it.label) },
                selected = shownView.ordinal,
                onSelect = { view = HomeView.entries[it].name },
                modifier = Modifier.padding(top = 32.dp, bottom = 8.dp)
            )
        }

        when (shownView) {
            HomeView.TIMELINE -> {
                item(key = "timeline-filter") {
                    FilterChips(TimelineFilter.entries.map { stringResource(it.label) }, selectedFilter.ordinal,
                        Modifier.padding(top = 4.dp)) {
                        val next = TimelineFilter.entries[it].name
                        if (filter != next) {
                            // Measure at the existing offset even when the new filter removes most of the list.
                            filterSpacing = list.layoutInfo.viewportSize.height
                            switchingFilter = true
                            filter = next
                        }
                    }
                }
                if (timeline?.days?.isEmpty() == true) item {
                    Column(Modifier.padding(top = 12.dp)) { EmptyCard(stringResource(R.string.record_empty_running)) }
                }
                timelineItems(days, timeline?.records, "log", toggled::toggle) { entry, first, last ->
                    LogRow(
                        entry.item, routine = entry.key in routineKeys,
                        icon = recordIcon(entry.item, ledger?.groupOf ?: summary.groupOf, ledger?.groupIcons ?: summary.groupIcons),
                        app = entry.key to labels, first = first, last = last,
                        onClick = { onOpenLog(entry) }
                    )
                }
                if (filterSpacing > 0) item(key = "timeline-space") {
                    Spacer(Modifier.height(with(density) { filterSpacing.toDp() }))
                }
            }
            HomeView.APPS -> {
                item {
                    FilterChips(AppRank.entries.map { stringResource(it.label) }, rank.ordinal, Modifier.padding(top = 4.dp)) {
                        rankName = AppRank.entries[it].name; rankAll = false
                    }
                }
                item {
                    // Ranked by what was measured; routine system work is kept apart, below, folded.
                    val ranked = rank.rank(summary.apps.filter { it.key !in routineKeys })
                    val routine = rank.rank(summary.apps.filter { it.key in routineKeys })
                    Column(Modifier.padding(top = 12.dp)) {
                        if (ranked.isEmpty()) EmptyCard(stringResource(rank.empty))
                        else Card {
                            val top = ranked.first().second
                            ranked.take(if (rankAll) ranked.size else RANK_PAGE).forEachIndexed { index, (app, value) ->
                                if (index > 0) InsetDivider(start = RANK_DIVIDER_START)
                                RankRow(app, index + 1, value, top, labels, routine = false) { onOpenApp(app.key) }
                            }
                            if (!rankAll && ranked.size > RANK_PAGE) {
                                InsetDivider(start = 0.dp)
                                Text(stringResource(R.string.rank_show_all, formatCount(ranked.size.toLong())),
                                    style = MaterialTheme.typography.bodySmall, color = Ink.secondary, textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth().clickable { rankAll = true }.padding(vertical = 12.dp))
                            }
                        }
                        if (routine.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth().clip(AppShapes.Small).clickable { routineOpen = !routineOpen }
                                .padding(horizontal = 4.dp, vertical = 12.dp)) {
                                Text(stringResource(R.string.rank_routine, formatCount(routine.size.toLong())),
                                    style = MaterialTheme.typography.bodySmall, color = Ink.secondary, modifier = Modifier.weight(1f))
                                Text(stringResource(if (routineOpen) R.string.rank_routine_hide else R.string.rank_routine_show),
                                    style = MaterialTheme.typography.bodySmall, color = Ink.secondary)
                            }
                            if (routineOpen) Card {
                                val top = routine.first().second
                                routine.forEachIndexed { index, (app, value) ->
                                    if (index > 0) InsetDivider(start = RANK_DIVIDER_START)
                                    RankRow(app, null, value, top, labels, routine = true) { onOpenApp(app.key) }
                                }
                            }
                        }
                    }
                }
            }
            HomeView.TYPES -> {
                item { Spacer(Modifier.height(12.dp)) }
                item {
                    // Kinds of data and the network, the one used last first.
                    val top = summary.groups.maxOfOrNull { it.count } ?: 1
                    val network = summary.networkApps
                    val networkLast = summary.latestNetwork
                        ?: network.maxOfOrNull { it.last } ?: 0L
                    val rows: List<Pair<Long, @Composable () -> Unit>> = summary.groups.map { group ->
                        group.last to @Composable { GroupRow(group, top, onClick = { onOpenGroup(group.id) }) }
                    } + if (network.isEmpty()) emptyList() else listOf(networkLast to @Composable {
                        val bytes = network.sumOf { it.traffic?.total ?: 0L }
                        val flagged = network.sumOf { it.sentInBackground }
                        ListRow(
                            title = stringResource(R.string.section_network),
                            subtitle = listOfNotNull(
                                pluralStringResource(R.plurals.apps_count, network.size, formatCount(network.size.toLong())),
                                if (bytes > 0) formatBytes(bytes) else null
                            ).joinToString(" · "),
                            leading = { TimeColumn(networkLast); IconTile(MingjiIcons.Network) },
                            extra = if (flagged > 0) {
                                { Badges { Badge(stringResource(R.string.badge_sent_in_background, formatCount(flagged.toLong())), StatusWarning) } }
                            } else null,
                            onClick = { onOpenGroup(NETWORK_GROUP) }
                        ) { Chevron() }
                    })
                    Card {
                        rows.sortedByDescending { it.first }.forEachIndexed { index, (_, row) ->
                            if (index > 0) InsetDivider(start = TIME_COLUMN_WIDTH + 60.dp)
                            row()
                        }
                    }
                }
            }
        }
    }
    if (shownView == HomeView.TIMELINE) {
        TimelineScrubber(list, days, Modifier.align(Alignment.CenterEnd).windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(top = top + 8.dp, bottom = 16.dp + LocalTabBarInset.current),
            trailingItems = if (filterSpacing > 0) 1 else 0)
    }
    }
    if (state.capabilityPanel) state.capability?.let { CapabilityDialog(it, controller::hideCapabilities) }
    }
}

/** Between the range and the cards it governs: close enough to read as one group under it. */
private val RANGE_GAP = 8.dp

private enum class HomeView(val label: Int) {
    TIMELINE(R.string.view_timeline), APPS(R.string.view_by_app), TYPES(R.string.view_by_type)
}

/**
 * How the timeline narrows down: by circumstance, never by kind. What was done (reads, writes, calls,
 * Bluetooth, the network) is sorted in By type; here it is everything or what happened in the
 * background. What Android refused gave the app nothing, so it is marked on its row, not filtered for.
 */
private enum class TimelineFilter(val label: Int) {
    ALL(R.string.filter_all), BACKGROUND(R.string.filter_background);

    fun matches(item: TimelineItem): Boolean = when (this) {
        ALL -> true
        BACKGROUND -> (netView(item) ?: headOf(item)).let { isUnattended(it) || (it as? TimelineItem.NetItem)?.sentInBackground == true }
    }
}

/** A row of small choices, one picked: filled when picked, quiet otherwise. */
@Composable
internal fun FilterChips(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Surface(onClick = { onSelect(i) }, shape = RoundedCornerShape(50),
                color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surface) {
                Text(label, style = MaterialTheme.typography.labelLarge,
                    color = if (on) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
            }
        }
    }
}

@Composable
fun rangeLabel(range: Range, session: MonitorController.SessionView?): String = when (range) {
    // A session picked from the monitoring record is named by its start.
    Range.SESSION -> if (session == null || session.latest) stringResource(R.string.range_session) else shortDate(session.session.start)
    Range.TODAY -> stringResource(R.string.range_today)
    Range.WEEK -> stringResource(R.string.range_week)
    Range.MONTH -> stringResource(R.string.range_month)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Badges(content: @Composable () -> Unit) {
    FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        content()
    }
}

@Composable
fun kindName(kind: AppKind): String = stringResource(
    when (kind) {
        AppKind.THIRD_PARTY -> R.string.kind_third_party
        AppKind.PREINSTALLED -> R.string.kind_preinstalled
        AppKind.SYSTEM_APP -> R.string.kind_system_app
        AppKind.SYSTEM -> R.string.kind_system
    }
)

@Composable
fun attentionName(id: String): String = stringResource(attentionNameRes(id))

/** The name of an item raised for attention; notifications use it outside Compose. */
fun attentionNameRes(id: String): Int = when (id) {
    AttentionRules.BACKGROUND -> R.string.attention_background
    AttentionRules.SENT_IN_BACKGROUND -> R.string.attention_sent_in_background
    AttentionRules.FREQUENT -> R.string.attention_frequent
    AttentionRules.FREQUENT_LOW -> R.string.attention_frequent_low
    AttentionRules.FREQUENT_DENIED -> R.string.attention_frequent_denied
    else -> R.string.cap_unknown
}

/**
 * Why monitoring is not running, when something went wrong: the connection's own reason when it
 * could not be made (Wireless debugging off, no Wi-Fi), else what failed.
 */
@Composable
fun statusMessage(state: MonitorController.UiState): String? {
    if (state.method == com.libai4hao.mingji.access.AccessMethod.ROOT) {
        rootError(state.root)?.let { return stringResource(it) }
    }
    // Wireless debugging's own reasons say nothing about root or Shizuku.
    val failure = state.pairingFailure?.takeIf { state.method == com.libai4hao.mingji.access.AccessMethod.WIRELESS }
        ?.let { stringResource(it.messageRes()) }
    return when (val p = state.problem) {
        null -> if (state.method == com.libai4hao.mingji.access.AccessMethod.SHIZUKU && (state.shizuku.installed || state.shizuku.running) && !state.running) {
            state.shizuku.unavailable?.startProblem()?.let { problemText(it) }
        } else failure
        Problem.CONNECT -> failure ?: problemText(p)
        else -> problemText(p)
    }
}

@Composable
private fun problemText(problem: Problem): String = stringResource(
    when (problem) {
        Problem.CONNECT -> R.string.error_connect
        Problem.START -> R.string.error_service_start
        Problem.START_COMMAND -> R.string.error_probe_start_command
        Problem.START_NO_REPLY -> R.string.error_probe_start_no_reply
        Problem.STOP -> R.string.error_service_stop
        Problem.STOP_PARTIAL -> R.string.error_service_stop_partial
        Problem.ENDED_UNCONFIRMED -> R.string.error_service_ended_unconfirmed
        Problem.SHIZUKU_CONNECTION -> R.string.error_shizuku_connection
        Problem.SHIZUKU_AUTHORIZATION -> R.string.error_shizuku_authorization
        Problem.SHIZUKU_UNSUPPORTED -> R.string.error_shizuku_unsupported
        Problem.SHIZUKU_SERVICE -> R.string.error_shizuku_service
        Problem.SHIZUKU_SHELL -> R.string.error_shizuku_shell
        Problem.NETWORK_UNAVAILABLE -> R.string.network_adb_unavailable
        Problem.NETWORK_AUTHORIZATION -> R.string.network_adb_authorization_needed
        Problem.NETWORK_IDENTITY -> R.string.network_adb_wrong_identity
        Problem.NETWORK_KEY -> R.string.network_adb_key_unavailable
    }
)

@Composable
fun EmptyCard(text: String) {
    Card {
        Column(Modifier.fillMaxWidth().widthIn(min = 0.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp))
        }
    }
}

/** How an attention item is judged, in plain words. */
@Composable
fun attentionRule(id: String): String? = when (id) {
    AttentionRules.BACKGROUND -> R.string.attention_rule_background
    AttentionRules.SENT_IN_BACKGROUND -> R.string.attention_rule_sent_in_background
    AttentionRules.FREQUENT -> R.string.attention_rule_frequent
    AttentionRules.FREQUENT_LOW -> R.string.attention_rule_frequent_low
    AttentionRules.FREQUENT_DENIED -> R.string.attention_rule_frequent_denied
    else -> null
}?.let { stringResource(it) }
