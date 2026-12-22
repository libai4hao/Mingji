// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import com.libai4hao.mingji.util.ignoringFailure
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.AppPreferences
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.MonitorController.Busy
import com.libai4hao.mingji.R
import com.libai4hao.mingji.adb.AirModePairingManager.PairingState
import com.libai4hao.mingji.adb.AirModePairingManager.PairingTrustState
import com.libai4hao.mingji.adb.NetworkAdb
import com.libai4hao.mingji.dns.DomainRecordingNote
import com.libai4hao.mingji.dns.domainRecordingNote
import com.libai4hao.mingji.ui.icons.MingjiIcons
import com.libai4hao.mingji.ui.theme.StatusWarning

internal enum class SettingsSection(
    val title: Int,
    val summary: Int,
    val icon: androidx.compose.ui.graphics.vector.ImageVector
) {
    CONNECTION(R.string.settings_connection, R.string.settings_connection_summary, MingjiIcons.Wifi),
    MONITORING(R.string.section_monitoring, R.string.settings_monitor_summary, MingjiIcons.Activity),
    NOTIFICATIONS(R.string.section_notifications, R.string.settings_notifications_summary, MingjiIcons.Notifications),
    RECORDS(R.string.settings_records, R.string.settings_records_summary, MingjiIcons.Storage),
    MANAGEMENT(R.string.settings_management, R.string.settings_management_summary, MingjiIcons.Shield),
    ADVANCED(R.string.section_advanced, R.string.settings_advanced_summary, MingjiIcons.Cpu)
}

