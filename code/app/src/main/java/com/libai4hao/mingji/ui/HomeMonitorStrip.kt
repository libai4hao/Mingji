// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.MonitorController.Busy
import com.libai4hao.mingji.R
import com.libai4hao.mingji.allowsEndAnyway
import com.libai4hao.mingji.data.Capability
import com.libai4hao.mingji.data.ObservationQuality
import com.libai4hao.mingji.data.ObservationQuality.Source
import com.libai4hao.mingji.ui.theme.AppShapes
import com.libai4hao.mingji.ui.theme.Ink
import com.libai4hao.mingji.ui.theme.StatusWarning

/**
 * The card that says where monitoring stands, with the figures and buttons that go inside it.
 */
/**
 * Where monitoring stands, as one card: a dot, the state or the running clock, and at the right the one
 * thing to do. Beneath, inside the card, what goes with the state ([detail]: the last hour's activity
 * while monitoring, the last session or what was covered otherwise), or [message], an error.
 */
@Composable
internal fun MonitorCapsule(
    tone: Color,
    live: Boolean,
    title: String,
    clock: String? = null,
    /** A ticking clock instead of a fixed one; only this slot recomposes every second. */
    clockContent: (@Composable () -> Unit)? = null,
    corner: (@Composable () -> Unit)? = null,
    message: String? = null,
    detail: (@Composable ColumnScope.() -> Unit)? = null
) {
    val hasClock = clock != null || clockContent != null
    Surface(
        shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().animateContentSize()
    ) {
        Column(Modifier.padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = if (detail != null || message != null) 14.dp else 8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(tone, live)
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (!hasClock) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (!hasClock) Ink.primary else Ink.secondary, maxLines = 1)
                if (hasClock) {
                    Spacer(Modifier.width(8.dp))
                    if (clockContent != null) clockContent() else if (clock != null) {
                        Text(clock, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold, color = Ink.primary, maxLines = 1)
                    }
                }
                Spacer(Modifier.weight(1f))
                corner?.invoke()
            }
            Column(Modifier.padding(end = 6.dp)) {
                if (message != null) {
                    Text(message, style = MaterialTheme.typography.bodySmall, color = StatusWarning, modifier = Modifier.padding(top = 6.dp))
                } else if (detail != null) {
                    Spacer(Modifier.height(8.dp))
                    detail()
                }
            }
        }
    }
}

/** A line of quiet figures, label then value: "Apps 66 · Records 340". */
@Composable
internal fun RowScope.Figures(figures: List<Pair<String, String>>) {
    val primary = Ink.primary
    val secondary = Ink.secondary
    Text(
        androidx.compose.ui.text.buildAnnotatedString {
            figures.forEachIndexed { i, (value, label) ->
                if (i > 0) withStyle(androidx.compose.ui.text.SpanStyle(color = secondary.copy(alpha = 0.5f))) { append("  ·  ") }
                withStyle(androidx.compose.ui.text.SpanStyle(color = secondary)) { append(label); append(' ') }
                withStyle(androidx.compose.ui.text.SpanStyle(color = primary, fontWeight = FontWeight.SemiBold)) { append(value) }
            }
        },
        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"), maxLines = 1,
        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
    )
}

/** The one step to take, as a small graphite capsule at the panel's right. */
@Composable
internal fun CornerButton(text: String, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled && !busy, shape = CircleShape, color = Ink.primary,
        contentColor = MaterialTheme.colorScheme.surface, modifier = Modifier.height(32.dp)) {
        Box(Modifier.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
            if (busy) CircularProgressIndicator(strokeWidth = 1.5.dp, modifier = Modifier.size(14.dp), color = LocalContentColor.current)
            else Text(text, style = MaterialTheme.typography.titleSmall, maxLines = 1)
        }
    }
}

