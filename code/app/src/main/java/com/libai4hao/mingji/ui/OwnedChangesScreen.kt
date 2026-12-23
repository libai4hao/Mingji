// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.OwnedChange
import com.libai4hao.mingji.data.OwnedChanges
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * What Mingji changed and the system still reports as in effect, one row per change, each undoable here.
 * Only changes the monitor read back are listed: alike the pages that made them, it never guesses.
 */
@Composable
internal fun OwnedChangesScreen(controller: MonitorController, labels: AppLabels, onBack: () -> Unit) {
    var answer by remember { mutableStateOf<JSONObject?>(null) }
    var pending by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var effects by remember { mutableStateOf<List<com.libai4hao.mingji.data.AfterAction.Effect>>(emptyList()) }
    val monitor by controller.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(monitor.running, attempt) {
        pending = true
        answer = controller.ownedChanges()
        pending = false
        effects = controller.effects()
    }
    val changes = remember(answer) { OwnedChanges.parse(answer) }
    val names by produceState(emptyMap<AppKey, String>(), changes, labels) {
        value = withContext(Dispatchers.IO) { changes.associate { it.key to labels.label(it.key) } }
    }
    val lock = answer?.optString("lock").takeIf { answer?.has("changes") != true }.orEmpty()
    SubScreen(stringResource(R.string.owned_changes_title), onBack) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp)
        ) {
            item(key = "intro") { GroupFooter(stringResource(R.string.owned_changes_intro)) }
            when {
                pending -> item(key = "reading") { GroupFooter(stringResource(R.string.owned_changes_reading)) }
                lock == "monitor" -> item(key = "monitor") {
                    Feedback(stringResource(R.string.owned_changes_needs_monitor)) { attempt++ }
                }
                lock.isNotEmpty() -> item(key = "unknown") {
                    Feedback(stringResource(if (lock == "timeout") R.string.owned_changes_timeout
                        else R.string.access_unknown)) { attempt++ }
                }
                changes.isEmpty() -> item(key = "empty") {
                    EmptyCard(stringResource(R.string.owned_changes_empty))
                }
                else -> {
                    if (failure) item(key = "failed") {
                        GroupFooter(stringResource(R.string.owned_changes_failed), warning = true)
                    }
                    changes.forEach { change ->
                        item(key = "app:${change.key.uid}:${change.key.pkg}") {
                            GroupTitle(names[change.key] ?: change.key.pkg.orEmpty(),
                                Modifier.padding(top = 16.dp))
                        }
                        val rows = undoRows(change)
                        itemsIndexed(rows, key = { _, row -> "undo:${change.key.pkg}:${row.id}" }) { index, row ->
                            CardSlice(first = index == 0, last = index == rows.lastIndex) {
                                if (index > 0) InsetDivider(start = 16.dp)
                                ListRow(
                                    stringResource(row.label),
                                    subtitle = row.name.takeIf { it.isNotEmpty() },
                                    trailing = {
                                        TextButton(
                                            enabled = !busy,
                                            onClick = {
                                                busy = true
                                                scope.launch {
                                                    // Every undo is one appAccess call: it verifies the state afterwards.
                                                    failure = controller.appAccess(change.key, row.undo.action, row.undo.name) == null
                                                    busy = false
                                                    attempt++
                                                }
                                            }
                                        ) { Text(stringResource(R.string.owned_changes_restore)) }
                                    }
                                )
                            }
                        }
                        val mine = effects.filter { it.key == change.key }
                        if (mine.isNotEmpty()) item(key = "effects:${change.key.pkg}:${change.key.uid}") {
                            EffectBlock(mine)
                        }
                    }
                    item(key = "note") { GroupFooter(stringResource(R.string.owned_changes_note)) }
                }
            }
        }
    }
}

private val UndoRow.id: String get() = "${undo.action}:$name"

private data class UndoRow(val label: Int, val name: String, val undo: OwnedChange.Undo)

/** The changes of one app as the rows the page shows, in the order the monitor listed them. */
private fun undoRows(change: OwnedChange): List<UndoRow> =
    change.permissions.map { UndoRow(R.string.owned_changes_permission, it.substringAfterLast('.'), OwnedChange.Undo("allow", it)) } +
        change.ops.map { UndoRow(R.string.owned_changes_op, it, OwnedChange.Undo("opAllow", it)) } +
        (if (change.bucket) listOf(UndoRow(R.string.owned_changes_bucket, "", OwnedChange.Undo("bucketRestore"))) else emptyList()) +
        (if (change.battery) listOf(UndoRow(R.string.owned_changes_battery, "", OwnedChange.Undo("batteryRestore"))) else emptyList())
