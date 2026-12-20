// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.MonitorController.ManageResult
import com.libai4hao.mingji.MonitorController.ManageStatus
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.ManageAction
import com.libai4hao.mingji.data.Management
import com.libai4hao.mingji.data.Refusal
import com.libai4hao.mingji.data.Risk
import com.libai4hao.mingji.ui.icons.MingjiIcons
import com.libai4hao.mingji.ui.theme.AppShapes
import com.libai4hao.mingji.ui.theme.StatusWarning
import kotlinx.coroutines.launch

/**
 * The page's action panel: what can be done to the app, the asks that confirm it, and the notes that
 * say what became of it. Kept beside the page rather than in it, since each piece here answers on its
 * own and the page only places the row of buttons.
 */

/**
 * The app's actions as a row of buttons: disable or enable, delete; restore or discard the backup of
 * a deleted app. Disabling, removing, deleting and discarding ask first; undoing asks nothing. An
 * app left alone says why instead.
 */
@Composable
internal fun ManageBar(controller: MonitorController, m: MonitorController.Managed, name: String,
                      onChanged: () -> Unit, onDiscarded: () -> Unit, onOpenAppManagement: () -> Unit) {
    val scope = rememberCoroutineScope()
    val expertMode = controller.state.collectAsStateWithLifecycle().value.expertMode
    var asking by rememberSaveable(m.pkg) { mutableStateOf<String?>(null) }
    var outcome by rememberSaveable(m.pkg, stateSaver = manageResultSaver) { mutableStateOf<ManageResult?>(null) }
    var working by remember(m.pkg) { mutableStateOf(false) }
    // A monitor that is not running is not started here: the change reports NO_MONITOR and does nothing.
    val run = { action: ManageAction, resetUpdates: Boolean ->
        asking = null
        working = true
        outcome = null
        scope.launch {
            try {
                // Only removing a preinstalled app for this user keeps data; the flow derives that flag too.
                outcome = controller.manage(m.pkg, action, resetUpdates = resetUpdates)
                onChanged()
            } finally {
                working = false
            }
        }
        Unit
    }
    // A deleted app's backup can also be thrown away.
    // A backup whose APKs no longer match its record is evidence; offering to discard it would invite
    // the user to destroy exactly what says the app was tampered with.
    val discard = m.backup != null && m.facts == null && outcome?.status != ManageStatus.BACKUP_TAMPERED
    val actions = (if (m.removable) m.actions + ManageAction.REMOVE else m.actions).filter { it != ManageAction.REMOVE_SYSTEM }
    // Taking a preinstalled app off every user is a high-risk action: its entry only appears in
    // expert mode, apart from the ordinary current-user actions, and still asks for the package name.
    val wholePhone = expertMode && m.actions.contains(ManageAction.REMOVE_SYSTEM)
    Column(Modifier.padding(top = 20.dp)) {
        if (actions.isNotEmpty() || discard) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                actions.forEach { action ->
                    val label = if (action == ManageAction.REMOVE) R.string.manage_action_uninstall else actionLabel(action)
                    ManageButton(stringResource(label), actionIcon(action), actionTone(action), enabled = !working,
                        Modifier.weight(1f)) {
                        if (Management.isUndo(action)) run(action, false) else asking = action.id
                    }
                }
                if (discard) ManageButton(stringResource(R.string.manage_action_discard), MingjiIcons.Trash, Tone.DANGER,
                    enabled = !working, Modifier.weight(1f)) {
                    asking = DISCARD
                }
            }
        }
        if (wholePhone) {
            // Said in words rather than as a third tile: it reaches past this user and cannot be undone here.
            TextButton(onClick = { asking = ManageAction.REMOVE_SYSTEM.id }, enabled = !working,
                modifier = Modifier.padding(top = 2.dp)) {
                Text(stringResource(R.string.manage_action_remove_system), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
        }
        val status = outcome?.status
        val explanation = when (status) {
            ManageStatus.NO_MONITOR -> R.string.manage_needs_monitor_explanation
            ManageStatus.PERMISSION_DENIED ->
                if (outcome?.asRoot == true) R.string.manage_permission_denied_root else R.string.manage_permission_denied
            ManageStatus.NOT_APPLIED -> if (outcome?.asRoot == true) R.string.manage_not_applied_root else R.string.manage_not_applied
            ManageStatus.UNVERIFIED -> R.string.manage_unverified_explanation
            ManageStatus.BACKUP_UNAVAILABLE -> R.string.manage_backup_unavailable_explanation
            ManageStatus.BACKUP_TAMPERED -> R.string.manage_backup_tampered_explanation
            ManageStatus.BACKUP_NOT_CREATED -> R.string.manage_backup_not_created_explanation
            ManageStatus.RESET_ONLY -> R.string.manage_reset_only_explanation
            ManageStatus.VENDOR_BLOCKED -> R.string.manage_vendor_blocked_explanation
            ManageStatus.POLICY_BLOCKED -> R.string.manage_policy_blocked_explanation
            ManageStatus.BUSY -> R.string.manage_busy_explanation
            ManageStatus.FAILED -> R.string.manage_failed_explanation
            else -> null
        }
        val failureTitle = when {
            status == ManageStatus.UNVERIFIED -> R.string.manage_unverified
            status == ManageStatus.BACKUP_UNAVAILABLE -> R.string.manage_backup_unavailable
            status == ManageStatus.BACKUP_TAMPERED -> R.string.manage_backup_tampered
            status == ManageStatus.BACKUP_NOT_CREATED -> R.string.manage_backup_not_created
            status == ManageStatus.VENDOR_BLOCKED -> R.string.manage_vendor_blocked
            status == ManageStatus.RESET_ONLY -> R.string.manage_reset_only
            status == ManageStatus.BUSY -> R.string.manage_busy
            status == ManageStatus.NO_MONITOR -> R.string.manage_needs_monitor
            explanation != null -> R.string.manage_failed
            else -> null
        }
        val facts = m.facts
        val note = when {
            working -> stringResource(R.string.manage_working)
            failureTitle != null -> null
            m.refusal != null && m.expertUnlocks -> when (m.refusal.reason) {
                Refusal.Reason.PROTECTED -> stringResource(R.string.refusal_protected_expert)
                Refusal.Reason.ROLE -> stringResource(R.string.refusal_role_expert, roleName(m.refusal.role))
                else -> stringResource(R.string.refusal_platform_expert)
            }
            m.refusal != null -> refusalText(m.refusal)
            outcome == null && m.risk != null && m.actions.any { !Management.isUndo(it) } -> stringResource(R.string.risk_note)
            else -> null
        }
        note?.let {
            Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = if (actions.isNotEmpty() || discard) 8.dp else 0.dp))
        }
        failureTitle?.let { ManageNotice(it, explanation, warning = true, vendor = outcome?.vendor) }
        val process = when (status) {
            ManageStatus.DISABLED, ManageStatus.REMOVED -> when (outcome?.running) {
                false -> R.string.manage_process_stopped
                true -> R.string.manage_process_running
                null -> R.string.manage_process_unknown
            }
            else -> null
        }
        when {
            facts?.installed == false && m.removedEverywhere ->
                ManageNotice(R.string.state_deleted, R.string.manage_removed_everywhere_explanation, warning = true)
            facts?.installed == false && facts.preinstalled ->
                ManageNotice(
                    R.string.state_deleted,
                    // A whole-phone removal the phone carried out for this user alone says so, and offers Restore.
                    if (outcome?.scope == Management.SCOPE_USER) R.string.manage_preinstalled_deleted_this_user_explanation
                    else R.string.manage_preinstalled_deleted_explanation,
                    process, warning = outcome?.running == true
                )
            discard -> ManageNotice(R.string.state_deleted, R.string.manage_backup_deleted_explanation)
            facts?.installed == false -> ManageNotice(R.string.state_deleted, null)
            facts?.installed == true && facts.suspendedByShell ->
                ManageNotice(R.string.state_suspended, R.string.manage_suspended_explanation)
            facts?.installed == true && facts.disabled ->
                ManageNotice(R.string.state_disabled, R.string.manage_disabled_explanation, process,
                    warning = outcome?.running == true)
            facts?.installed == true && m.lapsedAt != null ->
                ManageNotice(R.string.state_lapsed, R.string.manage_lapsed_explanation, warning = true)
        }
    }
    when (val a = asking) {
        null -> Unit
        DISCARD -> ConfirmDiscard(name, onConfirm = {
            asking = null
            // The page goes back once the backup is gone, so the removal shows.
            scope.launch { controller.discardBackup(m.pkg); onDiscarded() }
        }, onDismiss = { asking = null })
        else -> ManageAction.of(a)?.let { action ->
            when {
                action == ManageAction.REMOVE && m.removable -> AlertDialog(
                    onDismissRequest = { asking = null },
                    containerColor = MaterialTheme.colorScheme.surface,
                    icon = { Icon(MingjiIcons.Warning, null, tint = StatusWarning) },
                    title = { Text(stringResource(R.string.settings_allow_remove), style = MaterialTheme.typography.titleMedium) },
                    text = { Text(stringResource(R.string.remove_setting_required)) },
                    confirmButton = {
                        TextButton(onClick = {
                            asking = null
                            onOpenAppManagement()
                        }) { Text(stringResource(R.string.remove_open_app_management)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { asking = null }) { Text(stringResource(R.string.action_cancel)) }
                    }
                )
                action in m.actions -> ConfirmManage(action, name, m.pkg, m.risk,
                    allowReset = m.facts?.updatedSystemApp == true,
                    onConfirm = { resetUpdates -> run(action, resetUpdates) }, onDismiss = { asking = null })
                else -> Unit
            }
        }
    }
}

