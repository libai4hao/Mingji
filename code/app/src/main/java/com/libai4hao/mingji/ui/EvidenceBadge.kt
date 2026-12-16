// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.Evidence
import com.libai4hao.mingji.ui.theme.Ink

/** How firmly a record or a number stands, in one word, beside it. */
@Composable
fun EvidenceBadge(evidence: Evidence, modifier: Modifier = Modifier) {
    Box(modifier.padding(top = 4.dp)) { Badge(evidenceLabel(evidence), Ink.tertiary) }
}

@Composable
fun evidenceLabel(evidence: Evidence): String = stringResource(
    when (evidence) {
        Evidence.REPORTED -> R.string.evidence_reported
        Evidence.INFERRED -> R.string.evidence_inferred
        Evidence.PARTIAL -> R.string.evidence_partial
        Evidence.UNOBSERVED -> R.string.evidence_unobserved
    }
)
