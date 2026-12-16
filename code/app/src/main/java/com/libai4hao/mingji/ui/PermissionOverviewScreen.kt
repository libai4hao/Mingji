// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.PermissionGroups
import com.libai4hao.mingji.data.PermissionOverview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Every app's permissions, by group, read once across all installed apps. The page changes nothing:
 * opening an app leads to its own access page, where the rules this app already manages are shown.
 */
@Composable
internal fun PermissionOverviewScreen(
    controller: MonitorController, labels: AppLabels, onOpenAccess: (AppKey) -> Unit, onBack: () -> Unit
) {
    val context = LocalContext.current
    val groups = remember(context) { PermissionGroups.read(context) }
    val wanted = remember(groups) { PermissionGroups.wanted(groups) }
    val monitor by controller.state.collectAsStateWithLifecycle()
    var answer by remember { mutableStateOf<JSONObject?>(null) }
    var pending by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(monitor.running, attempt) {
        pending = true
        // Asking again may start a monitor that is not running; the first read does not.
        answer = controller.permissionOverview(wanted, start = attempt > 0)
        pending = false
    }
    val apps = remember(answer) { PermissionOverview.parse(answer) }
    var onlyInstalled by rememberSaveable { mutableStateOf(false) }
    // The phone's own services declare most of these permissions; leaving them out shows the apps a
    // person chose to install.
    val shown = remember(apps, onlyInstalled) { if (onlyInstalled) apps.filter { !it.system } else apps }
    val names by produceState(emptyMap<AppKey, String>(), apps, labels) {
        value = withContext(Dispatchers.IO) { apps.associate { it.key to labels.label(it.key) } }
    }
    val lock = answer?.optString("lock").takeIf { answer?.has("apps") != true }.orEmpty()
    SubScreen(stringResource(R.string.permission_overview_title), onBack) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp)
        ) {
            item(key = "intro") { GroupFooter(stringResource(R.string.permission_overview_intro)) }
            when {
                pending -> item(key = "reading") { GroupFooter(stringResource(R.string.permission_overview_reading)) }
                lock == "monitor" -> item(key = "monitor") {
                    Feedback(stringResource(R.string.permission_overview_needs_monitor)) { attempt++ }
                }
                lock.isNotEmpty() -> item(key = "unknown") {
                    Feedback(stringResource(if (lock == "timeout") R.string.permission_overview_timeout
                        else R.string.access_unknown)) { attempt++ }
                }
                apps.isEmpty() -> item(key = "empty") {
                    EmptyCard(stringResource(R.string.permission_overview_empty))
                }
                else -> {
                    item(key = "filter") {
                        Segmented(
                            listOf(stringResource(R.string.permission_overview_all),
                                stringResource(R.string.permission_overview_installed)),
                            selected = if (onlyInstalled) 1 else 0,
                            onSelect = { onlyInstalled = it == 1 },
                            modifier = Modifier.fillMaxWidth(1f)
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                    if (answer?.optBoolean("truncated") == true) item(key = "truncated") {
                        GroupFooter(stringResource(R.string.permission_overview_truncated), warning = true)
                    }
                    groups.forEach { group ->
                        val rows = PermissionOverview.section(shown, group)
                        if (rows.isEmpty()) return@forEach
                        item(key = "group:${group.key}") {
                            GroupTitle(permissionGroupLabel(context, group.key), Modifier.padding(top = 16.dp),
                                trailing = { TrailingValue(stringResource(R.string.permission_overview_group_count, rows.size)) })
                        }
                        // An app that declares permissions of several groups appears in each, so the
                        // key has to carry the group and the user as well: repeated keys crash the list.
                        itemsIndexed(rows, key = { _, app -> "app:${group.key}:${app.key.uid}:${app.key.pkg}" }) { index, app ->
                            val (declared, granted) = PermissionOverview.counts(app, group)
                            CardSlice(first = index == 0, last = index == rows.lastIndex) {
                                if (index > 0) InsetDivider()
                                ListRow(
                                    names[app.key] ?: app.key.pkg.orEmpty(),
                                    subtitle = stringResource(R.string.permission_overview_granted, granted, declared),
                                    leading = { AppIcon(labels, app.key.pkg, LEADING_SIZE) },
                                    onClick = { onOpenAccess(app.key) }
                                ) { Chevron() }
                            }
                        }
                    }
                    item(key = "group-note") { GroupFooter(stringResource(R.string.permission_overview_groups_note)) }
                }
            }
        }
    }
}