@Composable
private fun ManageNotice(
    title: Int, explanation: Int?, process: Int? = null, warning: Boolean = false, vendor: String? = null
) {
    Spacer(Modifier.height(8.dp))
    Card {
        ListRow(stringResource(title), leading = { IconTile(if (warning) MingjiIcons.Warning else MingjiIcons.Info) }, extra = {
            explanation?.let {
                Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
            }
            process?.let {
                Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
                    color = if (warning) StatusWarning else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp))
            }
            // The phone maker's own sentence, quoted as it was written; nothing is added when absent.
            vendor?.let {
                Text(stringResource(R.string.manage_vendor_evidence, it), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
        })
    }
}

private val manageResultSaver = listSaver<ManageResult?, String>(
    save = { result ->
        if (result == null) emptyList() else listOf(
            result.status.name, result.running?.toString().orEmpty(), result.vendor.orEmpty(), result.asRoot.toString()
        )
    },
    restore = { parts ->
        // A state saved as no result at all, or one written by a build that named things differently,
        // reads as no result rather than crashing the page.
        ManageStatus.entries.firstOrNull { it.name == parts.firstOrNull() }
            ?.let { status ->
                ManageResult(
                    status, parts.getOrNull(1)?.toBooleanStrictOrNull(),
                    asRoot = parts.getOrNull(3)?.toBooleanStrictOrNull() == true,
                    vendor = parts.getOrNull(2)?.takeIf { it.isNotEmpty() }
                )
            }
    }
)

