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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.SpecialAccess
import com.libai4hao.mingji.data.SpecialAccessApp
import com.libai4hao.mingji.data.SpecialAccessOp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Who holds each special access the phone answers for — overlay, settings, all files, usage — as the
 * system reports it. The page changes nothing: these are granted in the system's own settings.
 */
@Composable
internal fun SpecialAccessScreen(controller: MonitorController, labels: AppLabels, onBack: () -> Unit) {
    val monitor by controller.state.collectAsStateWithLifecycle()
    var answer by remember { mutableStateOf<JSONObject?>(null) }
    var pending by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(monitor.running, attempt) {
        pending = true
        answer = controller.specialAccess()
        pending = false
    }
    val report = remember(answer) { SpecialAccess.parse(answer) }
    var onlyInstalled by rememberSaveable { mutableStateOf(false) }
    // The phone's own services hold most of these; leaving them out shows the apps a person installed.
    val held = remember(report, onlyInstalled) { report.ops.map { op -> op to shown(op, onlyInstalled) } }
    val keys = remember(report) { report.ops.flatMap { op -> (op.allowed + op.off).map { it.key } }.distinct() }
    val names by produceState(emptyMap<AppKey, String>(), keys, labels) {
        value = withContext(Dispatchers.IO) { keys.associateWith { labels.label(it) } }
    }
    val lock = answer?.optString("lock").takeIf { answer?.has("apps") != true }.orEmpty()
    SubScreen(stringResource(R.string.special_access_title), onBack) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp)
        ) {
            item(key = "intro") { GroupFooter(stringResource(R.string.special_access_intro)) }
            when {
                pending -> item(key = "reading") { GroupFooter(stringResource(R.string.special_access_reading)) }
                lock == "monitor" -> item(key = "monitor") {
                    Feedback(stringResource(R.string.special_access_needs_monitor)) { attempt++ }
                }
                lock.isNotEmpty() -> item(key = "unknown") {
                    Feedback(stringResource(if (lock == "timeout") R.string.special_access_timeout
                        else R.string.access_unknown)) { attempt++ }
                }
                report.empty -> item(key = "empty") { EmptyCard(stringResource(R.string.special_access_empty)) }
                else -> {
                    item(key = "filter") {
                        Segmented(
                            listOf(stringResource(R.string.special_access_all),
                                stringResource(R.string.special_access_installed)),
                            selected = if (onlyInstalled) 1 else 0,
                            onSelect = { onlyInstalled = it == 1 },
                            modifier = Modifier.fillMaxWidth(1f)
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                    held.forEach { (op, apps) ->
                        val (allowed, off) = apps
                        // The filter hides what the phone itself holds; an access nobody set keeps its heading
                        // so the page still answers for all four and says so in a line.
                        val unset = op.allowed.isEmpty() && op.off.isEmpty()
                        if (unset && onlyInstalled) return@forEach
                        item(key = "op:${op.op}") {
                            GroupTitle(stringResource(opLabel(op.op)), Modifier.padding(top = 16.dp),
                                trailing = { TrailingValue(stringResource(R.string.special_access_allowed_count, allowed.size)) })
                        }
                        if (unset) item(key = "unset:${op.op}") {
                            GroupFooter(stringResource(R.string.special_access_none))
                        }
                        itemsIndexed(allowed, key = { _, app -> "allowed:${op.op}:${app.key.pkg}" }) { index, app ->
                            CardSlice(first = index == 0, last = index == allowed.lastIndex) {
                                if (index > 0) InsetDivider()
                                val name = names[app.key] ?: app.key.pkg.orEmpty()
                                ListRow(name, subtitle = app.key.pkg?.takeIf { it != name },
                                    leading = { AppIcon(labels, app.key.pkg, LEADING_SIZE) })
                            }
                        }
                        if (off.isNotEmpty()) item(key = "off:${op.op}") {
                            GroupFooter(stringResource(R.string.special_access_off_note, off.size))
                        }
                    }
                    if (report.missing.isNotEmpty()) item(key = "missing") {
                        // Names of the accesses, in one line: the phone answered for none of them.
                        val missing = report.missing.map { stringResource(opLabel(it)) }.joinToString("、")
                        GroupFooter(stringResource(R.string.special_access_missing, missing))
                    }
                    item(key = "note") { GroupFooter(stringResource(R.string.special_access_note)) }
                }
            }
        }
    }
}

/** The apps of one access to show, split into those allowed it and those refused it. */
private fun shown(op: SpecialAccessOp, onlyInstalled: Boolean): Pair<List<SpecialAccessApp>, List<SpecialAccessApp>> {
    fun List<SpecialAccessApp>.keep() = if (onlyInstalled) filter { !it.system } else this
    return op.allowed.keep() to op.off.keep()
}

/** The page's name for each access; the app already names these ops elsewhere. */
private fun opLabel(op: String): Int = when (op) {
    "SYSTEM_ALERT_WINDOW" -> R.string.appop_overlay
    "WRITE_SETTINGS" -> R.string.appop_write_settings
    "MANAGE_EXTERNAL_STORAGE" -> R.string.appop_all_files
    "GET_USAGE_STATS" -> R.string.appop_usage_stats
    else -> R.string.access_unknown
}
