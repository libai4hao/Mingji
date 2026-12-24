// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.R
import com.libai4hao.mingji.ui.theme.StatusWarning

/**
 * What changed for an app after an update, from the system's declared permissions and the local
 * records around the update. "Not enough coverage" replaces any claim when the baseline is thin.
 */
@Composable
internal fun UpdateBlock(updates: List<MonitorController.AppUpdate>) {
    Column(Modifier.padding(top = 16.dp)) {
        GroupTitle(stringResource(R.string.update_section))
        Card {
            Column(Modifier.padding(16.dp)) {
                updates.forEachIndexed { index, u ->
                    if (index > 0) {
                        InsetDivider()
                    }
                    val note = u.note
                    val observed = u.observed
                    Text(
                        if (observed.downgrade) stringResource(R.string.update_downgrade, note.fromVersion?.toString() ?: "?", note.toVersion.toString())
                        else stringResource(R.string.update_version, note.fromVersion?.toString() ?: "?", note.toVersion.toString()),
                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface
                    )
                    // Composable names are read here, outside the list builder.
                    val newCats = observed.newCategories.map { categoryName(it) }.joinToString(", ")
                    val newBg = observed.newBackground.map { categoryName(it) }.joinToString(", ")
                    val baselineLine = stringResource(R.string.update_baseline_insufficient)
                    val lines = buildList {
                        if (observed.addedPermissions.isNotEmpty()) add(stringResource(R.string.update_added_permissions,
                            observed.addedPermissions.joinToString(", ") { it.substringAfterLast('.') }))
                        if (observed.baselineInsufficient) add(baselineLine)
                        else {
                            if (observed.newCategories.isNotEmpty()) add(stringResource(R.string.update_new_access, newCats))
                            if (observed.newBackground.isNotEmpty()) add(stringResource(R.string.update_new_background, newBg))
                            if (observed.newDomains.isNotEmpty()) add(stringResource(R.string.update_new_domains,
                                observed.newDomains.take(5).joinToString(", ")))
                            else if (!observed.dnsRecordedAfter) add(stringResource(R.string.update_dns_off))
                            if (observed.addedPermissions.isEmpty() && observed.newCategories.isEmpty() &&
                                observed.newBackground.isEmpty() && observed.newDomains.isEmpty()) add(stringResource(R.string.update_no_changes))
                        }
                    }
                    lines.forEach { line ->
                        Text(line, style = MaterialTheme.typography.bodyMedium,
                            color = if (line == baselineLine) StatusWarning else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                }
                Text(stringResource(R.string.update_source_note), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
            }
        }
    }
}