/** The state's dot; while monitoring it breathes, a soft halo swelling and fading behind it. */
@Composable
private fun StatusDot(tone: Color, live: Boolean) {
    val pulse = androidx.compose.animation.core.rememberInfiniteTransition(label = "pulse")
    val t by pulse.animateFloat(0f, 1f, androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(1800, easing = androidx.compose.animation.core.FastOutSlowInEasing)), label = "pulseT")
    Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
        if (live) Box(Modifier.size(18.dp).graphicsLayer { scaleX = 0.4f + 0.6f * t; scaleY = 0.4f + 0.6f * t; alpha = 1f - t }
            .background(tone.copy(alpha = 0.45f), CircleShape))
        Box(Modifier.size(9.dp).background(tone, CircleShape))
    }
}

/** Stopping, as a media control: a round grey button holding a small square, at the panel's corner. */
@Composable
private fun StopButton(enabled: Boolean, label: String, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = CircleShape, color = Ink.fill,
        modifier = Modifier.size(32.dp).semantics { contentDescription = label }) {
        Box(contentAlignment = Alignment.Center) {
            Box(Modifier.size(10.dp).background(Ink.primary.copy(alpha = if (enabled) 1f else 0.4f), RoundedCornerShape(2.5.dp)))
        }
    }
}

/** A running time as a clock, hours:minutes:seconds; past a day, in days and hours. */
@Composable
private fun clock(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    if (total >= 86_400) return formatDuration(ms)
    return "%d:%02d:%02d".format(total / 3600, total / 60 % 60, total % 60)
}

/** The quiet counts under the home card: only the statuses this snapshot actually has. */
@Composable
private fun capabilitySummary(report: Capability.Report): String {
    val parts = ArrayList<String>()
    if (report.ok > 0) parts += stringResource(R.string.cap_summary_ok, report.ok)
    if (report.degraded > 0) parts += stringResource(R.string.cap_summary_degraded, report.degraded)
    if (report.off > 0) parts += stringResource(R.string.cap_summary_off, report.off)
    if (report.unavailable > 0) parts += stringResource(R.string.cap_summary_unavailable, report.unavailable)
    val unknown = report.count(Capability.Status.UNKNOWN)
    if (unknown > 0) parts += stringResource(R.string.cap_summary_unknown, unknown)
    return parts.joinToString(" · ")
}

@Composable
private fun capabilityItemName(id: String): String {
    val res = when (id) {
        "access.noted" -> R.string.cap_access_noted
        "access.active" -> R.string.cap_access_active
        "system.history" -> R.string.cap_system_history
        "system.counts" -> R.string.cap_system_counts
        "trace.calls" -> R.string.cap_trace_calls
        "trace.packets" -> R.string.cap_trace_packets
        "connections" -> R.string.cap_connections
        "process.starts" -> R.string.cap_process_starts
        "dns" -> R.string.cap_dns
        else -> return id
    }
    return stringResource(res)
}

@Composable
private fun capabilityStatusName(status: Capability.Status): String = stringResource(
    when (status) {
        Capability.Status.OK -> R.string.capstatus_ok
        Capability.Status.DEGRADED -> R.string.capstatus_degraded
        Capability.Status.OFF -> R.string.capstatus_off
        Capability.Status.UNAVAILABLE -> R.string.capstatus_unavailable
        Capability.Status.UNKNOWN -> R.string.capstatus_unknown
    }
)

/**
 * What this phone and the current profile let the monitor see, source by source. Opened once after
 * the first successful check and again from the home card's line, so an empty list for a source
 * here is not read as nothing having happened.
 */
@Composable
internal fun CapabilityDialog(report: Capability.Report, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.cap_title)) },
        text = {
            Column {
                Text(stringResource(R.string.cap_intro), style = MaterialTheme.typography.bodySmall, color = Ink.secondary)
                Spacer(Modifier.height(12.dp))
                report.items.forEach { item ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(capabilityItemName(item.id), style = MaterialTheme.typography.bodyMedium,
                            color = Ink.primary, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        val warning = item.status == Capability.Status.DEGRADED || item.status == Capability.Status.UNAVAILABLE
                        Text(capabilityStatusName(item.status), style = MaterialTheme.typography.bodySmall,
                            color = if (warning) StatusWarning else Ink.secondary)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.cap_close)) } }
    )
}