@Composable
internal fun SettingsScreen(
    preferences: AppPreferences,
    onOpenSection: (SettingsSection) -> Unit,
    onOpenTheme: () -> Unit,
    onOpenLanguage: () -> Unit,
    onOpenAbout: () -> Unit
) {
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val scrolled by remember { androidx.compose.runtime.derivedStateOf { list.canScrollBackward } }
    val update by com.libai4hao.mingji.update.UpdateNotice.available.collectAsStateWithLifecycle()
    val theme by preferences.themeMode.collectAsStateWithLifecycle()
    HidingTopBar(stringResource(R.string.settings_title), scrolled, pinned = true) { top ->
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = top + PageTopGap,
                bottom = 32.dp + LocalTabBarInset.current)
        ) {
            item {
                Card {
                    listOf(SettingsSection.CONNECTION, SettingsSection.MONITORING, SettingsSection.NOTIFICATIONS,
                        SettingsSection.RECORDS).forEachIndexed { index, section ->
                        if (index > 0) InsetDivider()
                        SettingsSectionRow(section, onOpenSection)
                    }
                }
            }
            item {
                Card {
                    SettingsSectionRow(SettingsSection.MANAGEMENT, onOpenSection)
                    InsetDivider()
                    SettingsSectionRow(SettingsSection.ADVANCED, onOpenSection)
                }
            }
            item {
                Card {
                    ListRow(stringResource(R.string.section_appearance), subtitle = themeLabel(theme),
                        leading = { IconTile(MingjiIcons.Palette) }, onClick = onOpenTheme) {
                        Chevron()
                    }
                    InsetDivider()
                    ListRow(stringResource(R.string.settings_language), subtitle = languageLabel(preferences.language),
                        leading = { IconTile(MingjiIcons.Languages) }, onClick = onOpenLanguage) {
                        Chevron()
                    }
                }
            }
            item {
                Card {
                    ListRow(stringResource(R.string.settings_about), subtitle = stringResource(R.string.settings_about_summary),
                        leading = { IconTile(MingjiIcons.Info) }, onClick = onOpenAbout) {
                        if (update != null) { NewDot(); TrailingValue(stringResource(R.string.update_new_badge)) }
                        Chevron()
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionRow(section: SettingsSection, onOpenSection: (SettingsSection) -> Unit) {
    ListRow(stringResource(section.title), subtitle = stringResource(section.summary),
        leading = { IconTile(section.icon) }, onClick = { onOpenSection(section) }) {
        Chevron()
    }
}

@Composable
internal fun SettingsSectionScreen(
    section: SettingsSection,
    controller: MonitorController,
    preferences: AppPreferences,
    onBack: () -> Unit,
    onOpenSpool: () -> Unit,
    onOpenSessions: () -> Unit,
    onOpenExport: () -> Unit,
    onOpenPairing: () -> Unit,
    onOpenNetwork: () -> Unit,
    onOpenMonitoringExclusions: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenNetworkManagement: () -> Unit,
    onOpenPermissionOverview: () -> Unit,
    onOpenSpecialAccess: () -> Unit,
    onOpenOwnedChanges: () -> Unit,
    onOpenManageLog: () -> Unit,
    onOpenAppSort: () -> Unit,
    onHideFromRecentsChange: (Boolean) -> Unit,
    onOpenMonitor: () -> Unit
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val selectedMethod = state.method
    SubScreen(stringResource(section.title), onBack) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp)
        ) {
            when (section) {
                SettingsSection.CONNECTION -> {
                    val pairingFlow = state.pairingState in setOf(PairingState.DISCOVERING, PairingState.AWAITING_CODE, PairingState.PAIRING)
                    val paired = state.trust == PairingTrustState.PAIRED
                    item {
                        Card {
                            ListRow(stringResource(R.string.settings_manage_identity), leading = { IconTile(MingjiIcons.Shield) }) {
                                TrailingValue(stringResource(if (state.manageAsRoot) R.string.manage_identity_root else R.string.manage_identity_shell))
                            }
                        }
                        GroupFooter(stringResource(if (state.manageAsRoot) R.string.settings_manage_root_desc else R.string.settings_manage_shell_desc))
                        Spacer(Modifier.height(16.dp))
                    }
                    item {
                        // The requirements of the selected way follow beneath.
                        Segmented(
                            com.libai4hao.mingji.access.AccessMethod.entries.map { method ->
                                when (method) {
                                    com.libai4hao.mingji.access.AccessMethod.WIRELESS -> stringResource(R.string.connection_wireless_short)
                                    com.libai4hao.mingji.access.AccessMethod.NETWORK -> stringResource(R.string.connection_network_short)
                                    else -> accessName(method)
                                }
                            },
                            selected = selectedMethod.ordinal,
                            onSelect = { controller.selectAccess(com.libai4hao.mingji.access.AccessMethod.entries[it]) },
                            modifier = Modifier.fillMaxWidth(1f),
                            activeOption = state.method.ordinal
                        )
                        GroupFooter(stringResource(R.string.access_pick_one))
                        Spacer(Modifier.height(12.dp))
                    }
                    if (selectedMethod == com.libai4hao.mingji.access.AccessMethod.NETWORK) item {
                        val check by controller.networkCheck.collectAsStateWithLifecycle()
                        LaunchedEffect(Unit) { controller.ensureNetworkAdbChecked() }
                        val result = check.result
                        val problem = networkAdbProblem(result)
                        val status = when (result) {
                            is NetworkAdb.Result.Ready -> stringResource(R.string.network_adb_saved_port, result.port)
                            is NetworkAdb.Result.NeedsAuthorization -> stringResource(R.string.network_adb_needs_authorization)
                            NetworkAdb.Result.Unavailable -> stringResource(R.string.network_adb_not_found)
                            NetworkAdb.Result.WrongIdentity, NetworkAdb.Result.KeyUnavailable ->
                                stringResource(R.string.network_adb_unusable)
                            null -> stringResource(R.string.network_adb_searching)
                        }
                        Card {
                            ListRow(stringResource(R.string.access_network_debugging),
                                leading = { IconTile(MingjiIcons.Network) }, onClick = {
                                    if (result is NetworkAdb.Result.NeedsAuthorization) {
                                        controller.checkNetworkAdb(result.port, authorize = true)
                                    } else onOpenNetwork()
                                }) {
                                TrailingValue(status,
                                    color = if (problem == null) MaterialTheme.colorScheme.onSurfaceVariant else StatusWarning)
                                Chevron()
                            }
                        }
                        problem?.let { GroupFooter(stringResource(it), warning = true) }
                        GroupFooter(stringResource(R.string.access_network_desc))
                    }
                    if (selectedMethod == com.libai4hao.mingji.access.AccessMethod.ROOT) item {
                        Card {
                            ListRow(stringResource(R.string.access_root), leading = { IconTile(MingjiIcons.Shield) },
                                onClick = controller::authorizeRoot) {
                                TrailingValue(stringResource(rootStatus(state.root)),
                                    color = if (rootError(state.root) == null) MaterialTheme.colorScheme.onSurfaceVariant else StatusWarning)
                                Chevron()
                            }
                        }
                        // Why the last try failed comes first; what this way is, after.
                        rootError(state.root)?.let { GroupFooter(stringResource(it), warning = true) }
                        GroupFooter(accessDescription(state.method))
                    }
                    if (selectedMethod == com.libai4hao.mingji.access.AccessMethod.SHIZUKU) item {
                        // Shizuku may have been started or stopped while away; read it again when shown.
                        androidx.compose.runtime.LaunchedEffect(Unit) { controller.access.shizuku.refresh() }
                        Card {
                            ListRow(stringResource(R.string.access_shizuku), leading = { IconTile(MingjiIcons.Shield) },
                                onClick = { runShizukuNextAction(controller, state.shizuku) }) {
                                TrailingValue(shizukuStatus(state.shizuku),
                                    color = if (state.ready) MaterialTheme.colorScheme.onSurfaceVariant else StatusWarning)
                                Chevron()
                            }
                        }
                        statusMessage(state)?.let { GroupFooter(it, warning = true) }
                        GroupFooter(accessDescription(state.method))
                    }
                    if (selectedMethod == com.libai4hao.mingji.access.AccessMethod.WIRELESS) item {
                        val persistence by controller.adbPersistence.collectAsStateWithLifecycle()
                        val usbOn = remember(persistence, state.pairingState) { controller.usbDebuggingEnabled() }
                        val needsUsb = persistence && usbOn == false
                        val context = androidx.compose.ui.platform.LocalContext.current
                        var confirmResetKey by remember { mutableStateOf(false) }
                        Card {
                            ListRow(
                                stringResource(R.string.row_pairing),
                                leading = { IconTile(MingjiIcons.Wifi) },
                                onClick = onOpenPairing
                            ) {
                                TrailingValue(stringResource(when {
                                    pairingFlow -> R.string.pairing_in_progress
                                    state.pairingState == PairingState.CONNECTING -> R.string.pairing_connecting
                                    paired -> R.string.pairing_paired
                                    state.trust == PairingTrustState.PAIRING_REQUIRED -> R.string.pairing_required
                                    else -> R.string.pairing_unpaired
                                }), color = if (paired || pairingFlow) MaterialTheme.colorScheme.onSurfaceVariant else StatusWarning)
                                Chevron()
                            }
                        }
                        // Without USB debugging, adbd stops when the system turns Wireless debugging off (as it does
                        // on leaving Wi-Fi), and the monitor it started ends with it.
                        GroupFooter(stringResource(R.string.access_wireless_desc))
                        GroupFooter(stringResource(R.string.settings_secure_settings_desc))
                        if (usbOn == false) GroupFooter(stringResource(R.string.settings_usb_debugging_off), warning = true)
                        Spacer(Modifier.height(16.dp))
                        GroupTitle(stringResource(R.string.settings_adb_options))
                        Card {
                            ListRow(
                                stringResource(R.string.settings_adb_persistence),
                                leading = { IconTile(MingjiIcons.Link) },
                                onClick = {
                                    if (needsUsb) openDeveloperOptions(context, KEY_USB_DEBUGGING)
                                    else controller.setAdbPersistence(!persistence)
                                }
                            ) {
                                MingjiSwitch(persistence, onCheckedChange = controller::setAdbPersistence)
                            }
                            InsetDivider()
                            ListRow(
                                stringResource(R.string.settings_reset_adb_key),
                                subtitle = stringResource(R.string.settings_reset_adb_key_desc),
                                leading = { IconTile(MingjiIcons.Lock) },
                                onClick = { confirmResetKey = true }
                            )
                        }
                        GroupFooter(stringResource(when {
                            needsUsb -> R.string.settings_adb_persistence_usb_required
                            state.running && controller.localPortClosePending -> R.string.settings_adb_persistence_close_after_stop
                            persistence && !controller.hasLocalAdbPort -> R.string.settings_adb_persistence_next_start
                            persistence -> R.string.settings_adb_persistence_verified
                            else -> R.string.settings_adb_persistence_desc
                        }), warning = needsUsb)
                        if (controller.localPortClosePending && !state.running) Card {
                            ListRow(stringResource(R.string.settings_close_legacy_adb), onClick = { controller.setAdbPersistence(false) })
                        }
                        if (confirmResetKey) {
                            AlertDialog(
                                onDismissRequest = { confirmResetKey = false },
                                containerColor = MaterialTheme.colorScheme.surface,
                                title = { Text(stringResource(R.string.settings_reset_adb_key_title)) },
                                text = { Text(stringResource(R.string.settings_reset_adb_key_text)) },
                                confirmButton = {
                                    androidx.compose.material3.TextButton(onClick = {
                                        confirmResetKey = false
                                        controller.unpair()
                                    }) {
                                        Text(stringResource(R.string.settings_reset_adb_key_action), color = MaterialTheme.colorScheme.error)
                                    }
                                },
                                dismissButton = {
                                    androidx.compose.material3.TextButton(onClick = { confirmResetKey = false }) {
                                        Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            )
                        }
                    }
                    // Both ways of reaching a debugging port go through the same owner check.
                    if (selectedMethod == com.libai4hao.mingji.access.AccessMethod.WIRELESS ||
                        selectedMethod == com.libai4hao.mingji.access.AccessMethod.NETWORK
                    ) item {
                        PortCheckRows()
                    }
                }
                SettingsSection.MONITORING -> {
                    item {
                        Card {
                            // Where the monitor stands, as the Monitor tab shows it at the same moment; tapped,
                            // that tab, where it is started and stopped.
                            val failed = state.problem != null && !state.running && state.busy == null
                            ListRow(stringResource(R.string.row_service), leading = { IconTile(MingjiIcons.Shield) }, onClick = onOpenMonitor) {
                                TrailingValue(when {
                                    state.busy == MonitorController.Busy.STOPPING -> stringResource(R.string.service_stopping)
                                    state.busy == MonitorController.Busy.STARTING && state.pairingState == PairingState.CONNECTING ->
                                        stringResource(R.string.pairing_connecting)
                                    state.busy == MonitorController.Busy.STARTING -> stringResource(R.string.service_starting)
                                    state.running -> listOfNotNull(stringResource(R.string.service_running),
                                        state.footprint?.let { "${(it.pssKb / 1024).toInt()} MB" }).joinToString(" · ")
                                    failed -> stringResource(R.string.service_failed)
                                    else -> stringResource(R.string.hero_idle)
                                }, color = if (failed) StatusWarning else MaterialTheme.colorScheme.onSurfaceVariant)
                                Chevron()
                            }
                        }
                        if (state.problem != null && !state.running && state.busy == null) statusMessage(state)?.let { GroupFooter(it, warning = true) }
                    }
                    item {
                        val exclusions by controller.monitoringExclusions.collectAsStateWithLifecycle()
                        Spacer(Modifier.height(16.dp))
                        Card {
                            ListRow(stringResource(R.string.monitoring_exclusions), leading = { IconTile(MingjiIcons.Shield) },
                                onClick = onOpenMonitoringExclusions) {
                                TrailingValue(exclusions.active.size.toString())
                                Chevron()
                            }
                        }
                        GroupFooter(stringResource(R.string.monitoring_exclusions_desc))
                    }
                    item {
                        Spacer(Modifier.height(16.dp))
                        Card {
                            ListRow(stringResource(R.string.settings_profile), leading = { IconTile(MingjiIcons.Storage) },
                                onClick = onOpenProfile) {
                                TrailingValue(profileLabel(state.profile))
                                Chevron()
                            }
                        }
                        GroupFooter(stringResource(R.string.settings_profile_desc))
                    }
                    item {
                        GroupTitle(stringResource(R.string.settings_domain_recording), Modifier.padding(top = 24.dp))
                        DomainRecordingRow()
                    }
                }
                SettingsSection.NOTIFICATIONS -> item { NoticeRows(state.notices, controller) }
                SettingsSection.RECORDS -> {
                    item {
                        Card {
                            ListRow(stringResource(R.string.settings_sessions), leading = { IconTile(MingjiIcons.History) }, onClick = onOpenSessions) {
                                Chevron()
                            }
                            InsetDivider()
                            ListRow(stringResource(R.string.settings_export), leading = { IconTile(MingjiIcons.Download) }, onClick = onOpenExport) {
                                Chevron()
                            }
                            InsetDivider()
                            ListRow(stringResource(R.string.settings_spool), leading = { IconTile(MingjiIcons.Storage) }, onClick = onOpenSpool) {
                                TrailingValue(spoolLabel(state.spoolLimitMb))
                                Chevron()
                            }
                        }
                    }
                }
                SettingsSection.MANAGEMENT -> {
                    item {
                        // Turning it on is a deliberate step: it asks, with what it means, before it takes effect.
                        var askAllowRemove by remember { mutableStateOf(false) }
                        Card {
                            ListRow(stringResource(R.string.apps_sort_title), leading = { IconTile(MingjiIcons.Checklist) },
                                onClick = onOpenAppSort) { Chevron() }
                            InsetDivider()
                            ListRow(stringResource(R.string.settings_manage_identity), leading = { IconTile(MingjiIcons.Shield) }) {
                                TrailingValue(stringResource(if (state.manageAsRoot) R.string.manage_identity_root else R.string.manage_identity_shell))
                            }
                            InsetDivider()
                            ListRow(stringResource(R.string.network_management_title), leading = { IconTile(MingjiIcons.Network) },
                                onClick = onOpenNetworkManagement) { Chevron() }
                            InsetDivider()
                            // Every app's permissions in one read, before opening one app to change them.
                            ListRow(stringResource(R.string.permission_overview_title),
                                subtitle = stringResource(R.string.permission_overview_summary),
                                leading = { IconTile(MingjiIcons.Lock) }, onClick = onOpenPermissionOverview) { Chevron() }
                            InsetDivider()
                            // Who holds overlay, settings, all files and usage — read from the system, read only.
                            ListRow(stringResource(R.string.special_access_title),
                                subtitle = stringResource(R.string.special_access_summary),
                                leading = { IconTile(MingjiIcons.Shield) }, onClick = onOpenSpecialAccess) { Chevron() }
                            InsetDivider()
                            // What this app changed and the system still reports: each row can be put back.
                            ListRow(stringResource(R.string.owned_changes_title),
                                subtitle = stringResource(R.string.owned_changes_summary),
                                leading = { IconTile(MingjiIcons.Checklist) }, onClick = onOpenOwnedChanges) { Chevron() }
                            InsetDivider()
                            // Every management action tried here, including failures, kept for audit.
                            ListRow(stringResource(R.string.manage_log_title),
                                subtitle = stringResource(R.string.manage_log_summary),
                                leading = { IconTile(MingjiIcons.History) }, onClick = onOpenManageLog) { Chevron() }
                            InsetDivider()
                            ListRow(
                                stringResource(R.string.settings_auto_refreeze),
                                subtitle = stringResource(R.string.settings_auto_refreeze_desc),
                                leading = { IconTile(MingjiIcons.Snowflake) },
                                onClick = { controller.setAutoRefreeze(!state.autoRefreeze) }
                            ) {
                                MingjiSwitch(state.autoRefreeze) { controller.setAutoRefreeze(it) }
                            }
                            InsetDivider()
                            ListRow(
                                stringResource(R.string.settings_allow_remove),
                                subtitle = stringResource(R.string.settings_allow_remove_desc),
                                leading = { IconTile(MingjiIcons.Trash) },
                                // The whole row turns it, as on iOS; the switch alone is a small target.
                                onClick = {
                                    if (!state.allowRemovePreinstalled) askAllowRemove = true else controller.setAllowRemovePreinstalled(false)
                                }
                            ) {
                                MingjiSwitch(state.allowRemovePreinstalled) { on ->
                                    if (on) askAllowRemove = true else controller.setAllowRemovePreinstalled(false)
                                }
                            }
                        }
                        if (askAllowRemove) {
                            androidx.compose.material3.AlertDialog(
                                onDismissRequest = { askAllowRemove = false },
                                containerColor = MaterialTheme.colorScheme.surface,
                                icon = { Icon(MingjiIcons.Warning, null, tint = com.libai4hao.mingji.ui.theme.StatusWarning) },
                                title = { Text(stringResource(R.string.allow_remove_title), style = MaterialTheme.typography.titleMedium) },
                                text = {
                                    Text(emphasizeAppName(stringResource(R.string.allow_remove_body)), style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                },
                                confirmButton = {
                                    androidx.compose.material3.TextButton(onClick = {
                                        askAllowRemove = false
                                        controller.setAllowRemovePreinstalled(true)
                                    }) {
                                        Text(stringResource(R.string.allow_remove_confirm), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.error)
                                    }
                                },
                                dismissButton = {
                                    androidx.compose.material3.TextButton(onClick = { askAllowRemove = false }) {
                                        Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.onSurface)
                                    }
                                }
                            )
                        }
                    }
                }
                SettingsSection.ADVANCED -> item {
                    val hideFromRecents by preferences.hideFromRecents.collectAsStateWithLifecycle()
                    Card {
                        ListRow(
                            stringResource(R.string.settings_hide_from_recents),
                            subtitle = stringResource(R.string.settings_hide_from_recents_desc),
                            leading = { IconTile(MingjiIcons.Layers) },
                            onClick = { onHideFromRecentsChange(!hideFromRecents) }
                        ) {
                            MingjiSwitch(hideFromRecents, onCheckedChange = onHideFromRecentsChange)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Card { ExpertModeRow(state.expertMode, controller::setExpertMode) }
                    GroupFooter(stringResource(R.string.settings_expert_mode_desc))
                }
            }
        }
    }
}

/**
 * Expert mode: most core system components may be changed too. Like removing preinstalled apps,
 * turning it on asks first and says what is at stake; turning it off takes effect at once.
 */
@Composable
private fun ExpertModeRow(on: Boolean, onChange: (Boolean) -> Unit) {
    var asking by remember { mutableStateOf(false) }
    ListRow(
        stringResource(R.string.settings_expert_mode),
        leading = { IconTile(MingjiIcons.Cpu) },
        onClick = { if (on) onChange(false) else asking = true }
    ) {
        MingjiSwitch(on) { if (it) asking = true else onChange(false) }
    }
    if (asking) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { asking = false },
            containerColor = MaterialTheme.colorScheme.surface,
            icon = { Icon(MingjiIcons.Warning, null, tint = com.libai4hao.mingji.ui.theme.StatusWarning) },
            title = { Text(stringResource(R.string.expert_title), style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(emphasizeAppName(stringResource(R.string.expert_body)), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { asking = false; onChange(true) }) {
                    Text(stringResource(R.string.expert_confirm), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { asking = false }) {
                    Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.onSurface)
                }
            }
        )
    }
}

/**
 * Asking the system who holds the far end of a pairing or debugging port needs the usage access
 * toggle; without it the check cannot answer, and a port held by another app is used as before. The
 * row says where that toggle stands and opens the page that sets it.
 */
@Composable
private fun PortCheckRows() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var granted by remember { mutableStateOf(hasUsageAccess(context)) }
    // Read again on return from the system settings, where the switch is.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        granted = hasUsageAccess(context)
        onPauseOrDispose {}
    }
    Spacer(Modifier.height(16.dp))
    GroupTitle(stringResource(R.string.settings_port_check))
    Card {
        ListRow(
            stringResource(R.string.settings_usage_access),
            leading = { IconTile(MingjiIcons.Lock) },
            onClick = { openUsageAccess(context) }
        ) {
            TrailingValue(
                stringResource(if (granted) R.string.usage_access_on else R.string.usage_access_off),
                color = if (granted) MaterialTheme.colorScheme.onSurfaceVariant else StatusWarning
            )
            Chevron()
        }
    }
    GroupFooter(stringResource(R.string.settings_usage_access_desc), warning = !granted)
}

/**
 * The notifications while monitoring: the persistent one, and under it its summary and attention
 * alerts, which need it to keep running. With Mingji's notifications turned off, the first row opens
 * the system settings for them instead.
 */
@Composable
private fun NoticeRows(notices: MonitorController.Notices, controller: MonitorController) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var allowed by remember { mutableStateOf(com.libai4hao.mingji.MonitorNotice.allowed(context)) }
    // Read again on return from the system settings; allowed again, the notification is posted now.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        val now = com.libai4hao.mingji.MonitorNotice.allowed(context)
        if (now && !allowed) controller.reshowIndicator()
        allowed = now
        onPauseOrDispose {}
    }
    val openSettings = {
        ignoringFailure {
            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
        Unit
    }
    Card {
        ListRow(stringResource(R.string.settings_notice_persistent), leading = { IconTile(MingjiIcons.Notifications) },
            onClick = { if (!allowed) openSettings() else controller.setNoticePersistent(!notices.persistent) }) {
            MingjiSwitch(notices.persistent) { controller.setNoticePersistent(it) }
        }
        if (notices.persistent) {
            InsetDivider()
            ListRow(stringResource(R.string.settings_notice_summary), leading = { IconTile(MingjiIcons.Activity) },
                onClick = { controller.setNoticeSummary(!notices.summary) }) {
                MingjiSwitch(notices.summary) { controller.setNoticeSummary(it) }
            }
            InsetDivider()
            ListRow(stringResource(R.string.settings_notice_alerts), leading = { IconTile(MingjiIcons.Warning) },
                onClick = { controller.setNoticeAlerts(!notices.alerts) }) {
                MingjiSwitch(notices.alerts) { controller.setNoticeAlerts(it) }
            }
        }
    }
    when {
        !allowed -> GroupFooter(stringResource(R.string.settings_notice_blocked), warning = true)
        notices.persistent -> GroupFooter(stringResource(R.string.settings_notice_desc))
        else -> GroupFooter(stringResource(R.string.settings_notice_off_desc))
    }
}

/** What the setting in the card above means, in small grey type beneath it, as iOS groups explain themselves. */
@Composable
internal fun GroupFooter(text: String, warning: Boolean = false) {
    Text(if (warning) androidx.compose.ui.text.AnnotatedString(text) else emphasizeAppName(text), style = MaterialTheme.typography.bodySmall,
        color = if (warning) StatusWarning else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
}

/**
 * Domain recording: on, a VPN that carries only DNS records which app looks up which domain. The
 * system asks the user once before the first VPN is set up.
 */
@Composable
private fun DomainRecordingRow() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val domains = (context.applicationContext as com.libai4hao.mingji.MingjiApp).domains
    val enabled by domains.enabled.collectAsStateWithLifecycle()
    val running by domains.running.collectAsStateWithLifecycle()
    val failed by domains.failed.collectAsStateWithLifecycle()
    val privateDnsPaused by domains.privateDnsPaused.collectAsStateWithLifecycle()
    val waitingForNetwork by domains.waitingForNetwork.collectAsStateWithLifecycle()
    val vpn by domains.vpnPresent.collectAsStateWithLifecycle()
    var refused by remember { mutableStateOf(false) }
    val consent = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        refused = result.resultCode != android.app.Activity.RESULT_OK
        if (!refused) domains.setEnabled(true)
    }
    val turn = { on: Boolean ->
        if (!on) domains.setEnabled(false)
        else {
            refused = false
            val ask = domains.consentIntent()
            if (ask == null) domains.setEnabled(true) else ignoringFailure { consent.launch(ask) }
        }
    }
    Card {
        ListRow(stringResource(R.string.settings_domains), leading = { IconTile(MingjiIcons.Network) }, onClick = { turn(!enabled) }) {
            MingjiSwitch(enabled) { turn(it) }
        }
    }
    val (note, warning) = when (domainRecordingNote(
        refused = refused,
        enabled = enabled,
        running = running,
        failed = failed,
        privateDnsPaused = privateDnsPaused,
        waitingForNetwork = waitingForNetwork,
        vpnPresent = vpn
    )) {
        DomainRecordingNote.REFUSED -> stringResource(R.string.settings_domains_refused) to true
        DomainRecordingNote.OTHER_VPN -> stringResource(R.string.settings_domains_other_vpn) to true
        DomainRecordingNote.PRIVATE_DNS_PAUSED -> stringResource(R.string.settings_domains_private_dns_paused) to true
        DomainRecordingNote.WAITING_NETWORK -> stringResource(R.string.settings_domains_waiting_network) to true
        DomainRecordingNote.FAILED -> stringResource(R.string.settings_domains_failed) to true
        DomainRecordingNote.STOPPED -> stringResource(R.string.settings_domains_stopped) to true
        DomainRecordingNote.DEFAULT -> stringResource(R.string.settings_domains_desc) to false
    }
    GroupFooter(note, warning = warning)
}
