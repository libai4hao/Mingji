// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppKey
import kotlinx.coroutines.launch

/**
 * Confirms marking an attention item as matching expectations, or clearing the mark. The wording
 * says what is kept, so it is never taken for the monitoring whitelist that stops recording.
 */
@Composable
internal fun ExpectationDialog(controller: MonitorController, key: AppKey, item: String, mark: Boolean, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (mark) R.string.expect_mark_title else R.string.expect_unmark_title)) },
        text = { Text(stringResource(if (mark) R.string.expect_mark_body else R.string.expect_unmark_body)) },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    controller.setExpectation(key, item, mark)
                    onDismiss()
                }
            }) { Text(stringResource(if (mark) R.string.expect_mark else R.string.expect_unmark)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } }
    )
}