private const val DISCARD = "discard"

/**
 * Buttons stay neutral, grey tiles alike, so the page stays calm; only what deletes carries a muted
 * red, in its symbol and word. The difference is said again, plainly, by the confirmation.
 */
private enum class Tone { NEUTRAL, DANGER }

private fun actionTone(action: ManageAction) = when (action) {
    ManageAction.UNINSTALL, ManageAction.REMOVE -> Tone.DANGER
    ManageAction.REMOVE_SYSTEM -> Tone.DANGER
    else -> Tone.NEUTRAL
}

private fun actionIcon(action: ManageAction) = when (action) {
    ManageAction.ENABLE, ManageAction.UNSUSPEND -> MingjiIcons.Play
    ManageAction.RESTORE, ManageAction.REINSTALL -> MingjiIcons.Undo
    ManageAction.DISABLE -> MingjiIcons.Ban
    ManageAction.UNINSTALL, ManageAction.REMOVE -> MingjiIcons.Trash
    ManageAction.REMOVE_SYSTEM -> MingjiIcons.Trash
}

/** A tile sharing the row evenly: its symbol over its word, as iOS lays out a contact's actions. */
@Composable
private fun ManageButton(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tone: Tone, enabled: Boolean,
                         modifier: Modifier, onClick: () -> Unit) {
    val content = if (tone == Tone.DANGER) MaterialTheme.colorScheme.error.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurface
    Surface(onClick = onClick, enabled = enabled, shape = com.libai4hao.mingji.ui.theme.AppShapes.Control,
        color = MaterialTheme.colorScheme.surface, contentColor = content,
        modifier = modifier.height(56.dp).alpha(if (enabled) 1f else 0.5f)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 5.dp, start = 6.dp, end = 6.dp))
        }
    }
}

