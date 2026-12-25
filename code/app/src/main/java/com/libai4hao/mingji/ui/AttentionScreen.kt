// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.AppSummary
import com.libai4hao.mingji.ui.theme.Ink

/** The apps behind one attention item, most affected first; items marked as expected are folded below. */
@Composable
fun AttentionScreen(controller: MonitorController, labels: AppLabels, id: String, onBack: () -> Unit, onOpenApp: (AppKey) -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    val ledger = state.summary ?: state.ledger
    val byKey = ledger?.apps.orEmpty().associateBy { it.key }
    val apps = ledger?.attention?.firstOrNull { it.id == id }?.apps.orEmpty().mapNotNull { byKey[it] }
    val expected = ledger?.expected?.firstOrNull { it.id == id }?.apps.orEmpty().mapNotNull { byKey[it] }
    // The app whose mark is being changed: (app, item, marking); null when no dialog is open.
    var asking by remember { mutableStateOf<Triple<AppSummary, String, Boolean>?>(null) }

    val rule = attentionRule(id)
    SubScreen(attentionName(id), onBack) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp)
        ) {
            rule?.let { rule ->
                item {
                    Text(rule, style = MaterialTheme.typography.bodySmall, color = Ink.secondary,
                        modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 12.dp))
                }
            }
            item {
                Text(stringResource(R.string.attention_manage_hint), style = MaterialTheme.typography.bodySmall, color = Ink.secondary,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 12.dp))
            }
            if (apps.isEmpty() && expected.isEmpty()) {
                item { EmptyCard(stringResource(R.string.attention_none)) }
            } else if (apps.isEmpty()) {
                item { EmptyCard(stringResource(R.string.attention_empty_but_expected)) }
            } else item {
                Card {
                    apps.forEachIndexed { index, app ->
                        if (index > 0) InsetDivider(start = TIME_COLUMN_WIDTH + 60.dp)
                        // Counts only; when and how is on the app's own page.
                        AppRow(app, labels, onClick = { onOpenApp(app.key) }, trailing = {
                            TextButton(onClick = { asking = Triple(app, id, true) }) {
                                Text(stringResource(R.string.expect_mark), style = MaterialTheme.typography.labelMedium)
                            }
                        })
                    }
                }
            }
            if (expected.isNotEmpty()) {
                item(key = "expected-head") {
                    GroupTitle(stringResource(R.string.attention_expected_section), Modifier.padding(top = 24.dp))
                }
                item(key = "expected") {
                    Card {
                        expected.forEachIndexed { index, app ->
                            if (index > 0) InsetDivider(start = TIME_COLUMN_WIDTH + 60.dp)
                            AppRow(app, labels, onClick = { onOpenApp(app.key) }, trailing = {
                                TextButton(onClick = { asking = Triple(app, id, false) }) {
                                    Text(stringResource(R.string.expect_unmark), style = MaterialTheme.typography.labelMedium)
                                }
                            })
                        }
                    }
                }
            }
        }
    }
    asking?.let { (app, item, mark) ->
        ExpectationDialog(controller, app.key, item, mark) { asking = null }
    }
}