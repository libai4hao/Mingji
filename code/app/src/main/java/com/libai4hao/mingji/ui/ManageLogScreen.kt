// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.MonitorController.ManageStatus
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.ManageAction
import com.libai4hao.mingji.data.Management
import com.libai4hao.mingji.ui.theme.StatusWarning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How many management actions are read at a time. */
private const val MANAGEMENT_LOG_PAGE_SIZE = 50

/**
 * Every management action confirmed here, newest first: what was done, how it ended, who ran it,
 * how far it reached and what the phone answered. Failures and attempts that never ran are kept too;
 * the records do not expire with the monitoring window. Pages are read 50 rows at a time.
 */
@Composable
internal fun ManageLogScreen(controller: MonitorController, labels: AppLabels, onBack: () -> Unit) {
    var entries by remember { mutableStateOf<List<MingjiStore.UserAction>?>(null) }
    var loadingMore by remember { mutableStateOf(false) }
    var exhausted by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    suspend fun loadNext() {
        if (loadingMore || exhausted) return
        loadingMore = true
        try {
            val page = controller.managementLogPage(MANAGEMENT_LOG_PAGE_SIZE, entries?.size ?: 0)
            entries = (entries ?: emptyList()) + page
            exhausted = page.size < MANAGEMENT_LOG_PAGE_SIZE
        } finally {
            loadingMore = false
        }
    }
    LaunchedEffect(Unit) { loadNext() }
    val rows = entries.orEmpty()
    val names by produceState(emptyMap<AppKey, String>(), rows, labels) {
        value = withContext(Dispatchers.IO) {
            rows.map { AppKey(it.uid, it.pkg) }.distinct().associateWith { key ->
                runCatching { labels.label(key) }.getOrNull().orEmpty().ifEmpty { key.pkg.orEmpty() }
            }
        }
    }
    SubScreen(stringResource(R.string.manage_log_title), onBack) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp)
        ) {
            item(key = "intro") { GroupFooter(stringResource(R.string.manage_log_intro)) }
            when {
                entries == null -> item(key = "reading") { GroupFooter(stringResource(R.string.manage_log_reading)) }
                rows.isEmpty() -> item(key = "empty") { EmptyCard(stringResource(R.string.manage_log_empty)) }
                else -> {
                    itemsIndexed(rows, key = { index, row -> "${row.t}:$index" }) { index, row ->
                        val key = AppKey(row.uid, row.pkg)
                        val name = names[key] ?: row.pkg
                        val action = ManageAction.of(row.action)
                        val requested = row.requested?.let { ManageAction.of(it) } ?: action
                        val actionName = requested?.let { stringResource(actionLabel(it)) } ?: row.action
                        CardSlice(first = index == 0, last = index == rows.lastIndex) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                                Row(verticalAlignment = Alignment.Top) {
                                    Column(Modifier.weight(1f)) {
                                        Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${shortDateTime(row.t)} · $actionName", style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                                    }
                                    Text(statusLabel(row.result, row.ok), style = MaterialTheme.typography.labelMedium,
                                        color = if (row.ok) MaterialTheme.colorScheme.onSurfaceVariant else StatusWarning,
                                        modifier = Modifier.padding(start = 8.dp, top = 2.dp))
                                }
                                val meta = buildList {
                                    row.scope?.let { add(stringResource(if (it == Management.SCOPE_PHONE) R.string.manage_log_scope_phone
                                        else R.string.manage_log_scope_user)) }
                                    row.identity?.let { add(stringResource(if (it == Management.IDENTITY_ROOT) R.string.manage_identity_root
                                        else R.string.manage_identity_shell)) }
                                    if (row.requested != null && row.requested != row.action) {
                                        action?.let { add(stringResource(R.string.manage_log_effective, stringResource(actionLabel(it)))) }
                                    }
                                    val dataAction = requested?.takeIf { action ->
                                        action == ManageAction.UNINSTALL || action == ManageAction.REMOVE ||
                                            action == ManageAction.REMOVE_SYSTEM
                                    }
                                    if (dataAction != null) {
                                        // Derive the label from the action too, so rows written before the
                                        // keep_data fix still read as the command that actually ran.
                                        add(stringResource(if (Management.keepDataFor(dataAction)) R.string.manage_log_keep_data
                                            else R.string.manage_log_clear_data))
                                        if (row.resetUpdates == true) add(stringResource(R.string.manage_log_reset_updates))
                                    }
                                }.joinToString(" · ")
                                if (meta.isNotEmpty()) {
                                    Text(meta, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                                }
                                row.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                                    Text(detail, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4,
                                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                                }
                            }
                        }
                    }
                    if (!exhausted) item(key = "more") {
                        Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.Center) {
                            if (loadingMore) {
                                Text(stringResource(R.string.manage_log_loading), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                PillButton(stringResource(R.string.manage_log_load_more)) { scope.launch { loadNext() } }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** How a management attempt ended, in a few words; an older row without a recorded result was a success. */
@Composable
private fun statusLabel(result: String?, ok: Boolean): String {
    val status = ManageStatus.entries.firstOrNull { it.name == result }
    return when {
        status == null -> if (ok) stringResource(R.string.manage_log_ok) else result ?: stringResource(R.string.manage_log_failed)
        status == ManageStatus.DONE || status == ManageStatus.DISABLED || status == ManageStatus.REMOVED ->
            stringResource(R.string.manage_log_ok)
        status == ManageStatus.NO_MONITOR -> stringResource(R.string.manage_log_no_monitor)
        status == ManageStatus.FAILED -> stringResource(R.string.manage_log_failed)
        status == ManageStatus.PERMISSION_DENIED -> stringResource(R.string.manage_log_permission_denied)
        status == ManageStatus.NOT_APPLIED -> stringResource(R.string.manage_log_not_applied)
        status == ManageStatus.UNVERIFIED -> stringResource(R.string.manage_log_unverified)
        status == ManageStatus.BACKUP_UNAVAILABLE -> stringResource(R.string.manage_log_backup_unavailable)
        status == ManageStatus.BACKUP_TAMPERED -> stringResource(R.string.manage_log_backup_tampered)
        status == ManageStatus.BACKUP_NOT_CREATED -> stringResource(R.string.manage_log_backup_not_created)
        status == ManageStatus.RESET_ONLY -> stringResource(R.string.manage_log_reset_only)
        status == ManageStatus.VENDOR_BLOCKED -> stringResource(R.string.manage_log_vendor_blocked)
        status == ManageStatus.POLICY_BLOCKED -> stringResource(R.string.manage_log_policy_blocked)
        status == ManageStatus.BUSY -> stringResource(R.string.manage_log_busy)
        else -> if (ok) stringResource(R.string.manage_log_ok) else result.orEmpty()
    }
}
