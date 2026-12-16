// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.R
import com.libai4hao.mingji.adb.AirModePairingManager.PairingState
import com.libai4hao.mingji.adb.AirModePairingManager.PairingTrustState
import com.libai4hao.mingji.ui.icons.MingjiIcons
import com.libai4hao.mingji.ui.theme.AppShapes
import com.libai4hao.mingji.ui.theme.Ink

/** The window a Quick Settings tile opens over the system's pairing dialog. */
@Composable
internal fun PairingTilePanel(controller: MonitorController, onClose: () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    val done = state.trust == PairingTrustState.PAIRED && state.pairingState != PairingState.PAIRING &&
        state.pairingState != PairingState.CONNECTING && state.pairingFailure == null
    LaunchedEffect(done) {
        if (done) {
            kotlinx.coroutines.delay(CLOSE_DELAY_MS)
            onClose()
        }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Surface(
            Modifier.widthIn(max = 360.dp).fillMaxWidth(),
            shape = AppShapes.Large,
            color = MaterialTheme.colorScheme.surfaceBright,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 8.dp
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 12.dp)) {
                // Mingji's own mark and name, so the window over the system dialog is plainly ours.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    rememberAppIcon()?.let { Image(it, null, Modifier.size(24.dp).clip(AppShapes.Small)) }
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.pairing_tile_label), style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium, color = Ink.primary, modifier = Modifier.weight(1f))
                    IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                        Icon(MingjiIcons.Close, stringResource(R.string.action_close), Modifier.size(18.dp), tint = Ink.secondary)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Box(Modifier.padding(end = 8.dp)) { PairingCodePad(controller) }
            }
        }
    }
}

/** The launcher icon as a bitmap, for the places Mingji signs its own UI. */
@Composable
internal fun rememberAppIcon(): ImageBitmap? {
    val context = LocalContext.current
    return remember {
        runCatching { context.packageManager.getApplicationIcon(context.packageName).toBitmap(192, 192).asImageBitmap() }
            .getOrNull()
    }
}

/** Long enough to see the success mark before the window goes. */
private const val CLOSE_DELAY_MS = 1_600L
