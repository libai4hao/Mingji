// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.libai4hao.mingji.ui.theme.Ink
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.AppPreferences
import com.libai4hao.mingji.MonitorController.AppState
import com.libai4hao.mingji.MonitorController.ListedApp
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.AppList
import com.libai4hao.mingji.data.AppSort
import com.libai4hao.mingji.data.AppSource
import com.libai4hao.mingji.data.ManageAction
import com.libai4hao.mingji.data.appNameOrder
import com.libai4hao.mingji.ui.icons.MingjiIcons
import com.libai4hao.mingji.ui.theme.AppShapes

/** Groups in their display order. */
internal enum class AppGroup(val label: Int, val source: AppSource?, val tint: Color) {
    STORE(R.string.apps_stat_store, AppSource.STORE, Color(0xFF4F8CF0)),
    SIDELOADED(R.string.apps_stat_sideloaded, AppSource.SIDELOADED, Color(0xFFE5A23B)),
    PREINSTALLED(R.string.apps_stat_preinstalled, AppSource.PREINSTALLED, Color(0xFF3FB28C)),
    COMPONENT(R.string.apps_stat_component, null, Color(0xFF9A9AA4)),
    MODULE(R.string.apps_stat_module, null, Color(0xFF8E79BE)),
    HISTORICAL(R.string.apps_group_historical, null, Color(0xFF9A9AA4));

    companion object {
        val inventoryGroups = entries.filter { it != HISTORICAL }

        fun of(app: ListedApp) = when {
            app.module -> MODULE
            app.state == AppState.HISTORICAL -> HISTORICAL
            app.component -> COMPONENT
            else -> entries.first { it.source == app.source }
        }
    }
}

/**
 * Every app on the phone, system components included, grouped by where it came from. Above the
 * list, in a bar that slides away while scrolling down: the total, filters, search and shortcuts
 * to each group.
 */
