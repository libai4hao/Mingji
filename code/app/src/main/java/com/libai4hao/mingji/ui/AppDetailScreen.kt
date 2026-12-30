// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.MonitorController.Range
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppDetail
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.AppSource
import com.libai4hao.mingji.data.Destination
import com.libai4hao.mingji.data.Evidence
import com.libai4hao.mingji.data.LogEntry
import com.libai4hao.mingji.data.Management
import com.libai4hao.mingji.data.Refusal
import com.libai4hao.mingji.data.Report
import com.libai4hao.mingji.ui.icons.MingjiIcons
import com.libai4hao.mingji.ui.theme.StatusWarning

/**
 * One app's report over the chosen range, after the App Privacy Report: a chart of how often, what it
 * did with each kind of data, the addresses it talked to, then its behaviors on a time axis.
 */
@Composable
fun AppDetailScreen(
    controller: MonitorController,
    labels: AppLabels,
    key: AppKey,
    onBack: () -> Unit,
    onOpenLog: (LogEntry) -> Unit,
    onOpenAppManagement: () -> Unit,
    onOpenAccess: (AccessKind) -> Unit,
    onOpenProfile: () -> Unit = {},
    onOpenBackground: () -> Unit = {},
    onOpenRestrictions: () -> Unit = {},
    onOpenExport: () -> Unit = {}
) {
    val state by controller.state.collectAsStateWithLifecycle()
    // Reload when the range changes or a sync rebuilt the report.
    val detail by produceState<AppDetail?>(null, key, state.range, state.ledger) {
        value = controller.detail(key)
    }
    val summary = (state.summary ?: state.ledger)?.apps?.firstOrNull { it.key == key }
    // Cards and the chart read the hourly summary; the record list below comes from controller.detail.
    val ledger = state.summary ?: state.ledger
    val chartEntries = ledger?.let { l -> l.summaryEntries.ifEmpty { l.timeline } }.orEmpty()
    var manageRevision by remember(key.pkg) { mutableStateOf(0) }
    val managed by produceState<MonitorController.Managed?>(null, key.pkg, ledger, manageRevision,
        state.allowRemovePreinstalled) {
        value = key.pkg?.let { controller.managed(it) }
    }
    val name = managed?.backup?.takeIf { managed?.facts == null }?.label
        ?: key.pkg?.takeIf { key.uid < 0 } ?: labels.label(key)
    val changes by produceState<List<com.libai4hao.mingji.data.AfterAction.Effect>>(emptyList(), key, ledger, manageRevision) {
        value = controller.effects(key)
    }
    val updates by produceState<List<MonitorController.AppUpdate>>(emptyList(), key, ledger, manageRevision) {
        value = controller.updateChanges(key)
    }
    val attentionItems = ledger?.let { l ->
        l.attention.filter { key in it.apps }.map { it.id to true } + l.expected.filter { key in it.apps }.map { it.id to false }
    }.orEmpty()
    var askingAttention by remember(key) { mutableStateOf<Pair<String, Boolean>?>(null) }
    val routine = detail?.routine ?: false
    var category by rememberSaveable(key) { mutableStateOf<String?>(null) }
    var allDestinations by rememberSaveable(key) { mutableStateOf(false) }
    val list = rememberLazyListState()
    // Worked out away from the main thread: a month of records takes a moment.
    val activity by produceState<com.libai4hao.mingji.data.Activity?>(null, ledger, chartEntries, state.spans, key, category) {
        value = ledger?.let { l ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                com.libai4hao.mingji.data.Activity.of(chartEntries.filter { it.key == key }, l.attention, l.apps,
                    state.window.first, state.window.second, state.spans, l.systemSlots.filter { it.key == key }, category,
                    routineKinds = l.routineKinds)
            }
        }
    }
    val live = state.running && (state.shownRange != Range.SESSION || state.sessionOpen)
    var picked by remember(key, state.shownRange, category, state.window.first, activity?.buckets?.stepMs) { mutableStateOf<Int?>(null) }

    val toggled = rememberToggledDays(key, state.range, category)
    val selectedCategory = category
    val timeline = detail?.let { current ->
        rememberTimeline(controller, current.timelineSource, Triple(key, state.shownRange, selectedCategory), list) {
            selectedCategory == null || categoryOf(it) == selectedCategory
        }
    }
    val days = rememberTimelineDays(timeline?.days.orEmpty(), toggled.value)

    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        state = list,
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp)
    ) {
        item {
            IconButton(onClick = onBack) {
                Icon(MingjiIcons.ArrowBack, contentDescription = stringResource(R.string.action_back),
                    tint = MaterialTheme.colorScheme.onBackground)
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                val facts = managed?.facts
                val fromBackup = facts == null && managed?.backup != null
                val deleted = facts?.installed == false || fromBackup
                val frozen = facts?.let { it.installed && it.disabled && !it.suspendedByShell } == true
                val badge = when {
                    deleted -> MingjiIcons.Trash
                    frozen -> MingjiIcons.Snowflake
                    else -> null
                }
                if (badge != null && key.pkg != null) {
                    AppIconWithBadge(controller, labels, key.pkg, 44, badge, fromBackup = fromBackup)
                } else AppIcon(labels, key.pkg, 44)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                        color = if (badge != null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val pkg = key.pkg
                    Text(listOfNotNull(summary?.let { kindName(it.kind) }, pkg ?: "UID ${key.uid}").joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = if (pkg != null) Modifier.copyOnClick(pkg) else Modifier)
                    // Where it came from: the store by name, installed directly, or part of the phone.
                    facts?.let { f ->
                        val source = when (Management.source(f)) {
                            AppSource.STORE -> stringResource(R.string.source_from,
                                labels.label(com.libai4hao.mingji.data.AppKey(0, f.installer)))
                            AppSource.SIDELOADED -> stringResource(R.string.source_detail_sideloaded)
                            AppSource.PREINSTALLED -> stringResource(R.string.source_detail_preinstalled)
                        }
                        Text(source, style = MaterialTheme.typography.labelMedium, color = com.libai4hao.mingji.ui.theme.Ink.tertiary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        }
        if (updates.isNotEmpty()) item(key = "updates") { UpdateBlock(updates) }
        // What may be done to the app comes first, right under its name.
        managed?.let { m ->
            item(key = "manage") {
                ManageBar(controller, m, name,
                    onChanged = { manageRevision++ }, onDiscarded = onBack, onOpenAppManagement = onOpenAppManagement)
            }
        }
        if (key.pkg != null && key.uid >= 0 && Management.isPackageName(key.pkg) &&
            managed?.refusal?.reason != Refusal.Reason.SELF &&
            managed?.facts?.let { it.installed && it.hasCode == true } == true) {
            item(key = "access") {
                Spacer(Modifier.height(16.dp))
                Card {
                    ListRow(stringResource(R.string.profile_title), leading = { IconTile(MingjiIcons.Info) },
                        onClick = onOpenProfile) { Chevron() }
                    InsetDivider()
                    ListRow(stringResource(R.string.access_permissions), leading = { IconTile(MingjiIcons.Lock) },
                        onClick = { onOpenAccess(AccessKind.PERMISSIONS) }) { Chevron() }
                    InsetDivider()
                    ListRow(stringResource(R.string.access_network), leading = { IconTile(MingjiIcons.Network) },
                        onClick = { onOpenAccess(AccessKind.NETWORK) }) { Chevron() }
                    InsetDivider()
                    ListRow(stringResource(R.string.background_title), leading = { IconTile(MingjiIcons.Snowflake) },
                        onClick = onOpenBackground) { Chevron() }
                    InsetDivider()
                    ListRow(stringResource(R.string.restrictions_title), leading = { IconTile(MingjiIcons.Ban) },
                        onClick = onOpenRestrictions) { Chevron() }
                    InsetDivider()
                    ListRow(stringResource(R.string.export_app), leading = { IconTile(MingjiIcons.FileText) },
                        onClick = onOpenExport) { Chevron() }
                }
            }
        }
        if (attentionItems.isNotEmpty()) item(key = "attention") {
            GroupTitle(stringResource(R.string.app_attention_section), Modifier.padding(top = 24.dp))
            Card {
                attentionItems.forEachIndexed { index, (id, raised) ->
                    if (index > 0) InsetDivider(start = 16.dp)
                    ListRow(title = attentionName(id), subtitle = if (raised) null else stringResource(R.string.expect_done),
                        onClick = { askingAttention = id to raised }) {
                        TextButton(onClick = { askingAttention = id to raised }) {
                            Text(stringResource(if (raised) R.string.expect_mark else R.string.expect_unmark))
                        }
                    }
                }
            }
            askingAttention?.let { (id, raised) ->
                ExpectationDialog(controller, key, id, raised) { askingAttention = null }
            }
        }
        if (changes.isNotEmpty()) item(key = "effects") { EffectBlock(changes) }
        item {
            Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
                Segmented(
                    Range.entries.map { rangeLabel(it, state.session) },
                    selected = state.range.ordinal,
                    onSelect = { controller.setRange(Range.entries[it]) },
                    modifier = Modifier.fillMaxWidth()
                )
                RangeSwitchProgress(state.switching, Modifier.padding(top = 4.dp))
            }
        }

        // Behaviors: a curve of how often (of the chosen kind, when one is chosen), then one row per kind.
        val summaries = detail?.summaries.orEmpty()
        if (summaries.isNotEmpty()) {
            item { GroupTitle(stringResource(R.string.section_did), Modifier.padding(top = 24.dp)) }
            item {
                Card {
                    activity?.let {
                        ActivityCard(it, state.shownRange, live, picked, { picked = it })
                        InsetDivider(start = 16.dp)
                    }
                    summaries.forEachIndexed { index, s ->
                        if (index > 0) InsetDivider(start = 16.dp)
                        SummaryRow(s, groupIcon(detail?.groupOf?.get(s.category)?.let { detail?.groupIcons?.get(it) }.orEmpty()),
                            routine, selected = category == s.category) {
                            category = if (category == s.category) null else s.category
                        }
                    }
                }
            }
        }

        // What Android itself counted, per kind of data: also days before monitoring and parts it can't watch.
        val systemCounts = detail?.systemCounts.orEmpty()
        if (systemCounts.isNotEmpty()) {
            item {
                GroupTitle(stringResource(R.string.section_system_counts), Modifier.padding(top = 24.dp)) {
                    EvidenceBadge(Evidence.PARTIAL)
                }
            }
            item {
                Card {
                    systemCounts.forEachIndexed { index, c ->
                        if (index > 0) InsetDivider(start = 16.dp)
                        val counts = if (c.rejected > 0) stringResource(R.string.system_counts_row_refused,
                            formatCount(c.fg), formatCount(c.bg), formatCount(c.rejected))
                        else stringResource(R.string.system_counts_row, formatCount(c.fg), formatCount(c.bg))
                        val title = if (c.vendor) stringResource(R.string.vendor_op, c.category.removePrefix("vendor:"))
                            else categoryName(c.category)
                        ListRow(title, subtitle = counts,
                            subtitleColor = if (c.bg > 0 && !routine) StatusWarning else MaterialTheme.colorScheme.onSurfaceVariant,
                            leading = { IconTile(if (c.vendor) MingjiIcons.Info
                                else groupIcon(detail?.groupOf?.get(c.category)?.let { detail?.groupIcons?.get(it) }.orEmpty())) })
                    }
                }
            }
            item {
                Text(stringResource(R.string.system_counts_note), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
            }
        }

        // Network activity, one list: where it connected, latest first, each with how often its domain was
        // looked up; then the domains it only looked up. Apart from what it read.
        val destinations = detail?.destinations.orEmpty()
        val lookedUpOnly = detail?.lookedUpOnly.orEmpty()
        val traffic = detail?.traffic
        val hasTraffic = traffic != null && traffic.total > 0
        if (destinations.isNotEmpty() || lookedUpOnly.isNotEmpty() || hasTraffic) {
            item {
                GroupTitle(stringResource(R.string.section_network_activity), Modifier.padding(top = 24.dp)) {
                    EvidenceBadge(Evidence.INFERRED)
                }
            }
            item {
                Card {
                    if (hasTraffic) {
                        ListRow(stringResource(R.string.net_totals, formatBytes(traffic.tx), formatBytes(traffic.rx)),
                            leading = { IconTile(MingjiIcons.Network) })
                    }
                    val total = destinations.size + lookedUpOnly.size
                    val budget = if (allDestinations) total else DESTINATIONS_SHOWN
                    val shownDestinations = destinations.take(budget)
                    val shownLookups = lookedUpOnly.take((budget - shownDestinations.size).coerceAtLeast(0))
                    shownDestinations.forEachIndexed { index, d ->
                        if (index > 0 || hasTraffic) InsetDivider(start = 16.dp)
                        DestinationRow(d) { onOpenLog(LogEntry(key, d.latest)) }
                    }
                    shownLookups.forEachIndexed { index, d ->
                        if (index > 0 || shownDestinations.isNotEmpty() || hasTraffic) InsetDivider(start = 16.dp)
                        DomainRow(d)
                    }
                    if (!allDestinations && total > DESTINATIONS_SHOWN) {
                        InsetDivider(start = 16.dp)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
                            ActionText(stringResource(R.string.show_all_destinations, formatCount(total.toLong()))) {
                                allDestinations = true
                            }
                        }
                    }
                }
            }
            item {
                Text(stringResource(R.string.network_limits_note), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
            }
            // Network records carry only the uid; say so when several components share it.
            val shared = detail?.sharedUid.orEmpty()
            if (shared.isNotEmpty()) item {
                Text(stringResource(R.string.shared_uid_note, formatCount(shared.size.toLong()), key.uid.toString(),
                    shared.joinToString(stringResource(R.string.list_separator))),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
            }
        }

        item {
            GroupTitle(stringResource(R.string.section_timeline), Modifier.padding(top = 24.dp)) {
                category?.let { c ->
                    ActionText(categoryName(c) + " ✕", color = MaterialTheme.colorScheme.onSurface) { category = null }
                }
            }
        }
        if (detail != null && timeline?.days?.isEmpty() == true) {
            item { EmptyCard(stringResource(R.string.timeline_empty)) }
        }
        val groupOf = detail?.groupOf.orEmpty()
        val groupIcons = detail?.groupIcons.orEmpty()
        timelineItems(days, timeline?.records, "app-$category", toggled::toggle) { item, first, last ->
            LogRow(item, routine, recordIcon(item, groupOf, groupIcons), app = null, first = first, last = last,
                onClick = {
                    list.requestScrollToItem(0)
                    onOpenLog(LogEntry(key, item))
                })
        }
    }
    TimelineScrubber(list, days, Modifier.align(Alignment.CenterEnd).windowInsetsPadding(WindowInsets.safeDrawing)
        .padding(vertical = 24.dp))
    }
}

/** An address: time first, then where, how often and how much when the platform counts it. */
@Composable
private fun DestinationRow(d: Destination, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top
    ) {
        TimeColumn(d.last)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(destinationLabel(d.label), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val parts = buildList {
                // Counts first; the address and ports are on the record's page.
                add(pluralStringResource(R.plurals.dest_conversations, d.conversations, formatCount(d.conversations.toLong())))
                if (d.lookups > 0) add(pluralStringResource(R.plurals.domain_lookups, d.lookups, formatCount(d.lookups.toLong())))
                d.sent?.takeIf { it > 0 }?.let { add(stringResource(R.string.uploaded, formatBytes(it))) }
            }
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp))
        }
        Chevron()
    }
}

/** A domain the app only looked up, no connection to it seen: when last, how often, whether it was found. */
@Composable
private fun DomainRow(d: com.libai4hao.mingji.data.DomainSummary) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
        TimeColumn(d.last)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(d.domain, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val parts = buildList {
                add(stringResource(R.string.domain_lookup_only))
                add(pluralStringResource(R.plurals.domain_lookups, d.lookups, formatCount(d.lookups.toLong())))
                if (!d.found) add(stringResource(R.string.domain_not_found))
            }
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** Addresses listed before the rest are asked for. */
private const val DESTINATIONS_SHOWN = 8
