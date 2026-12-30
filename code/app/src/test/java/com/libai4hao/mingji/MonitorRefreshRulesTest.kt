// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.MonitorController.Range
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The refresh timings, checked without a clock, a session or a monitor. */
class MonitorRefreshRulesTest {
    // old records go once an hour

    @Test
    fun theFirstRefreshAfterOpeningPrunes() {
        // Nothing was pruned yet: the mark sits at zero, long before any hour has passed.
        assertTrue(MonitorRefreshRules.pruningDue(now = MonitorRefreshRules.PRUNE_EVERY_MS, prunedAt = 0L))
    }

    @Test
    fun pruningWaitsItsHour() {
        val hour = MonitorRefreshRules.PRUNE_EVERY_MS
        assertFalse(MonitorRefreshRules.pruningDue(now = hour, prunedAt = 1L))
        assertTrue(MonitorRefreshRules.pruningDue(now = hour + 1L, prunedAt = 1L))
    }

    // the live pull rebuilds only when it can afford to

    @Test
    fun nothingNewDoesNotRebuild() {
        assertFalse(MonitorRefreshRules.rebuildLive(pending = false, scrolling = false, sinceRebuildMs = 10_000L, costMs = 10L))
    }

    @Test
    fun aScrolledTimelineHoldsTheRebuild() {
        assertFalse(MonitorRefreshRules.rebuildLive(pending = true, scrolling = true, sinceRebuildMs = 10_000L, costMs = 10L))
    }

    @Test
    fun twentyRebuildsHaveToFit() {
        // A 150 ms report waits 19 × 150 ms = 2.85 s for the factor, but the floor holds it to 15 s.
        assertFalse(MonitorRefreshRules.rebuildLive(pending = true, scrolling = false, sinceRebuildMs = 14_999L, costMs = 150L))
        assertTrue(MonitorRefreshRules.rebuildLive(pending = true, scrolling = false, sinceRebuildMs = 15_000L, costMs = 150L))
    }

    @Test
    fun aLongReportSetsItsOwnGap() {
        // A 1.5 s report waits 19 × 1.5 s = 28.5 s: about one rebuild in twenty 3-second ticks.
        assertFalse(MonitorRefreshRules.rebuildLive(pending = true, scrolling = false, sinceRebuildMs = 28_499L, costMs = 1_500L))
        assertTrue(MonitorRefreshRules.rebuildLive(pending = true, scrolling = false, sinceRebuildMs = 28_500L, costMs = 1_500L))
    }

    @Test
    fun anInstantReportStillWaitsTheFloor() {
        assertFalse(MonitorRefreshRules.rebuildLive(pending = true, scrolling = false, sinceRebuildMs = 14_999L, costMs = 0L))
        assertTrue(MonitorRefreshRules.rebuildLive(pending = true, scrolling = false, sinceRebuildMs = 15_000L, costMs = 0L))
    }

    // what the session range already shows needs no second build

    @Test
    fun theSessionRangeShowsTheOpenSessionItself() {
        assertTrue(MonitorRefreshRules.liveIsShown(true, Range.SESSION, null))
    }

    @Test
    fun anotherRangeOrAPickedSessionNeedsItsOwnBuild() {
        assertFalse(MonitorRefreshRules.liveIsShown(true, Range.TODAY, null))
        assertFalse(MonitorRefreshRules.liveIsShown(true, Range.SESSION, "older"))
        assertFalse(MonitorRefreshRules.liveIsShown(hasOpenSession = false, Range.SESSION, null))
    }

    // the running card's cached report is kept for the same session only, and only for a minute

    @Test
    fun theLiveCacheLastsItsMinute() {
        assertTrue(MonitorRefreshRules.liveCacheReusable(sameSession = true, ageMs = 0L))
        assertTrue(MonitorRefreshRules.liveCacheReusable(sameSession = true, ageMs = 59_999L))
        assertFalse(MonitorRefreshRules.liveCacheReusable(sameSession = true, ageMs = 60_000L))
    }

    @Test
    fun anotherSessionDoesNotReuseTheLiveCache() {
        assertFalse(MonitorRefreshRules.liveCacheReusable(sameSession = false, ageMs = 0L))
    }

    // a refresh with nothing new only rebuilds when the screen has no report for the current view

    @Test
    fun aRefreshWithNothingNewSkipsAFreshReport() {
        assertFalse(MonitorRefreshRules.reportNeedsBuild(true, Range.WEEK, Range.WEEK, null, null))
        assertTrue(MonitorRefreshRules.reportNeedsBuild(false, Range.WEEK, Range.WEEK, null, null))
        assertTrue(MonitorRefreshRules.reportNeedsBuild(true, Range.WEEK, Range.MONTH, null, null))
        assertTrue(MonitorRefreshRules.reportNeedsBuild(true, Range.SESSION, Range.SESSION, 2L, 3L))
    }

    // a report built for a view that has since changed is dropped

    @Test
    fun theSameViewAndTheSameSessionsApply() {
        assertTrue(MonitorRefreshRules.rebuildStillApplies(Range.SESSION, null, Range.SESSION, null, 3, 3))
        assertTrue(MonitorRefreshRules.rebuildStillApplies(Range.WEEK, "s1", Range.WEEK, "s1", 0, 0))
    }

    @Test
    fun aChangedRangeOrSelectionDropsIt() {
        assertFalse(MonitorRefreshRules.rebuildStillApplies(Range.SESSION, null, Range.TODAY, null, 3, 3))
        assertFalse(MonitorRefreshRules.rebuildStillApplies(Range.WEEK, "s1", Range.WEEK, null, 3, 3))
    }

    @Test
    fun aSessionOpenedMeanwhileDropsIt() {
        assertFalse(MonitorRefreshRules.rebuildStillApplies(Range.SESSION, null, Range.SESSION, null, 3, 4))
    }
}