@Composable
fun AppsScreen(controller: MonitorController, preferences: AppPreferences, labels: AppLabels,
               onOpenApp: (AppKey) -> Unit, onOpenModule: (String) -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    val sorts by preferences.appSorts.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(AppList.ALL.name) }
    val query = rememberTextFieldState()
    // Read again after every report, which follows each change made here. The phone's own list comes
    // first and at once (the last one shown, before that); the monitor's, which fills in apps some
    // phones hide, follows only when it is due, since it costs a round of shell commands.
    val revision by controller.appListRevision.collectAsStateWithLifecycle()
    val apps by produceState(lastListed, state.summary ?: state.ledger, state.running, revision) {
        suspend fun named(list: List<ListedApp>) = withContext(Dispatchers.IO) {
            list.map { it to (it.backup?.label ?: if (it.uid >= 0) labels.label(AppKey(it.uid, it.pkg)) else it.pkg) }
                .sortedWith(compareBy({ AppGroup.of(it.first).ordinal }, { it.second.lowercase() }))
        }
        value = named(controller.listedApps()).also { lastListed = it }
        if (controller.shellListStale()) {
            value = named(controller.listedApps(fresh = true)).also { lastListed = it }
        }
    }
    // A filter saved by a build that named things differently reads as the default, not as a crash.
    val chosen = AppList.entries.firstOrNull { it.name == filter } ?: AppList.ALL
    val sort = sorts.getValue(chosen)
    val q = query.text.toString().trim()
    // The total describes the detected inventory, including device-wide APEX modules.
    val packageCount = remember(apps) {
        apps?.count { (app, _) ->
            app.module || when (app.state) {
                AppState.ACTIVE, AppState.DISABLED, AppState.SUSPENDED -> true
                else -> false
            }
        }
    }
    val history by produceState(emptyList<Pair<ListedApp, String>>(), q, chosen) {
        value = emptyList()
        if (q.isNotEmpty() && chosen == AppList.ALL) {
            delay(200)
            value = controller.historicalApps(q).map { it to it.pkg }
        }
    }
    val matching = remember(apps, history, chosen, q) {
        val live = apps.orEmpty()
        val known = live.mapNotNull { (app, _) -> app.pkg.takeUnless { app.module } }.toHashSet()
        (live + history.filter { (app, _) -> app.pkg !in known })
            .filter { (app, name) ->
                chosen.includes(app) &&
                    (q.isEmpty() || name.contains(q, ignoreCase = true) || app.pkg.contains(q, ignoreCase = true))
            }
    }
    val groups = remember(matching, chosen, sort) {
        val order = if (sort == AppSort.NAME) appNameOrder else chosen.orderByTime(sort)
        matching.groupBy { AppGroup.of(it.first) }.toSortedMap().mapValues { (_, rows) -> rows.sortedWith(order) }
    }
    val listState = rememberLazyListState()
    val listOrder = "${chosen.name}:${sort.name}"
    var previousListOrder by rememberSaveable { mutableStateOf(listOrder) }
    LaunchedEffect(listOrder) {
        if (previousListOrder != listOrder) {
            listState.requestScrollToItem(0)
            previousListOrder = listOrder
        }
    }
    val scope = rememberCoroutineScope()
    // Where each group's title sits in the list: after a loading or empty notice if there is one,
    // then for every group before it a title, its rows and a gap.
    val header = if (apps == null || matching.isEmpty()) 1 else 0
    val titleIndex = remember(groups, header) {
        var i = header
        groups.mapValues { (_, list) -> i.also { i += list.size + 2 } }
    }
    // The group being read: the last one whose title is at or above the top of the list.
    val current by remember(titleIndex) {
        derivedStateOf { titleIndex.entries.lastOrNull { it.value <= listState.firstVisibleItemIndex }?.key }
    }
    val scrolled by remember { derivedStateOf { listState.canScrollBackward } }

    HidingTopBar(stringResource(R.string.tab_apps), scrolled, trailing = {
        packageCount?.let { count ->
            Text(pluralStringResource(R.plurals.apps_package_total, count, formatCount(count.toLong())),
                style = MaterialTheme.typography.labelLarge, color = Ink.secondary)
        }
    }, extra = {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = PageTopGap, bottom = 4.dp)) {
            Segmented(
                AppList.entries.map { stringResource(it.label) },
                selected = chosen.ordinal,
                onSelect = { filter = AppList.entries[it].name },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            SearchField(query)
            Spacer(Modifier.height(6.dp))
            GroupStats(counts = groups.mapValues { it.value.size }, current = current, onJump = { group ->
                titleIndex[group]?.let { scope.launch { listState.animateScrollToItem(it) } }
            })
        }
    }) { top ->
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = top + PageTopGap, bottom = 32.dp + LocalTabBarInset.current)
    ) {
        if (apps == null) {
            item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else if (matching.isEmpty()) {
            item(key = "empty") {
                EmptyCard(stringResource(when {
                    query.text.isNotBlank() -> R.string.apps_empty_search
                    chosen == AppList.DISABLED -> R.string.apps_empty_disabled
                    chosen == AppList.DELETED -> R.string.apps_empty_deleted
                    else -> R.string.apps_empty_search
                }))
            }
        }
        // One card per group, each a few hundred rows at most; rows are items so long lists stay light.
        groups.forEach { (group, list) ->
            item(key = "title-$group") {
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    GroupTitle(stringResource(group.label) + " · " + formatCount(list.size.toLong()))
                }
            }
            list.forEachIndexed { index, (app, name) ->
                item(key = "${if (app.module) "apex" else "app"}-${app.pkg}") {
                    val timeText = if (sort == AppSort.NAME) null else chosen.timeOf(app)?.let { shortDateTime(it) }
                    AppListRow(controller, labels, app, name, first = index == 0, last = index == list.lastIndex,
                        timeText = timeText,
                        onClick = { if (app.module) onOpenModule(app.pkg) else onOpenApp(AppKey(app.uid, app.pkg)) }) {
                        Chevron()
                    }
                }
            }
            item(key = "gap-$group") { Spacer(Modifier.height(16.dp)) }
        }
    }
    FastScroller(listState, modifier = Modifier.align(Alignment.TopEnd)
        .padding(top = top + PageTopGap, bottom = 16.dp + LocalTabBarInset.current)) { i ->
        val section = titleIndex.entries.lastOrNull { it.value <= i } ?: return@FastScroller null
        val group = stringResource(section.key.label)
        val detail = groups.getValue(section.key).getOrNull(i - section.value - 1)?.let { (app, name) ->
            if (sort == AppSort.NAME) name.firstOrNull()?.uppercase() else chosen.timeOf(app)?.let { shortDate(it) }
        }
        if (detail == null) group else "$group · $detail"
    }
    }
    }
}