/**
 * Says which kinds of data were not collected over the shown period — the collection profile in
 * effect left them out, or their collector broke off for a stretch the record delimits — so an
 * empty calls list or empty byte counts are not read as nothing having happened: the
 * [ObservationQuality.Quality] of the window tells where call tracing or byte counting was missing
 * while the monitor was watching.
 */
@Composable
internal fun CollectionNotice(quality: ObservationQuality.Quality, modifier: Modifier = Modifier) {
    val calls = quality.missing(Source.CALLS)
    val bytes = quality.missing(Source.BYTES)
    if (!calls && !bytes) return
    Surface(shape = AppShapes.Card, color = MaterialTheme.colorScheme.surface, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            if (calls) {
                Text(stringResource(R.string.collection_note_calls), style = MaterialTheme.typography.bodySmall, color = Ink.secondary)
            }
            if (bytes) {
                Text(stringResource(R.string.collection_note_bytes), style = MaterialTheme.typography.bodySmall, color = Ink.secondary,
                    modifier = Modifier.padding(top = if (calls) 6.dp else 0.dp))
            }
        }
    }
}

/**
 * Monitoring in progress: the running clock and stop, and what this session held so far: how many
 * apps, how many reads and calls, and the monitor's own memory. Its curve is the session range's, below.
 */
/** The running clock of the session strip; kept in its own composable so the second tick does not redraw the strip. */
@Composable
private fun RunningClock(coveredMs: Long, measuredAt: Long) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    Text(clock(coveredMs + (now - measuredAt).coerceAtLeast(0L)),
        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
        fontWeight = FontWeight.SemiBold, color = Ink.primary, maxLines = 1)
}

@Composable
internal fun SessionStrip(state: MonitorController.UiState, controller: MonitorController) {
    val session = state.session ?: return
    val live = state.live
    val stopLabel = stringResource(R.string.action_stop_monitoring)
    val figures = listOfNotNull(
        formatCount(state.liveApps.toLong()) + stringResource(R.string.chart_unit_apps) to stringResource(R.string.stat_apps),
        formatCount((live?.total ?: 0).toLong()) + stringResource(R.string.chart_unit_times) to stringResource(R.string.stat_accesses),
        state.footprint?.let { "${(it.pssKb / 1024).toInt()} MB" to stringResource(R.string.stat_memory) }
    )
    Column {
        MonitorCapsule(
            tone = chartColor, live = true,
            title = stringResource(R.string.monitor_live),
            clockContent = { RunningClock(session.coverage.coveredMs, session.measuredAt) },
            corner = {
                // The label belongs to the node that takes the tap, or it would describe a node that cannot be pressed.
                StopButton(enabled = state.busy == null, label = stopLabel, onClick = controller::stopMonitor)
            },
            detail = {
                Row(Modifier.fillMaxWidth().padding(top = 2.dp)) { Figures(figures) }
                val health = when {
                    // Real interruptions change the counted time, so they lead over the gap notes.
                    session.coverage.interruptions > 0 -> stringResource(R.string.monitor_health_interrupted, session.coverage.interruptions)
                    session.coverage.traceGaps > 0 -> stringResource(R.string.monitor_health_trace)
                    session.coverage.procGaps > 0 -> stringResource(R.string.monitor_health_proc)
                    else -> stringResource(R.string.monitor_health_ok)
                }
                Text(health, style = MaterialTheme.typography.bodySmall, color = Ink.secondary,
                    modifier = Modifier.padding(top = 4.dp))
                // What this phone and the chosen profile let the monitor see; opens the panel with every source.
                state.capability?.let { report ->
                    Text(stringResource(R.string.cap_home_line, capabilitySummary(report)),
                        style = MaterialTheme.typography.bodySmall, color = Ink.primary,
                        modifier = Modifier.padding(top = 4.dp).clickable(onClick = controller::showCapabilities))
                }
            },
            message = if (state.busy == Busy.STOPPING) stringResource(R.string.monitor_saving) else statusMessage(state)
        )
        // Retrying is offered by the stop button; when the monitor keeps not answering, the session can still end.
        if (state.problem.allowsEndAnyway && state.busy == null) {
            TextButton(onClick = controller::endAnyway) { Text(stringResource(R.string.action_end_anyway)) }
        }
    }
}
