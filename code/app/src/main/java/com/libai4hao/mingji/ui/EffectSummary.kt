// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AfterAction
import com.libai4hao.mingji.ui.theme.StatusWarning

/**
 * What was observed after each limiting change still in effect: as counts and only as counts. A
 * verdict appears only when monitoring covered enough of both windows; "not observed" never comes
 * from a stretch nobody watched.
 */
@Composable
internal fun EffectBlock(effects: List<AfterAction.Effect>, modifier: Modifier = Modifier, heading: Boolean = true) {
    if (effects.isEmpty()) return
    Column(modifier) {
        if (heading) {
            GroupTitle(stringResource(R.string.effect_section), Modifier.padding(top = 24.dp))
            Text(stringResource(R.string.effect_section_intro),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 8.dp))
        }
        effects.forEach { e ->
            Column(Modifier.padding(vertical = 8.dp)) {
                val name = changeName(e.change.action)
                val target = e.target?.let { " · " + it.substringAfterLast('/').ifEmpty { it } }
                Text(name + target.orEmpty(), style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground)
                Text(verdictText(e), style = MaterialTheme.typography.bodyMedium,
                    color = when (e.status) {
                        AfterAction.Status.OBSERVED -> when (e.verdict) {
                            AfterAction.Verdict.STILL, AfterAction.Verdict.ELEVATED -> StatusWarning
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        AfterAction.Status.NO_COVERAGE -> StatusWarning
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }, modifier = Modifier.padding(top = 2.dp))
                Text(stringResource(R.string.effect_counts, e.before.primary(e.rule.measure), e.after.primary(e.rule.measure)) +
                    if (e.partial) " · " + stringResource(R.string.effect_partial) else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

@Composable
private fun verdictText(e: AfterAction.Effect): String = when (e.status) {
    AfterAction.Status.OBSERVED -> when (e.verdict) {
        AfterAction.Verdict.ABSENT -> stringResource(R.string.effect_absent)
        AfterAction.Verdict.STILL -> stringResource(R.string.effect_still, e.after.primary(e.rule.measure))
        AfterAction.Verdict.ELEVATED -> stringResource(R.string.effect_elevated)
        AfterAction.Verdict.NONE -> ""
    }
    AfterAction.Status.NEED_MORE -> stringResource(R.string.effect_need_more)
    AfterAction.Status.NO_COVERAGE -> stringResource(R.string.effect_no_coverage)
    AfterAction.Status.BASELINE -> stringResource(R.string.effect_baseline)
}