/** Throwing a backup away cannot be undone, so it asks. */
@Composable
private fun ConfirmDiscard(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(stringResource(R.string.confirm_discard_title, name), style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold) },
        text = { Text(stringResource(R.string.confirm_discard_body), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.manage_action_discard), fontWeight = FontWeight.SemiBold, color = StatusWarning)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.onSurface) }
        }
    )
}

/**
 * Asks before a change that is not simply undone; deleting needs the package name typed out. An app
 * the phone leans on ([risk]) says so first, and nothing goes ahead until the risk is acknowledged.
 * Taking an app off the whole phone says what it clears, and offers the rollback only when the phone
 * reports an update to roll back ([allowReset]).
 */
@Composable
private fun ConfirmManage(
    action: ManageAction, name: String, pkg: String, risk: Risk?, allowReset: Boolean = false,
    onConfirm: (resetUpdates: Boolean) -> Unit, onDismiss: () -> Unit
) {
    var typed by rememberSaveable(pkg, action) { mutableStateOf("") }
    var acknowledged by rememberSaveable(pkg, action) { mutableStateOf(false) }
    var resetUpdates by rememberSaveable(pkg, action, allowReset) { mutableStateOf(false) }
    val reset = action == ManageAction.REMOVE_SYSTEM && allowReset && resetUpdates
    val (title, body) = when (action) {
        ManageAction.UNINSTALL -> R.string.confirm_uninstall_title to R.string.confirm_uninstall_body
        ManageAction.REMOVE -> R.string.confirm_remove_title to R.string.confirm_remove_body
        ManageAction.REMOVE_SYSTEM -> R.string.confirm_remove_system_title to
            (if (reset) R.string.confirm_remove_system_reset_body else R.string.confirm_remove_system_body)
        else -> R.string.confirm_disable_title to R.string.confirm_disable_body
    }
    val typesName = action == ManageAction.UNINSTALL || action == ManageAction.REMOVE_SYSTEM
    val needsAck = risk != null || action == ManageAction.REMOVE_SYSTEM
    val typedOut = (!typesName || typed.trim() == pkg) && (!needsAck || acknowledged)
    val irreversible = action == ManageAction.REMOVE_SYSTEM
    val dangerIcon: (@Composable () -> Unit)? = if (irreversible) {
        { Icon(MingjiIcons.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) }
    } else null
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        icon = dangerIcon,
        title = { Text(stringResource(title, name), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            color = if (irreversible) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) },
        text = {
            Column {
                if (risk != null) RiskWarning(risk, Modifier.padding(bottom = 12.dp))
                ImpactCard(action, Modifier.padding(bottom = 12.dp))
                Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (action == ManageAction.REMOVE_SYSTEM && allowReset) {
                    CheckRow(R.string.confirm_remove_system_reset, reset) { resetUpdates = it }
                }
                if (needsAck) {
                    CheckRow(
                        if (action == ManageAction.REMOVE_SYSTEM) R.string.confirm_remove_system_ack else R.string.risk_acknowledge,
                        acknowledged
                    ) { acknowledged = it }
                }
                if (typesName) {
                    Text(pkg, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 10.dp))
                    OutlinedTextField(
                        value = typed, onValueChange = { typed = it }, singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(reset) }, enabled = typedOut) {
                Text(stringResource(if (action == ManageAction.REMOVE_SYSTEM) R.string.manage_action_remove_system else actionLabel(action)),
                    fontWeight = FontWeight.SemiBold,
                    color = when {
                        !typedOut -> MaterialTheme.colorScheme.onSurfaceVariant
                        action == ManageAction.DISABLE -> MaterialTheme.colorScheme.onSurface
                        else -> MaterialTheme.colorScheme.error
                    })
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.onSurface)
            }
        }
    )
}

