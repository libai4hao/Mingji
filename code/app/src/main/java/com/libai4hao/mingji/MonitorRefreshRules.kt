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

    /**
     * How long the open session's own report may serve the running monitor's card while another
     * range is on screen. The card shows two figures; building its report on every rebuild of the
     * range (twice in one refresh when history changed too) cost as much as the range's own report.
     */
    const val LIVE_CACHE_TTL_MS = 60_000L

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

    /**
     * Whether the cached report of the open session can still serve the card: the same session is
     * open and it was built less than [ttlMs] ago. A card figure up to a minute old is the price;
     * switching to the session range shows the freshly built report at once.
     */
    fun liveCacheReusable(sameSession: Boolean, ageMs: Long, ttlMs: Long = LIVE_CACHE_TTL_MS): Boolean =
        sameSession && ageMs < ttlMs

    /**
     * Whether a refresh that found nothing new still has a report to build: none on screen yet, or
     * the range or picked session moved on from what is shown. Otherwise the refresh only syncs.
     */
    fun reportNeedsBuild(
        hasReport: Boolean,
        shownRange: Range,
        range: Range,
        shownSelected: Long?,
        selected: Long?
    ): Boolean = !hasReport || shownRange != range || shownSelected != selected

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