@Composable
fun SystemModuleScreen(controller: MonitorController, labels: AppLabels, pkg: String, onBack: () -> Unit, onOpenApp: (AppKey) -> Unit) {
    val info by produceState<Pair<com.libai4hao.mingji.data.SystemModule, List<AppKey>>?>(null, pkg) {
        value = controller.systemModule(pkg)
    }
    SubScreen(stringResource(R.string.apps_apex_title), onBack) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp)) {
            item {
                Card {
                    ListRow(stringResource(R.string.key_package), subtitle = pkg, leading = { IconTile(MingjiIcons.Cpu) })
                    info?.first?.version?.let {
                        InsetDivider()
                        ListRow(stringResource(R.string.apps_apex_version), subtitle = it.toString())
                    }
                    info?.first?.path?.let {
                        InsetDivider()
                        ListRow(stringResource(R.string.apps_apex_path), subtitle = it)
                    }
                }
            }
            val apps = info?.second.orEmpty()
            if (apps.isNotEmpty()) {
                item { GroupTitle(stringResource(R.string.apps_apex_packages), Modifier.padding(top = 20.dp)) }
                apps.forEachIndexed { index, key ->
                    item(key = key.pkg) {
                        CardSlice(index == 0, index == apps.lastIndex) {
                            if (index > 0) InsetDivider()
                            val name = if (key.uid >= 0) labels.label(key) else key.pkg.orEmpty()
                            ListRow(name, subtitle = key.pkg?.takeUnless { it == name },
                                leading = { AppIcon(labels, key.pkg, LEADING_SIZE) },
                                onClick = { onOpenApp(key) }) { Chevron() }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Shortcuts to the groups in the list. The group in view is shaded and empty groups are disabled.
 */
@Composable
private fun GroupStats(counts: Map<AppGroup, Int>, current: AppGroup?, onJump: (AppGroup) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, AppShapes.Card).padding(4.dp)) {
        val perRow = if (maxWidth < 300.dp || LocalDensity.current.fontScale > 1.25f) 3 else 5
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            AppGroup.inventoryGroups.chunked(perRow).forEach { groups ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    groups.forEachIndexed { index, group ->
                        if (index > 0) Box(
                            Modifier.padding(vertical = 14.dp).width(0.5.dp).fillMaxHeight()
                                .background(MaterialTheme.colorScheme.outlineVariant)
                        )
                        val count = counts[group] ?: 0
                        val enabled = count > 0
                        val fill by animateColorAsState(
                            if (group == current && enabled) Ink.fill else Color.Transparent,
                            label = "groupHere"
                        )
                        Column(
                            Modifier.weight(1f).heightIn(min = 48.dp).clip(AppShapes.Control)
                                .background(fill).clickable(enabled = enabled) { onJump(group) }.padding(3.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(formatCount(count.toLong()), color = if (enabled) Ink.primary else Ink.tertiary,
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 12.sp, lineHeight = 16.sp,
                                    fontFeatureSettings = "tnum"))
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                Box(Modifier.size(5.dp).clip(CircleShape)
                                    .background(group.tint.copy(alpha = if (enabled) 1f else 0.35f)))
                                Text(stringResource(group.label), color = if (enabled) Ink.secondary else Ink.tertiary,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                                    textAlign = TextAlign.Center, maxLines = 2)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** What a group of apps is called by where its apps came from. */
@Composable
fun sourceName(source: AppSource): String = stringResource(when (source) {
    AppSource.STORE -> R.string.source_store
    AppSource.SIDELOADED -> R.string.source_sideloaded
    AppSource.PREINSTALLED -> R.string.source_preinstalled
})

/** The list last shown, with names, so coming back to the tab shows it at once while it is read again. */
private var lastListed: List<Pair<ListedApp, String>>? = null

@Composable
private fun stateText(app: ListedApp): String? = when (app.state) {
    AppState.ACTIVE -> if (app.lapsed) stringResource(R.string.state_lapsed) else null
    AppState.DISABLED -> stringResource(R.string.state_disabled)
    AppState.SUSPENDED -> stringResource(R.string.state_suspended)
    AppState.DELETED -> stringResource(R.string.state_deleted)
    AppState.HISTORICAL, null -> null
}

/**
 * A rounded search field with its symbol: the card colour inside a hairline, so it stands off the page
 * in both themes (a bare grey wash all but vanishes on a black page).
 */
@Composable
internal fun SearchField(state: TextFieldState) {
    val dark = com.libai4hao.mingji.ui.theme.LocalAppIsDark.current
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val surfaceInteraction = remember { MutableInteractionSource() }
    Surface(
        shape = AppShapes.Control,
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            if (dark) 0.75.dp else 0.5.dp,
            MaterialTheme.colorScheme.onSurface.copy(alpha = if (dark) 0.22f else 0.12f)
        ),
        modifier = Modifier.fillMaxWidth().clickable(surfaceInteraction, indication = null) {
            focus.requestFocus()
            keyboard?.show()
        }
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(MingjiIcons.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (state.text.isEmpty()) {
                    Text(stringResource(R.string.apps_search), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BasicTextField(
                    state = state,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus)
                )
            }
            if (state.text.isNotEmpty()) {
                Icon(MingjiIcons.Close, stringResource(R.string.action_cancel), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp).clickable { state.clearText() })
            }
        }
    }
}

@Composable
internal fun AppListRow(
    controller: MonitorController,
    labels: AppLabels,
    app: ListedApp,
    name: String,
    first: Boolean,
    last: Boolean,
    timeText: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit
) {
    CardSlice(first, last) {
        if (!first) InsetDivider()
        val badge = when (app.state) {
            AppState.DISABLED -> MingjiIcons.Snowflake
            AppState.DELETED -> MingjiIcons.Trash
            else -> null
        }
        ListRow(
            title = name,
            subtitle = listOfNotNull(
                stateText(app),
                timeText,
                app.backup?.let { stringResource(R.string.backup_size, formatBytes(it.bytes)) },
                app.pkg.takeIf { it != name }
            ).joinToString(" · ").ifEmpty { null },
            leading = {
                if (badge != null) {
                    AppIconWithBadge(controller, labels, app.pkg, LEADING_SIZE, badge, fromBackup = app.backup != null)
                } else if (app.module) IconTile(MingjiIcons.Cpu)
                else AppIcon(labels, app.pkg, LEADING_SIZE)
            },
            onClick = onClick,
            titleColor = if (badge != null) Ink.secondary else MaterialTheme.colorScheme.onSurface,
            trailing = trailing
        )
    }
}

/** One row of a card built from list items, so a long card scrolls lazily; [first] and [last] round its ends. */
@Composable
internal fun CardSlice(first: Boolean, last: Boolean, content: @Composable () -> Unit) {
    val r = AppShapes.CardRadius
    Surface(
        shape = RoundedCornerShape(topStart = if (first) r else 0.dp, topEnd = if (first) r else 0.dp,
            bottomStart = if (last) r else 0.dp, bottomEnd = if (last) r else 0.dp),
        color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(top = if (first) 4.dp else 0.dp, bottom = if (last) 4.dp else 0.dp)) { content() }
    }
}

/** What a button that carries out [action] says. */
fun actionLabel(action: ManageAction): Int = when (action) {
    ManageAction.DISABLE -> R.string.manage_action_disable
    ManageAction.ENABLE -> R.string.manage_action_enable
    ManageAction.UNSUSPEND -> R.string.manage_action_unsuspend
    ManageAction.UNINSTALL -> R.string.manage_action_uninstall
    ManageAction.REMOVE -> R.string.manage_action_remove
    ManageAction.REMOVE_SYSTEM -> R.string.manage_action_remove_system
    ManageAction.RESTORE, ManageAction.REINSTALL -> R.string.manage_action_restore
}
