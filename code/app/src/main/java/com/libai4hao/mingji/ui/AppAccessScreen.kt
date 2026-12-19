// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.PermissionGroups
import com.libai4hao.mingji.ui.icons.MingjiIcons
import com.libai4hao.mingji.ui.theme.Ink
import com.libai4hao.mingji.ui.theme.StatusWarning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private data class PermissionRow(
    val name: String, val label: String, val group: String, val icon: ImageVector,
    val allowed: Boolean?, val editable: Boolean, val role: Boolean, val implied: Boolean = false
)

/** An app op from rules/app_ops.json; [permission] is what the app must request for it to be listed. */
private data class OpRule(val op: String, val permission: String?, val label: String, val icon: String)

/** What one access page manages: the app's permissions and app ops, or its network access. */
enum class AccessKind(val read: String) { PERMISSIONS("permissions"), NETWORK("network") }

@Composable
fun AppAccessScreen(controller: MonitorController, labels: AppLabels, key: AppKey, kind: AccessKind, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val monitor by controller.state.collectAsStateWithLifecycle()
    val single = kind != AccessKind.PERMISSIONS
    val management = controller.networkManagement
    val networkPolicy by management.state.collectAsStateWithLifecycle()
    val managed = networkPolicy.apps[key.pkg]?.takeIf { single && it.key == key }
    var policySaveFailed by remember(key, kind) { mutableStateOf(false) }
    val readAction = kind.read
    var state by remember(key, kind) { mutableStateOf<JSONObject?>(null) }
    var pending by remember(key, kind) { mutableStateOf(true) }
    var lastAction by remember(key, kind) { mutableStateOf(readAction to "") }
    // App ops are not permissions, so they are read and changed on their own, once the permissions say
    // which of them this app can use.
    val opRules = remember(context) {
        val list = JSONObject(context.assets.open("rules/app_ops.json").bufferedReader().use { it.readText() }).getJSONArray("ops")
        List(list.length()) { i ->
            val o = list.getJSONObject(i)
            OpRule(o.getString("op"), o.optString("permission").ifEmpty { null }, o.getString("label"), o.getString("icon"))
        }
    }
    var ops by remember(key, kind) { mutableStateOf<JSONObject?>(null) }
    var opsPending by remember(key, kind) { mutableStateOf(kind == AccessKind.PERMISSIONS) }
    var askingDenyAll by remember(key, kind) { mutableStateOf(false) }
    fun readOps(permissions: JSONObject?) {
        val requested = permissions?.optJSONArray("rows")?.let { a -> List(a.length()) { a.getJSONObject(it).getString("name") }.toSet() }
        val names = opRules.filter { it.permission == null || requested?.contains(it.permission) == true }.map { it.op }
        scope.launch {
            ops = if (requested == null || names.isEmpty()) null else controller.appAccess(key, "ops", names.joinToString(","))
            opsPending = false
        }
    }
    fun refresh(action: String, permission: String = "") {
        if (pending) return
        pending = true
        policySaveFailed = false
        lastAction = action to permission
        scope.launch {
            state = controller.appAccess(key, action, permission).also {
                policySaveFailed = it?.optBoolean("policySaveFailed") == true
            }
            pending = false
            // A permission granted or taken away decides which operations the app can use, so the
            // operation list is read again instead of showing what the old grant allowed.
            if (kind == AccessKind.PERMISSIONS && action != readAction) readOps(state)
        }
    }
    fun changeOp(op: String, allow: Boolean) {
        if (opsPending) return
        opsPending = true
        scope.launch {
            val result = controller.appAccess(key, if (allow) "opAllow" else "opDeny", op)
            val changed = result?.optJSONArray("ops")?.optJSONObject(0)
            val current = ops?.optJSONArray("ops")
            if (changed != null && current != null) {
                val merged = JSONArray(List(current.length()) { i ->
                    current.getJSONObject(i).let { if (it.getString("op") == op) changed else it }
                })
                ops = JSONObject(ops.toString()).put("ops", merged).put("lock", result.opt("lock"))
                    .put("failed", result.optJSONArray("failed") ?: JSONArray())
            } else {
                ops = ops?.let { JSONObject(it.toString()).put("failed", JSONArray().put(op)) }
            }
            opsPending = false
        }
    }
    LaunchedEffect(key, kind, monitor.running, managed?.verifiedBoot) {
        state = controller.appAccess(key, readAction)
        pending = false
        if (kind == AccessKind.PERMISSIONS) readOps(state)
    }
    val lock = state?.optString("lock").orEmpty()
    val installedAt = state?.optLong("installedAt")?.takeIf { it > 0 }
    val trackedInstallation = managed?.takeIf { installedAt == null || it.installedAt == installedAt }
    val boot = management.boot
    val restoreStatus = if (trackedInstallation != null && boot != trackedInstallation.verifiedBoot) {
        when {
            boot == null -> R.string.network_management_status_unknown
            trackedInstallation.pkg in networkPolicy.restoreFailures -> R.string.network_management_restore_failed
            networkPolicy.shouldRestore(trackedInstallation, boot) -> R.string.network_management_restore_pending
            else -> R.string.network_management_not_restored
        }
    } else null
    val groups = remember(context) { PermissionGroups.byPermission(PermissionGroups.read(context)) }
    // Read strings through the composition-aware Resources so a locale or configuration change
    // recomposes the rows instead of keeping labels from the old configuration.
    val resources = LocalResources.current
    // Each row's label is one package manager call: read off the main thread, so that composing the
    // page does no IPC however many permissions the app declares.
    val rows by produceState(emptyList<PermissionRow>(), state, groups, resources) {
        value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val array = state?.optJSONArray("rows") ?: JSONArray()
            List(array.length()) { i ->
                val item = array.getJSONObject(i)
                val name = item.getString("name")
                val info = runCatching { pm.getPermissionInfo(name, 0) }.getOrNull()
                val label = info?.loadLabel(pm)?.toString() ?: name
                val editable = item.optBoolean("editable")
                val category = groups[name]
                val fallback = resources.getString(if (editable) R.string.access_group_other else R.string.access_group_locked)
                val labelId = category?.let {
                    @Suppress("DiscouragedApi")
                    resources.getIdentifier("access_group_$it", "string", context.packageName)
                } ?: 0
                val group = if (editable && labelId != 0) resources.getString(labelId) else fallback
                val icon = permissionGroupIcon(category)
                PermissionRow(name, label, group, icon, item.takeUnless { it.isNull("allowed") }?.optBoolean("allowed"), editable,
                    item.optBoolean("role"), item.optBoolean("implied"))
            }
        }
    }
    val enabled = rows.filter { it.editable && it.allowed == true }
    val editable = rows.filter { it.editable }
    val canRestore = state?.optBoolean("restore") == true
    val permissionFailures = state?.optJSONArray("failed")
    val failedNames = permissionFailures?.let { array -> List(array.length()) { array.getString(it) } }.orEmpty()
    val switchFailed = single && state?.optBoolean("failed") == true
    val peers = state?.optJSONArray("peers")?.let { a -> List(a.length(), a::getString) }.orEmpty()
        .joinToString(stringResource(R.string.list_separator))
    val warn = state?.optJSONArray("warn")?.let { a -> List(a.length(), a::getString) }.orEmpty()

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState()).padding(bottom = 32.dp)
    ) {
        IconButton(onClick = onBack) {
            Icon(MingjiIcons.ArrowBack, stringResource(R.string.action_back), tint = Ink.primary)
        }
        Column(Modifier.padding(horizontal = 4.dp)) {
            Text(stringResource(if (single) R.string.access_network else R.string.access_permissions),
                style = MaterialTheme.typography.headlineSmall, color = Ink.primary)
            Text(labels.label(key), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.primary)
            key.pkg?.let { pkg ->
                Text(pkg, Modifier.copyOnClick(pkg), style = MaterialTheme.typography.bodySmall, color = Ink.secondary)
            }
        }
        Spacer(Modifier.height(20.dp))
        val readable = state != null && (state?.has(if (single) "allowed" else "rows") == true)
        if (lock.isEmpty() && readable) {
            if (!single && "shared" in warn) {
                GroupFooter(stringResource(R.string.access_warn_shared, peers), warning = true)
            } else GroupTitle(stringResource(R.string.access_scope))
        }
        if (single && (readable || lock.isNotEmpty() && lock != "unknown" && lock != "monitor")) {
            val allowedBySystem = state?.optBoolean("allowed") == true
            // The switch can clear a saved restriction that's still waiting to be restored.
            val allowSelected = allowedBySystem && trackedInstallation == null
            Card {
                ListRow(
                    stringResource(R.string.access_network_allow),
                    subtitle = if (lock.isEmpty()) {
                        stringResource(restoreStatus ?: if (allowedBySystem) R.string.access_not_blocked else R.string.access_blocked)
                    } else null,
                    subtitleColor = if (restoreStatus == R.string.network_management_restore_failed) StatusWarning else Ink.secondary,
                    leading = { IconTile(MingjiIcons.Network) },
                    onClick = if (!pending && lock.isEmpty()) ({
                        refresh(if (allowSelected) "networkDeny" else "networkAllow")
                    }) else null
                ) {
                    if (lock.isEmpty()) MingjiSwitch(allowSelected, enabled = !pending) {
                        refresh(if (it) "networkAllow" else "networkDeny")
                    } else TrailingValue(stringResource(R.string.access_read_only))
                }
            }
            if (lock.isEmpty()) GroupFooter(stringResource(R.string.access_network_note))
        } else if (!single && readable) {
            if (editable.isNotEmpty()) {
                Card {
                    ListRow(
                        stringResource(R.string.access_master),
                        stringResource(when {
                            enabled.isEmpty() -> R.string.access_all_off
                            enabled.size == editable.size -> R.string.access_all_on
                            else -> R.string.access_partial
                        }),
                        leading = { IconTile(MingjiIcons.Lock) },
                        onClick = if (!pending && (enabled.isNotEmpty() || canRestore))
                            ({ if (enabled.isNotEmpty()) askingDenyAll = true else refresh("restoreAll") }) else null
                    ) {
                        MingjiSwitch(enabled.isNotEmpty(), enabled = !pending && (enabled.isNotEmpty() || canRestore)) {
                            if (it) refresh("restoreAll") else askingDenyAll = true
                        }
                    }
                }
                // Taking every permission away at once is asked first, as app management asks before a
                // change that is not simply undone.
                if (askingDenyAll) AlertDialog(
                    onDismissRequest = { askingDenyAll = false },
                    containerColor = MaterialTheme.colorScheme.surface,
                    title = { Text(stringResource(R.string.confirm_deny_all_title), style = MaterialTheme.typography.titleMedium) },
                    text = {
                        Text(stringResource(R.string.confirm_deny_all_body, enabled.size),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    confirmButton = {
                        TextButton(onClick = { askingDenyAll = false; refresh("denyAll") }) {
                            Text(stringResource(R.string.confirm_deny_all_confirm), color = MaterialTheme.colorScheme.error)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { askingDenyAll = false }) { Text(stringResource(R.string.action_cancel)) }
                    }
                )
                if (failedNames.isNotEmpty() && lastAction.first in setOf("denyAll", "restoreAll")) {
                    GroupFooter(stringResource(R.string.access_partial_result, state?.optInt("changed") ?: 0, failedNames.size), warning = true)
                }
            }
            OpsGroup(ops, opRules, opsPending, ::changeOp)
            if (rows.isEmpty()) GroupFooter(stringResource(R.string.access_no_permissions))
            else if (!pending) GroupFooter(
                stringResource(R.string.access_declared_summary, rows.size, rows.count { it.allowed == true }))
            rows.sortedWith(compareBy({ !it.editable }, { it.group }, { it.label })).groupBy { it.editable to it.group }
                .forEach { (group, items) ->
                    GroupTitle(group.second, Modifier.padding(top = 16.dp))
                    Card {
                        items.forEachIndexed { index, row ->
                            if (index > 0) InsetDivider()
                            val allowed = row.allowed
                            val action = if (allowed == true) "deny" else "allow"
                            val failedRow = row.name in failedNames
                            ListRow(row.label,
                                subtitle = when {
                                    failedRow -> stringResource(if (allowed == true) R.string.access_deny_failed else R.string.access_allow_failed)
                                    row.role -> stringResource(R.string.access_granted_by_role)
                                    // The system holds it through another permission, so the switch below
                                    // shows only what this page can grant or revoke outright.
                                    row.implied -> stringResource(R.string.access_granted_by_group)
                                    else -> null
                                },
                                subtitleColor = if (failedRow) StatusWarning else MaterialTheme.colorScheme.onSurfaceVariant,
                                leading = { IconTile(row.icon) },
                                onClick = if (row.editable && !pending) ({ refresh(action, row.name) }) else null
                            ) {
                                if (row.editable && allowed != null) {
                                    MingjiSwitch(allowed, enabled = !pending) { refresh(if (it) "allow" else "deny", row.name) }
                                } else TrailingValue(stringResource(when (allowed) {
                                    // A permission the app asked for and the system never granted is listed,
                                    // not read: saying "read only" alone would hide which state it is in.
                                    null -> R.string.access_not_granted
                                    true -> R.string.access_fixed_allowed
                                    false -> R.string.access_fixed_denied
                                }))
                            }
                        }
                    }
                }
        }

        when {
            pending -> GroupFooter(stringResource(if (lastAction.first == readAction) R.string.access_reading else R.string.access_applying))
            !readable && (lock.isEmpty() || lock == "unknown") -> {
                Feedback(stringResource(R.string.access_unknown)) { refresh(readAction) }
            }
            lock.isNotEmpty() -> GroupFooter(stringResource(when (lock) {
                "shared" -> R.string.access_lock_shared
                "protected" -> R.string.access_lock_protected
                "users" -> R.string.access_lock_users
                "external" -> R.string.access_lock_external
                "chain" -> R.string.access_lock_chain
                "unsupported" -> R.string.access_lock_unsupported
                "monitor" -> if (single) R.string.access_lock_monitor_network else R.string.access_lock_monitor_permissions
                else -> R.string.access_unknown
            }))
            switchFailed -> Feedback(stringResource(R.string.access_rule_failed)) { refresh(lastAction.first) }
        }
        if (!pending && lock == "shared" && peers.isNotEmpty()) GroupFooter(peers)
        // What expert mode let through: said plainly, since the change reaches past this app.
        if (!pending && lock.isEmpty()) warn.forEach { w ->
            when (w) {
                "shared" -> if (single) GroupFooter(stringResource(R.string.access_warn_shared, peers), warning = true)
                "users" -> GroupFooter(stringResource(R.string.access_warn_users), warning = true)
                "external" -> GroupFooter(stringResource(R.string.access_warn_external), warning = true)
                "chain" -> GroupFooter(stringResource(R.string.access_warn_chain), warning = true)
            }
        }
        if (single && policySaveFailed) GroupFooter(stringResource(R.string.network_management_save_error), warning = true)
        if (restoreStatus != null && (!readable || lock.isNotEmpty())) {
            GroupFooter(stringResource(restoreStatus), warning = restoreStatus == R.string.network_management_restore_failed)
        }
    }
}

/**
 * The app ops this app can use. Each row shows the mode Android reports and why it is read-only, if applicable.
 */
@Composable
private fun OpsGroup(ops: JSONObject?, rules: List<OpRule>, pending: Boolean, onChange: (String, Boolean) -> Unit) {
    val context = LocalContext.current
    val rows = ops?.optJSONArray("ops") ?: return
    if (rows.length() == 0) return
    val targetEditable = ops.optString("lock").isEmpty()
    val failed = ops.optJSONArray("failed")?.let { a -> List(a.length(), a::getString) }.orEmpty()
    val byOp = rules.associateBy { it.op }
    GroupTitle(stringResource(R.string.access_group_ops), Modifier.padding(top = 16.dp))
    Card {
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val op = row.getString("op")
            val rule = byOp[op] ?: continue
            val allowed = row.optBoolean("allowed")
            val mode = row.optString("mode")
            val restriction = when (row.optString("lock")) {
                "uid" -> R.string.appop_lock_uid
                "external" -> R.string.appop_lock_external
                else -> null
            }
            val editable = targetEditable && restriction == null
            val resources = LocalResources.current
            @Suppress("DiscouragedApi")
            val labelId = resources.getIdentifier("appop_${rule.label}", "string", context.packageName)
            if (i > 0) InsetDivider()
            val failedRow = op in failed && !pending
            ListRow(
                if (labelId != 0) stringResource(labelId) else op,
                subtitle = when {
                    restriction != null -> stringResource(restriction)
                    failedRow -> stringResource(if (allowed) R.string.access_deny_failed else R.string.access_allow_failed)
                    !allowed -> stringResource(R.string.appop_mode_denied)
                    mode == "allow" -> stringResource(R.string.appop_mode_allow)
                    mode == "foreground" -> stringResource(R.string.appop_mode_foreground)
                    else -> stringResource(R.string.appop_mode_default)
                },
                subtitleColor = if (restriction != null || failedRow) StatusWarning else MaterialTheme.colorScheme.onSurfaceVariant,
                leading = { IconTile(groupIcon(rule.icon)) },
                onClick = if (editable && !pending) ({ onChange(op, !allowed) }) else null
            ) {
                if (editable) MingjiSwitch(allowed, enabled = !pending) { onChange(op, it) }
                else TrailingValue(stringResource(if (allowed) R.string.access_fixed_allowed else R.string.access_fixed_denied))
            }
        }
    }
    if (targetEditable) GroupFooter(stringResource(R.string.access_ops_note))
}

@Composable
internal fun Feedback(message: String, retry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = StatusWarning)
        ActionText(stringResource(R.string.update_retry), onClick = retry)
    }
}
