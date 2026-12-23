// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.MonitorController.Range
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppKey
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Choose a range, then where to save: the record of that range as a zip of CSV files (see LogExport). */
@Composable
fun ExportScreen(controller: MonitorController, labels: AppLabels, onBack: () -> Unit,
                 only: AppKey? = null) {
    val state by controller.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // A range by name; ALL stands for every record kept.
    var choice by rememberSaveable { mutableStateOf(state.range.name) }
    // Complete archive by default; a shareable copy removes what a problem report should not carry.
    var mode by rememberSaveable { mutableStateOf(com.libai4hao.mingji.data.ExportMode.ARCHIVE.name) }
    val exportMode = com.libai4hao.mingji.data.ExportMode.valueOf(mode)
    // An export runs in this page's scope, so it dies with the page: the flag is not saved, or a
    // killed process would come back with the button stuck on its progress state.
    var busy by remember { mutableStateOf(false) }
    var outcome by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val choices = Range.entries.map { it.name } + ALL
    // A choice saved by a build that named the ranges differently falls back to the current one.
    val chosenRange = Range.entries.firstOrNull { it.name == choice } ?: state.range
    val rangeText = if (choice == ALL) stringResource(R.string.export_range_all) else rangeLabel(chosenRange, state.session)
    val readme = (if (exportMode == com.libai4hao.mingji.data.ExportMode.SHAREABLE) stringResource(R.string.export_readme_shareable) + "\n\n" else "") +
        stringResource(R.string.export_readme, rangeText,
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())) +
        if (only != null) "\n" + stringResource(R.string.export_readme_app) else ""

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        outcome = null
        scope.launch {
            outcome = controller.export(uri, if (choice == ALL) null else chosenRange, readme, labels::label, { prefix, id ->
                resourceText(context, prefix, id)
            }, only, exportMode)
            busy = false
        }
    }

    SubScreen(stringResource(if (only == null) R.string.settings_export else R.string.export_app), onBack) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).selectableGroup(), contentPadding = PaddingValues(16.dp)) {
            only?.let { app ->
                item {
                    Text(labels.label(app), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(start = 4.dp, bottom = 12.dp))
                }
            }
            item {
                Card {
                    choices.forEachIndexed { index, value ->
                        if (index > 0) InsetDivider(start = 16.dp)
                        SelectionRow(
                            if (value == ALL) stringResource(R.string.export_range_all) else rangeLabel(Range.valueOf(value), state.session),
                            selected = choice == value
                        ) { choice = value; outcome = null }
                    }
                }
            }
            item {
                GroupTitle(stringResource(R.string.export_mode_title), Modifier.padding(top = 20.dp))
                Card {
                    com.libai4hao.mingji.data.ExportMode.entries.forEachIndexed { index, value ->
                        if (index > 0) InsetDivider(start = 16.dp)
                        SelectionRow(
                            if (value == com.libai4hao.mingji.data.ExportMode.ARCHIVE) stringResource(R.string.export_mode_archive)
                            else stringResource(R.string.export_mode_share),
                            selected = exportMode == value
                        ) { mode = value.name; outcome = null }
                        Text(
                            stringResource(if (value == com.libai4hao.mingji.data.ExportMode.ARCHIVE) R.string.export_mode_archive_desc
                            else R.string.export_mode_share_desc),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 48.dp, end = 16.dp, bottom = 12.dp)
                        )
                    }
                }
            }
            item {
                PrimaryButton(stringResource(R.string.action_export), busy = busy) {
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                    val app = only?.pkg?.let { "-$it" }.orEmpty()
                    val suffix = if (exportMode == com.libai4hao.mingji.data.ExportMode.SHAREABLE) "-share" else ""
                    save.launch("mingji$app-$stamp-${choice.lowercase()}$suffix.zip")
                }
            }
            outcome?.let { ok ->
                item {
                    Text(stringResource(if (ok) R.string.export_done else R.string.export_failed),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            }
        }
    }
}

private const val ALL = "ALL"
