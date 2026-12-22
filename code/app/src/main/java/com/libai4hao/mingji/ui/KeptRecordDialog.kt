// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.libai4hao.mingji.R

/**
 * Told once after a downgrade set a newer database aside: the old record is still on the phone, in
 * [keptName], and the list starting empty is not lost data.
 */
@Composable
fun KeptRecordDialog(keptName: String, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(stringResource(R.string.kept_record_title), style = MaterialTheme.typography.titleMedium) },
        text = { Text(stringResource(R.string.kept_record_message, keptName), style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) }
        }
    )
}