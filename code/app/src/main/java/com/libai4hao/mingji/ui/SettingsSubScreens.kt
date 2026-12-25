// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.AppLanguage
import com.libai4hao.mingji.AppPreferences
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.R
import com.libai4hao.mingji.ThemeMode
import com.libai4hao.mingji.data.AppList
import com.libai4hao.mingji.data.AppSort
import com.libai4hao.mingji.data.CollectionProfile
import com.libai4hao.mingji.ui.icons.MingjiIcons

/**
 * The setting pages reached from the list: appearance, language, sort order, the spool size,
 * and the list of sessions.
 */
@Composable
fun ThemeScreen(preferences: AppPreferences, onBack: () -> Unit) {
    val mode by preferences.themeMode.collectAsStateWithLifecycle()
    SubScreen(stringResource(R.string.section_appearance), onBack) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).selectableGroup(), contentPadding = PaddingValues(16.dp)) {
            item {
                Card {
                    ThemeMode.entries.forEachIndexed { index, value ->
                        if (index > 0) InsetDivider(start = 16.dp)
                        SelectionRow(themeLabel(value), selected = mode == value) { preferences.setThemeMode(value) }
                    }
                }
            }
        }
    }
}

@Composable
fun LanguageScreen(preferences: AppPreferences, onBack: () -> Unit) {
    // The activity is recreated after a change, so the current value is read on each composition.
    val current = preferences.language
    SubScreen(stringResource(R.string.settings_language), onBack) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).selectableGroup(), contentPadding = PaddingValues(16.dp)) {
            item {
                Card {
                    AppLanguage.entries.forEachIndexed { index, value ->
                        if (index > 0) InsetDivider(start = 16.dp)
                        SelectionRow(languageLabel(value), selected = current == value) {
                            if (current != value) preferences.setLanguage(value)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppSortScreen(preferences: AppPreferences, onBack: () -> Unit) {
    val sorts by preferences.appSorts.collectAsStateWithLifecycle()
    SubScreen(stringResource(R.string.apps_sort_title), onBack) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AppList.entries.forEach { list ->
                item(key = list.name) {
                    GroupTitle(stringResource(list.label))
                    Card {
                        Column(Modifier.selectableGroup()) {
                            AppSort.entries.forEachIndexed { index, sort ->
                                if (index > 0) InsetDivider(start = 16.dp)
                                val label = stringResource(sort.label)
                                val title = if (sort == AppSort.NAME) label
                                else stringResource(R.string.apps_sort_time_option, stringResource(list.timeLabel), label)
                                SelectionRow(title, selected = sorts.getValue(list) == sort) { preferences.setAppSort(list, sort) }
                            }
                        }
                    }
                }
            }
            item { GroupFooter(stringResource(R.string.apps_sort_desc)) }
        }
    }
}

/** Spool limits offered in Settings, in MB; 0 keeps everything until storage runs low. */
val SPOOL_CHOICES = listOf(256, 1024, 2048, 0)

@Composable
fun spoolLabel(mb: Int): String = when {
    mb == 0 -> stringResource(R.string.spool_unlimited)
    mb >= 1024 -> "${mb / 1024} GB"
    else -> "$mb MB"
}

@Composable
internal fun profileLabel(profile: CollectionProfile): String = stringResource(
    when (profile) {
        CollectionProfile.SAVER -> R.string.profile_saver
        CollectionProfile.STANDARD -> R.string.profile_standard
        CollectionProfile.FULL -> R.string.profile_full
    }
)

/** The collection profile: what the monitor collects, and what the chosen one leaves out. */
@Composable
fun ProfileScreen(controller: MonitorController, onBack: () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    SubScreen(stringResource(R.string.settings_profile), onBack) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).selectableGroup(), contentPadding = PaddingValues(16.dp)) {
            item {
                Card {
                    CollectionProfile.entries.forEachIndexed { index, profile ->
                        if (index > 0) InsetDivider(start = 16.dp)
                        SelectionRow(profileLabel(profile), selected = state.profile == profile) { controller.setProfile(profile) }
                    }
                }
            }
            item {
                Text(stringResource(R.string.profile_note), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            }
            val missing = when (state.profile) {
                CollectionProfile.SAVER -> R.string.profile_saver_missing
                CollectionProfile.STANDARD -> R.string.profile_standard_missing
                CollectionProfile.FULL -> null
            }
            if (missing != null) item {
                Text(stringResource(missing), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
        }
    }
}

@Composable
fun SpoolScreen(controller: MonitorController, onBack: () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    SubScreen(stringResource(R.string.settings_spool), onBack) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).selectableGroup(), contentPadding = PaddingValues(16.dp)) {
            item {
                Card {
                    SPOOL_CHOICES.forEachIndexed { index, mb ->
                        if (index > 0) InsetDivider(start = 16.dp)
                        SelectionRow(spoolLabel(mb), selected = state.spoolLimitMb == mb) { controller.setSpoolLimit(mb) }
                    }
                }
            }
            item {
                Text(stringResource(R.string.spool_note), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            }
        }
    }
}

/** Every monitoring session; choosing one shows its report. */
@Composable
fun SessionsScreen(controller: MonitorController, onBack: () -> Unit, onChosen: () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    val sessions by androidx.compose.runtime.produceState<List<MonitorController.SessionView>?>(null, state.summary ?: state.ledger) {
        value = controller.sessions()
    }
    SubScreen(stringResource(R.string.settings_sessions), onBack) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp)) {
            val list = sessions
            if (list != null && list.isEmpty()) item { EmptyCard(stringResource(R.string.sessions_empty)) }
            if (!list.isNullOrEmpty()) item {
                Card {
                    list.forEachIndexed { index, s ->
                        if (index > 0) InsetDivider()
                        ListRow(
                            title = sessionSpan(s.session.start, s.session.end),
                            subtitle = listOfNotNull(
                                stringResource(R.string.session_coverage, formatDuration(s.coverage.coveredMs)),
                                s.coverage.interruptions.takeIf { it > 0 }?.let {
                                    pluralStringResource(R.plurals.interruptions, it, formatCount(it.toLong()))
                                },
                                s.coverage.lostEvents.takeIf { it > 0 }?.let {
                                    pluralStringResource(R.plurals.lost_records, it.toInt(), formatCount(it))
                                },
                                s.coverage.traceGaps.takeIf { it > 0 }?.let {
                                    pluralStringResource(R.plurals.trace_gaps, it, formatCount(it.toLong()))
                                },
                                s.coverage.procGaps.takeIf { it > 0 }?.let {
                                    pluralStringResource(R.plurals.proc_gaps, it, formatCount(it.toLong()))
                                },
                                if (s.coverage.partialTrace) stringResource(R.string.session_partial_trace) else null
                            ).joinToString(" · "),
                            leading = { IconTile(MingjiIcons.History) },
                            onClick = { controller.selectSession(s.session.id); onChosen() }
                        ) { Chevron() }
                    }
                }
            }
        }
    }
}

@Composable
internal fun themeLabel(mode: ThemeMode): String = stringResource(
    when (mode) {
        ThemeMode.SYSTEM -> R.string.theme_system
        ThemeMode.LIGHT -> R.string.theme_light
        ThemeMode.DARK -> R.string.theme_dark
    }
)

@Composable
internal fun languageLabel(language: AppLanguage): String = stringResource(
    when (language) {
        AppLanguage.SYSTEM -> R.string.language_system
        AppLanguage.SIMPLIFIED_CHINESE -> R.string.language_zh
        AppLanguage.ENGLISH -> R.string.language_en
    }
)
