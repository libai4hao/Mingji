// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppSummary
import com.libai4hao.mingji.data.Evidence
import com.libai4hao.mingji.data.GroupSummary
import com.libai4hao.mingji.ui.icons.MingjiIcons
import com.libai4hao.mingji.ui.theme.Ink
import com.libai4hao.mingji.ui.theme.StatusWarning

/**
 * Rows shared by the overview's lists: a group, a ranked app, an app with its badges.
 */
/** Route id of the network list, next to the category groups from the rules. */
const val NETWORK_GROUP = "network"

/** A first-level kind with its share of the busiest one as a bar. */
@Composable
internal fun GroupRow(group: GroupSummary, top: Int, onClick: () -> Unit) {
    ListRow(
        title = groupName(group.id),
        subtitle = pluralStringResource(R.plurals.apps_count, group.apps, formatCount(group.apps.toLong())),
        leading = { TimeColumn(group.last); IconTile(groupIcon(group.icon)) },
        extra = {
            ShareBar(group.count.toFloat() / top.coerceAtLeast(1), Modifier.padding(top = 8.dp))
            if (group.background > 0) Badges {
                Badge(stringResource(R.string.badge_background, formatCount(group.background.toLong())), StatusWarning)
            }
        },
        onClick = onClick
    ) {
        TrailingValue(formatCount(group.count.toLong()))
        Chevron()
    }
}

/** Symbols named by the rules file. */
fun groupIcon(name: String): ImageVector = when (name) {
    "map_pin" -> MingjiIcons.MapPin
    "smartphone" -> MingjiIcons.Smartphone
    "person" -> MingjiIcons.Person
    "message" -> MingjiIcons.MessageCheck
    "calendar" -> MingjiIcons.Calendar
    "camera" -> MingjiIcons.Camera
    "image" -> MingjiIcons.Image
    "clipboard" -> MingjiIcons.Clipboard
    "activity" -> MingjiIcons.Activity
    "layers" -> MingjiIcons.Layers
    "notifications" -> MingjiIcons.Notifications
    "network" -> MingjiIcons.Network
    "eye" -> MingjiIcons.Eye
    else -> MingjiIcons.Info
}

/**
 * What the by-app list ranks by, named as the timeline's filters: every record (accesses and calls),
 * or the reads while not in use. Apps with none of it are left out; ties go to the one active last.
 */
internal enum class AppRank(val label: Int, val empty: Int, val measure: (AppSummary) -> Long) {
    ALL(R.string.filter_all, R.string.rank_empty_all, { (it.accesses + it.calls).toLong() }),
    BACKGROUND(R.string.filter_background, R.string.rank_empty_background, { it.background.toLong() });

    fun rank(apps: List<AppSummary>): List<Pair<AppSummary, Long>> = apps.map { it to measure(it) }
        .filter { it.second > 0 }
        .sortedWith(compareByDescending<Pair<AppSummary, Long>> { it.second }.thenByDescending { it.first.last })
}

/** How many ranked apps show before "Show all". */
internal const val RANK_PAGE = 10
internal val RANK_WIDTH = 20.dp
/** Past the rank, the icon and their gaps, as the other lists' dividers start past the icon. */
internal val RANK_DIVIDER_START = RANK_WIDTH + 8.dp + 60.dp

/** One ranked app: its place, what it touched, its share of the first one's amount, and the badges. */
@Composable
internal fun RankRow(
    app: AppSummary, place: Int?, value: Long, top: Long, labels: AppLabels,
    routine: Boolean, onClick: () -> Unit
) {
    ListRow(
        title = labels.label(app.key),
        subtitle = appSummaryText(app),
        leading = {
            Text(place?.toString().orEmpty(), style = MaterialTheme.typography.labelMedium,
                fontWeight = if (place != null && place <= 3) FontWeight.Medium else FontWeight.Normal,
                color = if (place != null && place <= 3) Ink.primary else Ink.secondary,
                textAlign = TextAlign.Center, modifier = Modifier.width(RANK_WIDTH))
            Spacer(Modifier.width(8.dp))
            AppIcon(labels, app.key.pkg, LEADING_SIZE)
        },
        extra = {
            ShareBar(value.toFloat() / top.coerceAtLeast(1), Modifier.padding(top = 8.dp))
            AppBadges(app, routine)
            EvidenceBadge(Evidence.PARTIAL)
        },
        onClick = onClick
    ) {
        TrailingValue(formatCount(value) + stringResource(R.string.chart_unit_times))
        Chevron()
    }
}

/** The kinds of information an app touched, most used first; for an app that only used the network, its traffic. */
@Composable
private fun appSummaryText(app: AppSummary): String {
    val kinds = app.groups.map { groupName(it) }
    return when {
        kinds.isNotEmpty() -> kinds.joinToString(stringResource(R.string.list_separator))
        app.traffic != null -> stringResource(R.string.traffic_total, formatBytes(app.traffic.total))
        else -> ""
    }
}

/**
 * One app in a list: what kinds of information it touched and when, and badges for what needs a
 * look. [value] replaces the time on the right, for lists measured by something else.
 */
@Composable
fun AppRow(app: AppSummary, labels: AppLabels, value: String? = null, routine: Boolean = false, onClick: () -> Unit,
           trailing: (@Composable () -> Unit)? = null) {
    // What it did, every kind of data it reached, most used first; the time leads the row.
    ListRow(
        title = labels.label(app.key),
        subtitle = appSummaryText(app),
        leading = { TimeColumn(app.last); AppIcon(labels, app.key.pkg, LEADING_SIZE) },
        onClick = onClick,
        extra = { AppBadges(app, routine) }
    ) {
        if (value != null) TrailingValue(value)
        if (trailing != null) trailing() else Chevron()
    }
}

/**
 * Fixed order, in plain words: missing from the privacy record, sent while not in use, read while
 * not in use, many reads within 60 minutes, many refusals, then what it sent. Routine system work shows only what it sent.
 */
@Composable
fun AppBadges(app: AppSummary, routine: Boolean) {
    val grey = MaterialTheme.colorScheme.onSurfaceVariant
    val badges = buildList {
        if (!routine) {
            if (app.sentInBackground > 0) add(stringResource(R.string.badge_sent_in_background, formatCount(app.sentInBackground.toLong())) to StatusWarning)
            if (app.background > 0) add(stringResource(R.string.badge_background, formatCount(app.background.toLong())) to StatusWarning)
            app.frequent?.let { add(stringResource(R.string.badge_frequent, categoryName(it.category), formatCount(it.count.toLong())) to StatusWarning) }
            app.frequentDenied?.let { add(stringResource(R.string.badge_frequent_denied, categoryName(it.category), formatCount(it.count.toLong())) to StatusWarning) }
        }
        // The system's own count: in the background it needs a look; otherwise only for an app the monitor did not see.
        if (!routine && app.systemBackground > 0) add(stringResource(R.string.badge_system_background, formatCount(app.systemBackground)) to StatusWarning)
        else if (app.systemTotal > 0 && app.accesses + app.calls == 0) add(stringResource(R.string.badge_system_total, formatCount(app.systemTotal)) to grey)
        if (app.uploaded > 0) add(stringResource(R.string.uploaded, formatBytes(app.uploaded)) to grey)
    }
    if (badges.isEmpty()) return
    Badges { badges.forEach { (text, color) -> Badge(text, color) } }
}