/** A line the user ticks before a change that reaches further than one user, or that may cost the phone. */
@Composable
private fun CheckRow(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp).clip(com.libai4hao.mingji.ui.theme.AppShapes.Control)
            .clickable { onChange(!checked) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        androidx.compose.material3.Checkbox(
            checked = checked, onCheckedChange = onChange,
            colors = androidx.compose.material3.CheckboxDefaults.colors(
                checkedColor = MaterialTheme.colorScheme.onSurface,
                checkmarkColor = MaterialTheme.colorScheme.surface,
                uncheckedColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        )
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** The data and recovery lines shown for a confirmation that actually asks before running. */
internal data class ImpactCopy(val data: Int, val recovery: Int)

internal fun impactCopy(action: ManageAction): ImpactCopy? = when (action) {
    ManageAction.DISABLE -> ImpactCopy(R.string.impact_data_kept, R.string.impact_recovery_disable)
    ManageAction.REMOVE -> ImpactCopy(R.string.impact_data_kept, R.string.impact_recovery_restore)
    ManageAction.UNINSTALL -> ImpactCopy(R.string.impact_data_cleared, R.string.impact_recovery_reinstall)
    ManageAction.REMOVE_SYSTEM -> ImpactCopy(R.string.impact_data_cleared, R.string.impact_recovery_none)
    else -> null
}

/** What a confirmed change reaches: scope, data, recovery and how far it has been verified. */
@Composable
private fun ImpactCard(action: ManageAction, modifier: Modifier = Modifier) {
    val copy = impactCopy(action) ?: return
    val allUsers = action == ManageAction.REMOVE_SYSTEM
    val scope = if (allUsers) R.string.impact_scope_all else R.string.impact_scope_user
    val verified = if (allUsers) R.string.impact_verified_partial else R.string.impact_verified_checked
    Column(
        modifier.fillMaxWidth().clip(AppShapes.Control)
            .background((if (allUsers) StatusWarning else MaterialTheme.colorScheme.onSurface).copy(alpha = 0.08f))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(stringResource(R.string.impact_title), style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        ImpactRow(R.string.impact_scope, scope)
        ImpactRow(R.string.impact_data, copy.data)
        ImpactRow(R.string.impact_recovery, copy.recovery)
        ImpactRow(R.string.impact_verified, verified)
    }
}

@Composable
private fun ImpactRow(label: Int, value: Int) {
    Row(Modifier.fillMaxWidth()) {
        Text(stringResource(label), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(52.dp))
        Text(stringResource(value), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
    }
}

/** An amber panel: what the phone may lose if this app is turned off or removed. */
@Composable
private fun RiskWarning(risk: Risk, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clip(com.libai4hao.mingji.ui.theme.AppShapes.Control)
            .background(StatusWarning.copy(alpha = 0.10f)).padding(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(MingjiIcons.Warning, null, tint = StatusWarning, modifier = Modifier.size(16.dp).padding(top = 1.dp))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(stringResource(if (risk == Risk.CORE) R.string.risk_title_core else R.string.risk_title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface)
            Text(emphasizeAppName(stringResource(when (risk) {
                Risk.CORE -> R.string.risk_core
                Risk.LISTED -> R.string.risk_listed
                Risk.BACKGROUND -> R.string.risk_background
                Risk.PROTECTED -> R.string.risk_protected
                Risk.ROLE -> R.string.risk_role
            })),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
private fun refusalText(r: Refusal): String = when (r.reason) {
    Refusal.Reason.SELF -> stringResource(R.string.refusal_self)
    Refusal.Reason.PLATFORM -> stringResource(R.string.refusal_platform)
    Refusal.Reason.PROTECTED -> stringResource(R.string.refusal_protected)
    Refusal.Reason.ROLE -> if (r.role == "keyboard") stringResource(R.string.refusal_keyboard)
        else stringResource(R.string.refusal_role, roleName(r.role))
}

@Composable
private fun roleName(role: String?): String = stringResource(when (role) {
    "home" -> R.string.role_home
    "keyboard" -> R.string.role_keyboard
    "sms" -> R.string.role_sms
    else -> R.string.role_dialer
})
