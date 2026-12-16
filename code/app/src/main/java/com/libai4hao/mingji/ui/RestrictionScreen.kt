// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.Restriction
import com.libai4hao.mingji.data.RestrictionReading
import com.libai4hao.mingji.data.RestrictionState
import com.libai4hao.mingji.data.Restrictions
import com.libai4hao.mingji.ui.icons.MingjiIcons
import com.libai4hao.mingji.ui.theme.Ink
import com.libai4hao.mingji.ui.theme.StatusWarning
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * The ways this app may be limited, in one place: its network, its background work, and whether it
 * may wake, notify and draw over other apps. Each is read back from the system before it is shown;
 * one set elsewhere is shown as locked, not offered as a switch, and one set here can be put back.
 */
@Composable
internal fun RestrictionScreen(controller: MonitorController, labels: AppLabels, key: AppKey, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val monitor by controller.state.collectAsStateWithLifecycle()
    var ops by remember(key) { mutableStateOf<JSONObject?>(null) }
    var network by remember(key) { mutableStateOf<JSONObject?>(null) }
    var background by remember(key) { mutableStateOf<JSONObject?>(null) }
    var pending by remember(key) { mutableStateOf(true) }
    var failed by remember(key) { mutableStateOf<Restriction?>(null) }
    var asking by remember(key) { mutableStateOf<Pair<Restriction, Boolean>?>(null) }

    suspend fun load() {
        ops = controller.appAccess(key, "ops", OPS)
        network = controller.appAccess(key, "network")
        background = controller.background(key)
    }

    LaunchedEffect(key, monitor.running) {
        load()
        pending = false
    }

    fun reload() {
        if (pending) return
        pending = true
        failed = null
        scope.launch {
            load()
            pending = false
        }
    }

    fun run(item: Restriction, undo: Boolean) {
        if (pending) return
        pending = true
        failed = null
        scope.launch {
            val result = when (item) {
                Restriction.NETWORK -> controller.appAccess(key, if (undo) item.undo else item.limit)
                Restriction.BACKGROUND -> controller.background(key, if (undo) item.undo else item.limit)
                else -> controller.appAccess(key, if (undo) item.undo else item.limit, item.op.orEmpty())
            }
            if (notApplied(result)) failed = item
            load()
            pending = false
        }
    }

    val readings = Restrictions.of(ops, network, background)
    val restricted = Restrictions.restricted(readings)
    val wholeLock = listOf(ops, network, background).mapNotNull { it?.optString("lock")?.takeIf(String::isNotEmpty) }
        .firstOrNull { it == "monitor" || it == "timeout" }

    SubScreen(stringResource(R.string.restrictions_title), onBack) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp)) {
            Text(labels.label(key), Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.primary)
            key.pkg?.let {
                Text(it, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = Ink.secondary)
            }
            Spacer(Modifier.height(16.dp))
            Card {
                Restriction.entries.forEachIndexed { index, item ->
                    if (index > 0) InsetDivider()
                    val reading = readings[item] ?: RestrictionReading(RestrictionState.UNKNOWN)
                    val shown = reading.state == RestrictionState.RESTRICTED
                    // Limited, but not by this app: shown as such, and not offered as something to lift.
                    val subtitle = if (reading.state == RestrictionState.RESTRICTED && !reading.owned)
                        R.string.restriction_state_limited_elsewhere else restrictionState(reading)
                    // Only what this app may change is a switch; anything else still says what the phone says.
                    val open = !pending && (reading.canLimit || reading.canUndo)
                    ListRow(stringResource(restrictionName(item)),
                        subtitle = stringResource(subtitle),
                        leading = { IconTile(restrictionIcon(item)) },
                        onClick = if (open) ({ asking = item to shown }) else null) {
                        if (open) MingjiSwitch(shown, enabled = !pending) { want ->
                            asking = item to want.not()
                        } else TrailingValue(stringResource(R.string.access_read_only))
                    }
                }
            }
            GroupFooter(stringResource(R.string.restrictions_note))
            if (restricted > 0) GroupFooter(stringResource(R.string.restrictions_count, restricted))
            when {
                pending -> GroupFooter(stringResource(if (ops == null) R.string.access_reading else R.string.access_applying))
                wholeLock == "timeout" -> Feedback(stringResource(R.string.access_timeout), ::reload)
                wholeLock == "monitor" -> GroupFooter(stringResource(R.string.background_needs_monitor))
                failed != null -> {
                    val item = failed
                    if (item != null) GroupFooter(stringResource(R.string.restrictions_failed,
                        stringResource(restrictionName(item)), labels.label(key)), warning = true)
                }
            }
        }
    }

    asking?.let { (item, undo) ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(stringResource(if (undo) R.string.restriction_undo_title else R.string.restriction_limit_title,
                labels.label(key))) },
            text = {
                Text(stringResource(if (undo) R.string.restriction_undo_body else R.string.restriction_limit_body,
                    stringResource(restrictionName(item))),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            },
            confirmButton = {
                TextButton(onClick = { asking = null; run(item, undo) }) {
                    Text(stringResource(if (undo) R.string.action_restore else R.string.action_confirm_change),
                        color = if (undo) MaterialTheme.colorScheme.onSurface else StatusWarning)
                }
            },
            dismissButton = {
                TextButton(onClick = { asking = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}

private fun restrictionName(item: Restriction): Int = when (item) {
    Restriction.NETWORK -> R.string.restriction_network
    Restriction.BACKGROUND -> R.string.restriction_background
    Restriction.WAKE -> R.string.restriction_wake
    Restriction.NOTIFICATION -> R.string.restriction_notification
    Restriction.OVERLAY -> R.string.restriction_overlay
}

private fun restrictionIcon(item: Restriction): ImageVector = when (item) {
    Restriction.NETWORK -> MingjiIcons.Network
    Restriction.BACKGROUND -> MingjiIcons.Snowflake
    Restriction.WAKE -> MingjiIcons.Bolt
    Restriction.NOTIFICATION -> MingjiIcons.Notifications
    Restriction.OVERLAY -> MingjiIcons.Layers
}

private fun restrictionState(reading: RestrictionReading): Int = when (reading.state) {
    RestrictionState.AVAILABLE -> R.string.restriction_state_available
    RestrictionState.RESTRICTED -> R.string.restriction_state_restricted
    RestrictionState.LOCKED -> R.string.restriction_state_locked
    RestrictionState.UNPERMITTED -> R.string.restriction_state_unpermitted
    RestrictionState.UNSUPPORTED -> R.string.restriction_state_unsupported
    RestrictionState.UNKNOWN -> R.string.access_unknown
}

/** Did the phone refuse the change? A whole-answer lock counts, and so does any name in `failed`. */
private fun notApplied(result: JSONObject?): Boolean {
    if (result == null) return true
    if (result.optString("lock").isNotEmpty()) return true
    return when (val failed = result.opt("failed")) {
        is JSONArray -> failed.length() > 0
        is Boolean -> failed
        else -> false
    }
}

/** The three ops read in one call; the two other restrictions have their own answers. */
private const val OPS = "WAKE_LOCK,POST_NOTIFICATION,SYSTEM_ALERT_WINDOW"
