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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.ui.icons.MingjiIcons
import com.libai4hao.mingji.ui.theme.Ink
import com.libai4hao.mingji.ui.theme.StatusWarning
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * How one app may run in the background, through Android's own controls: whether it runs now (with
 * force-stop), its standby bucket, and its battery-optimization exemption. Every value is read back
 * from the system; a change made here is recorded so it can be put back as it was.
 */
@Composable
internal fun AppBackgroundScreen(controller: MonitorController, labels: AppLabels, key: AppKey, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val monitor by controller.state.collectAsStateWithLifecycle()
    var state by remember(key) { mutableStateOf<JSONObject?>(null) }
    var pending by remember(key) { mutableStateOf(true) }
    var failed by remember(key) { mutableStateOf<String?>(null) }
    var askStop by remember(key) { mutableStateOf(false) }
    // Each change asks first.
    var asking by remember(key) { mutableStateOf<String?>(null) }
    fun run(action: String) {
        if (pending) return
        pending = true
        failed = null
        scope.launch {
            val result = controller.background(key, action)
            state = result
            if (result == null || result.optBoolean("failed")) failed = action
            pending = false
        }
    }
    // Reads again, after a read that failed or gave no answer in time.
    fun reload() {
        if (pending) return
        pending = true
        failed = null
        scope.launch {
            state = controller.background(key)
            pending = false
        }
    }
    LaunchedEffect(key, monitor.running) {
        state = controller.background(key)
        pending = false
    }
    val current = state
    val lock = current?.optString("lock").orEmpty()
    val editable = lock.isEmpty() && current != null
    val running = current?.takeIf { it.has("running") && !it.isNull("running") }?.optBoolean("running")
    val bucket = current?.takeIf { it.has("bucket") && !it.isNull("bucket") }?.optInt("bucket")
    val bucketOwned = current?.optBoolean("bucketOwned") == true
    val battery = current?.optString("battery").orEmpty()
    val batteryOwned = current?.optBoolean("batteryOwned") == true

    SubScreen(stringResource(R.string.background_title), onBack) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp)) {
            Text(labels.label(key), Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.primary)
            key.pkg?.let {
                Text(it, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = Ink.secondary)
            }
            Spacer(Modifier.height(16.dp))
            if (current != null && lock != "monitor" && lock != "timeout") {
                Card {
                    ListRow(stringResource(R.string.background_running),
                        leading = { IconTile(MingjiIcons.Activity) }) {
                        TrailingValue(stringResource(when (running) {
                            true -> R.string.background_running_yes
                            false -> R.string.background_running_no
                            null -> R.string.background_unreadable
                        }))
                    }
                    if (editable && running != false) {
                        InsetDivider()
                        ListRow(stringResource(R.string.action_force_stop), leading = { IconTile(MingjiIcons.Ban) },
                            onClick = if (!pending) ({ askStop = true }) else null)
                    }
                }
                GroupFooter(stringResource(R.string.background_force_stop_desc))

                Spacer(Modifier.height(16.dp))
                val restricted = bucket == RESTRICTED_BUCKET
                // A restriction set elsewhere is shown, not lifted: only what was set here is put back.
                // An app the system has never used sits below restricted already, so restricting it would
                // raise its standing; the row stays read-only there.
                val bucketEditable = editable && bucket != null && bucket >= ACTIVE_BUCKET && bucket <= RESTRICTED_BUCKET &&
                    (!restricted || bucketOwned)
                Card {
                    ListRow(stringResource(R.string.background_restrict),
                        subtitle = stringResource(R.string.background_bucket_now, bucketName(bucket)),
                        leading = { IconTile(MingjiIcons.Snowflake) },
                        onClick = if (bucketEditable && !pending) ({ asking = if (restricted) "bucketRestore" else "bucketRestrict" }) else null) {
                        if (bucketEditable) MingjiSwitch(restricted, enabled = !pending) {
                            asking = if (it) "bucketRestrict" else "bucketRestore"
                        } else TrailingValue(stringResource(R.string.access_read_only))
                    }
                }
                GroupFooter(stringResource(R.string.background_restrict_desc))

                Spacer(Modifier.height(16.dp))
                val exempt = battery == "user" || battery == "system"
                val batteryEditable = editable && (battery == "user" || (battery == "none" && batteryOwned))
                Card {
                    ListRow(stringResource(R.string.background_battery_exempt),
                        subtitle = stringResource(when (battery) {
                            "system" -> R.string.background_battery_system
                            "user" -> R.string.background_battery_user
                            "none" -> R.string.background_battery_none
                            else -> R.string.background_unreadable
                        }),
                        leading = { IconTile(MingjiIcons.Bolt) },
                        onClick = if (batteryEditable && !pending) ({ asking = if (exempt) "batteryRemove" else "batteryRestore" }) else null) {
                        if (batteryEditable) MingjiSwitch(exempt, enabled = !pending) {
                            asking = if (it) "batteryRestore" else "batteryRemove"
                        } else TrailingValue(stringResource(R.string.access_read_only))
                    }
                }
                GroupFooter(stringResource(R.string.background_battery_desc))
            }
            when {
                pending -> GroupFooter(stringResource(if (current == null) R.string.access_reading else R.string.access_applying))
                current == null -> Feedback(stringResource(R.string.access_unknown), ::reload)
                lock == "timeout" -> Feedback(stringResource(R.string.access_timeout), ::reload)
                lock == "monitor" -> GroupFooter(stringResource(R.string.background_needs_monitor))
                lock.isNotEmpty() -> GroupFooter(stringResource(when (lock) {
                    "shared" -> R.string.access_lock_shared
                    "protected" -> R.string.access_lock_protected
                    else -> R.string.access_unknown
                }))
                failed != null -> GroupFooter(stringResource(R.string.background_failed), warning = true)
            }
        }
    }
    asking?.let { action ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(stringResource(when (action) {
                "bucketRestrict" -> R.string.confirm_bucket_restrict
                "bucketRestore" -> R.string.confirm_bucket_restore
                "batteryRemove" -> R.string.confirm_battery_remove
                else -> R.string.confirm_battery_restore
            })) },
            text = {
                Text(stringResource(R.string.confirm_background_body, labels.label(key)), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            },
            confirmButton = {
                TextButton(onClick = { asking = null; run(action) }) {
                    Text(stringResource(if (action.endsWith("Restore")) R.string.action_restore else R.string.action_confirm_change))
                }
            },
            dismissButton = {
                TextButton(onClick = { asking = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
    if (askStop) AlertDialog(
        onDismissRequest = { askStop = false },
        title = { Text(stringResource(R.string.confirm_force_stop_title, labels.label(key))) },
        text = {
            Text(stringResource(R.string.confirm_force_stop_body), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        confirmButton = {
            TextButton(onClick = { askStop = false; run("forceStop") }) {
                Text(stringResource(R.string.action_force_stop), color = StatusWarning)
            }
        },
        dismissButton = {
            TextButton(onClick = { askStop = false }) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@Composable
private fun bucketName(bucket: Int?): String = stringResource(when {
    bucket == null -> R.string.background_unreadable
    bucket < ACTIVE_BUCKET -> R.string.bucket_exempted
    bucket <= 10 -> R.string.bucket_active
    bucket <= 20 -> R.string.bucket_working_set
    bucket <= 30 -> R.string.bucket_frequent
    bucket <= 40 -> R.string.bucket_rare
    bucket == RESTRICTED_BUCKET -> R.string.bucket_restricted
    else -> R.string.bucket_never
})

private const val ACTIVE_BUCKET = 10
private const val RESTRICTED_BUCKET = 45
