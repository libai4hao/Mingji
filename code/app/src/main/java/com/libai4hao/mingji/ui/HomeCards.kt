// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.MonitorController.Busy
import com.libai4hao.mingji.MonitorController.Problem
import com.libai4hao.mingji.R
import com.libai4hao.mingji.access.AccessMethod
import com.libai4hao.mingji.access.RootShell
import com.libai4hao.mingji.adb.AirModePairingManager.PairingState
import com.libai4hao.mingji.adb.AirModePairingManager.PairingTrustState
import com.libai4hao.mingji.data.Attention
import com.libai4hao.mingji.data.AttentionRules
import com.libai4hao.mingji.data.DailyAgg
import com.libai4hao.mingji.ui.icons.MingjiIcons
import com.libai4hao.mingji.ui.theme.Ink
import com.libai4hao.mingji.ui.theme.StatusWarning

/**
 * The cards under the strip: a session that stopped, the service's state, and what needs attention.
 */
/** The session is open but the monitor stopped (a reboot, Wireless debugging off): resume it, or end it. */
@Composable
internal fun InterruptedCard(
    state: MonitorController.UiState, session: MonitorController.SessionView, controller: MonitorController,
    onOpenNetwork: () -> Unit
) {
    val method = state.method
    val network = method == AccessMethod.NETWORK
    val wireless = method == AccessMethod.WIRELESS
    // Looking for a monitor that may still run, starting one, or connecting to start one.
    val recovering = state.awaitingMonitor || state.busy == Busy.STARTING || state.pairingState == PairingState.CONNECTING
    val context = LocalContext.current
    // Null when the system will not say, so the USB line is only shown when it is known to be off.
    val usbOn = if (wireless) controller.usbDebuggingEnabled() else null
    Column {
        MonitorCapsule(
            tone = StatusWarning, live = false,
            title = stringResource(if (recovering) R.string.monitor_recovering else R.string.monitoring_interrupted),
            corner = {
                CornerButton(stringResource(R.string.action_resume_short),
                    busy = recovering, onClick = {
                        if (network && state.problem == Problem.NETWORK_AUTHORIZATION) onOpenNetwork()
                        else controller.startMonitor()
                    })
            },
            detail = { Row(verticalAlignment = Alignment.CenterVertically) {
                Figures(listOf(
                    formatDuration(session.coverage.coveredMs) to stringResource(R.string.stat_covered),
                    formatCount((state.ledger?.apps?.size ?: 0).toLong()) + stringResource(R.string.chart_unit_apps) to stringResource(R.string.stat_apps)
                ))
                Text(stringResource(R.string.action_end_short), style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium, color = Ink.secondary,
                    modifier = Modifier.clip(CircleShape).clickable(enabled = state.busy == null, onClick = controller::stopMonitor)
                        .padding(horizontal = 8.dp, vertical = 4.dp))
            } },
            message = statusMessage(state)
        )
        if (network && !recovering && (state.problem != null || !state.ready)) {
            androidx.compose.material3.TextButton(onClick = onOpenNetwork) { Text(stringResource(R.string.network_adb_connection_settings)) }
        }
        // Wireless debugging is the way the system turns off on its own (leaving Wi-Fi, a restart);
        // say what usually causes it, and lead straight to the two settings that restore it.
        if (showWirelessInterruptionHint(method, recovering)) {
            Text(stringResource(if (usbOn == false) R.string.interrupted_wireless_hint_usb else R.string.interrupted_wireless_hint),
                style = MaterialTheme.typography.bodySmall, color = Ink.secondary,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
            Row(Modifier.padding(start = 8.dp)) {
                androidx.compose.material3.TextButton(onClick = { openDeveloperOptions(context, KEY_WIRELESS_DEBUGGING) }) {
                    Text(stringResource(R.string.action_open_wireless_debugging))
                }
                if (usbOn == false) androidx.compose.material3.TextButton(onClick = { openDeveloperOptions(context, KEY_USB_DEBUGGING) }) {
                    Text(stringResource(R.string.action_open_usb_debugging))
                }
            }
        }
    }
}

internal fun showWirelessInterruptionHint(method: AccessMethod, recovering: Boolean): Boolean =
    method == AccessMethod.WIRELESS && !recovering

/**
 * Not monitoring: start, once Wireless debugging is paired; until then the card says so and leads to
 * pairing. Beneath, when there was one, the last session.
 */
@Composable
internal fun ServiceCard(
    state: MonitorController.UiState,
    controller: MonitorController,
    pairingFlow: Boolean,
    paired: Boolean,
    onOpenPairing: () -> Unit,
    onOpenNetwork: () -> Unit
) {
    val needsPairing = !paired && !pairingFlow
    val last = state.session?.takeIf { !it.running }
    val lastText = last?.let { stringResource(R.string.monitor_last, shortDateTime(it.session.start), formatDuration(it.coverage.coveredMs)) }
    val idleHint = showIdleHint(paired, pairingFlow, state.running, state.busy, state.problem)
    Column {
        MonitorCapsule(
            tone = if (needsPairing) StatusWarning else MaterialTheme.colorScheme.onSurfaceVariant,
            live = false,
            title = when {
                pairingFlow -> stringResource(R.string.pairing_in_progress)
                // A start under way says so whatever the way's own state, so a tap is never met by nothing.
                state.busy == Busy.STARTING && state.pairingState == PairingState.CONNECTING -> stringResource(R.string.pairing_connecting)
                state.busy == Busy.STARTING -> stringResource(R.string.service_starting)
                !paired && state.method == com.libai4hao.mingji.access.AccessMethod.ROOT -> stringResource(rootStatus(state.root))
                !paired && state.method == com.libai4hao.mingji.access.AccessMethod.SHIZUKU -> stringResource(R.string.service_shizuku_needed)
                !paired && state.method == com.libai4hao.mingji.access.AccessMethod.NETWORK -> stringResource(R.string.network_adb_not_configured)
                !paired -> stringResource(if (state.trust == PairingTrustState.PAIRING_REQUIRED) R.string.service_repair else R.string.service_unpaired)
                else -> stringResource(R.string.hero_idle)
            },
            corner = when {
                state.busy == Busy.STARTING -> { {
                    CornerButton(stringResource(R.string.action_start_short), busy = true, onClick = {})
                } }
                !paired && state.method == com.libai4hao.mingji.access.AccessMethod.ROOT -> { {
                    CornerButton(stringResource(rootAction(state.root)), busy = state.root == RootShell.State.CHECKING,
                        onClick = controller::authorizeRoot)
                } }
                !paired && state.method == com.libai4hao.mingji.access.AccessMethod.SHIZUKU -> { {
                    CornerButton(stringResource(shizukuNextAction(state.shizuku))) { runShizukuNextAction(controller, state.shizuku) }
                } }
                state.method == com.libai4hao.mingji.access.AccessMethod.NETWORK && (!paired || state.problem == Problem.NETWORK_AUTHORIZATION) -> {
                    { CornerButton(stringResource(R.string.network_adb_configure), onClick = onOpenNetwork) }
                }
                !paired -> { { CornerButton(stringResource(R.string.action_pair), enabled = !pairingFlow, onClick = onOpenPairing) } }
                !pairingFlow -> { {
                    CornerButton(stringResource(R.string.action_start_short),
                        busy = state.busy == Busy.STARTING || state.pairingState == PairingState.CONNECTING, onClick = controller::startMonitor)
                } }
                else -> null
            },
            detail = lastText?.takeIf { paired }?.let { text -> {
                Text(text, style = MaterialTheme.typography.bodySmall, color = Ink.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } },
            message = statusMessage(state) ?: last?.takeIf { it.coverage.partialTrace }
                ?.let { stringResource(R.string.error_service_stop_partial) }
        )
        if (idleHint) {
            Text(stringResource(R.string.monitor_idle_hint), style = MaterialTheme.typography.bodySmall, color = Ink.secondary,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
        }
    }
}

internal fun showIdleHint(paired: Boolean, pairingFlow: Boolean, running: Boolean, busy: Busy?, problem: Problem?): Boolean =
    paired && !pairingFlow && !running && busy == null && problem == null

@Composable
internal fun AttentionCard(items: List<Attention>, onOpen: (String) -> Unit, activity: com.libai4hao.mingji.data.Activity? = null,
                           expectedCount: Int = 0) {
    val raised = items.filter { it.apps.isNotEmpty() }
    // High-sensitivity items lead; repeated reads of the app list are folded below so routine list
    // reads do not push location, clipboard or contacts out of the first screen.
    val primary = raised.filter { it.id != AttentionRules.FREQUENT_LOW }
    val quiet = raised.filter { it.id == AttentionRules.FREQUENT_LOW }
    var quietOpen by rememberSaveable { mutableStateOf(false) }
    Card {
        // Its title is inside, as the overview's is; then when it was raised, and what.
        val timed = activity?.takeIf { primary.isNotEmpty() && it.hits.any { hit -> hit.total > 0 } }
        // 10 and the card's own 4: the title sits as far down as the overview's.
        AttentionHeader(primary.size, key = timed != null, Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp))
        if (timed != null) {
            AttentionStrip(timed, Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 14.dp))
            InsetDivider(start = 16.dp)
        }
        if (expectedCount > 0) {
            Text(stringResource(R.string.attention_expected_note, expectedCount), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp))
        }
        if (primary.isEmpty() && quiet.isEmpty()) {
            Text(stringResource(if (expectedCount > 0) R.string.attention_empty_but_expected else R.string.attention_none),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
            return@Card
        }
        if (primary.isEmpty()) {
            Text(stringResource(R.string.attention_none), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
        } else primary.forEachIndexed { index, item ->
            if (index > 0) InsetDivider()
            ListRow(
                title = attentionName(item.id),
                subtitle = pluralStringResource(R.plurals.apps_count, item.apps.size, formatCount(item.apps.size.toLong())),
                leading = { IconTile(attentionIcon(item.id)) },
                onClick = { onOpen(item.id) }
            ) { Chevron() }
        }
        if (quiet.isNotEmpty()) {
            if (primary.isNotEmpty() || timed != null) InsetDivider()
            ListRow(
                title = stringResource(R.string.attention_low_section),
                subtitle = stringResource(R.string.attention_low_section_desc),
                leading = { IconTile(MingjiIcons.Info) },
                onClick = { quietOpen = !quietOpen }
            ) { Chevron() }
            if (quietOpen) quiet.forEach { item ->
                InsetDivider()
                ListRow(
                    title = attentionName(item.id),
                    subtitle = pluralStringResource(R.plurals.apps_count, item.apps.size, formatCount(item.apps.size.toLong())),
                    leading = { IconTile(attentionIcon(item.id)) },
                    onClick = { onOpen(item.id) }
                ) { Chevron() }
            }
        }
    }
}

/**
 * Whole local days before the detail window, summed from the months-long daily table: a trend only,
 * labelled so it is never read as the window's own counts or as the system's counts.
 */
/** Earlier whole days await judgment here, not as "0 accesses" on days without monitoring. */
@Composable
internal fun EarlierTrendCard(totals: List<DailyAgg.Total>, coverage: List<com.libai4hao.mingji.data.DayCoverage.Row> = emptyList()) {
    val recent = totals.takeLast(5).reversed()
    val coveredByDay = coverage.associateBy { it.day }
    Card {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)) {
            Text(stringResource(R.string.earlier_trend_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.earlier_trend_note), style = MaterialTheme.typography.bodySmall,
                color = Ink.secondary, modifier = Modifier.padding(top = 4.dp))
            recent.forEach { day ->
                val covered = coveredByDay[day.day]?.coveredMs ?: 0L
                val text = when {
                    covered > 0L -> stringResource(R.string.earlier_trend_day_covered, day.day,
                        formatCount(day.monitoredCount), formatDuration(covered))
                    day.monitoredCount == 0L -> stringResource(R.string.earlier_trend_day_unmonitored, day.day)
                    else -> stringResource(R.string.earlier_trend_day, day.day, formatCount(day.monitoredCount))
                }
                Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            }
            if (totals.size > recent.size) {
                Text(stringResource(R.string.earlier_trend_more, formatCount((totals.size - recent.size).toLong())),
                    style = MaterialTheme.typography.bodySmall, color = Ink.secondary, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

fun attentionIcon(id: String): ImageVector = when (id) {
    AttentionRules.SENT_IN_BACKGROUND -> MingjiIcons.Network
    AttentionRules.BACKGROUND -> MingjiIcons.Layers
    AttentionRules.FREQUENT -> MingjiIcons.Activity
    AttentionRules.FREQUENT_LOW -> MingjiIcons.Info
    AttentionRules.FREQUENT_DENIED -> MingjiIcons.Ban
    else -> MingjiIcons.Info
}
