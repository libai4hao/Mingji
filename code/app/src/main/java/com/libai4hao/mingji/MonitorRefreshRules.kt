// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.MonitorController.Range

/**
 * When a refresh rebuilds, when old records go, and whether the report it built still belongs to the
 * view on show. Pure decisions, so the timings can be checked without a clock or a session.
 */
internal object MonitorRefreshRules {
    /** Records are kept for the longest range shown, rolling; older ones go once an hour. */
    const val PRUNE_EVERY_MS = 60 * 60_000L

    /**
     * A long range costs more to rebuild; give the phone a breather in proportion. Rebuilding every
     * fifth 3-second tick spent up to a fifth of the time in rebuilds (a 30-day report costs about
     * 1.5 s); one in twenty keeps it under five percent, the same order as the monitor's own cost.
     */
    const val REBUILD_COST_FACTOR = 19

    /** A floor between rebuilds, so a report that costs almost nothing does not rebuild on every tick. */
    const val REBUILD_MIN_GAP_MS = 15_000L

    fun pruningDue(now: Long, prunedAt: Long): Boolean = now - prunedAt >= PRUNE_EVERY_MS

    /**
     * The live pull rebuilds only when something new came in, nothing is scrolled through, and the
     * last rebuild is far enough behind to afford another.
     */
    fun rebuildLive(pending: Boolean, scrolling: Boolean, sinceRebuildMs: Long, costMs: Long): Boolean =
        pending && !scrolling && sinceRebuildMs >= maxOf(REBUILD_MIN_GAP_MS, costMs * REBUILD_COST_FACTOR)

    /** The open session's own curve is already what the session range shows. */
    fun liveIsShown(hasOpenSession: Boolean, range: Range, selected: Any?): Boolean =
        hasOpenSession && range == Range.SESSION && selected == null

    /** A session opened or ended, or the range changed, while building: the report is not shown. */
    fun rebuildStillApplies(
        stateRange: Range,
        stateSelected: Any?,
        builtRange: Range,
        builtSelected: Any?,
        changesSeen: Int,
        changesNow: Int
    ): Boolean = stateRange == builtRange && stateSelected == builtSelected && changesSeen == changesNow
}
