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
    fun fourRebuildsHaveToFit() {
        assertFalse(MonitorRefreshRules.rebuildLive(pending = true, scrolling = false, sinceRebuildMs = 39L, costMs = 10L))
        assertTrue(MonitorRefreshRules.rebuildLive(pending = true, scrolling = false, sinceRebuildMs = 40L, costMs = 10L))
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
