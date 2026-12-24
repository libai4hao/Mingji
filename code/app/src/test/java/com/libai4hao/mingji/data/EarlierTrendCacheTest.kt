// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.FakeMingjiStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The trend before a window's days is read from the daily totals once per local day, not on every
 * rebuild: a rebuild with nothing new in the daily totals reuses it, and a write into an old day, a
 * prune or a policy change reads it again.
 */
class EarlierTrendCacheTest {
    private val from = 1_700_000_000_000L
    private val to = from + 60_000
    private val day = DailyAgg.dayOf(from - 2 * DailyAgg.DAY_MS)
    private val rules = AccessRules(listOf(AccessRules.Category("contacts", listOf("android:read_contacts"), emptyList(), emptyList())))

    private fun row(uid: Int, count: Long) =
        DailyAgg.Row(day, uid, "com.example.p$uid", "contacts", count, denied = 0, background = count, lastT = from - DailyAgg.DAY_MS)

    private fun builder(store: FakeMingjiStorage) = ReportBuilder(store, rules, excludedUid = 10999, ownerOf = { _, _ -> null })

    @Test fun aRebuildWithoutNewDailyTotalsReusesTheTrend() {
        val store = FakeMingjiStorage()
        store.dailyRows += row(10100, 1)
        val builder = builder(store)

        assertEquals(1L, builder.report(from, to).earlier.single().count)
        assertEquals(1, store.dailyCountsReads)
        assertEquals(1L, builder.report(from, to).earlier.single().count)
        assertEquals("the second build read the daily totals again", 1, store.dailyCountsReads)
    }

    @Test fun aRecordCountedIntoAnOldDayShowsUpWithoutClearingAnything() {
        val store = FakeMingjiStorage()
        store.dailyRows += row(10100, 1)
        val builder = builder(store)
        assertEquals(1L, builder.report(from, to).earlier.single().count)

        store.dailyRows += row(10200, 2)
        val total = builder.report(from, to).earlier.single()
        assertEquals(3L, total.count)
        assertEquals(3L, total.background)
        assertEquals(2, store.dailyCountsReads)
    }

    @Test fun aPruneOrAPolicyChangeReadsTheTrendAgain() {
        val store = FakeMingjiStorage()
        store.dailyRows += row(10100, 1)
        val builder = builder(store)
        assertEquals(1L, builder.report(from, to).earlier.single().count)

        store.pruneDaily(DailyAgg.dayOf(from - DailyAgg.DAY_MS))
        assertTrue(builder.report(from, to).earlier.isEmpty())
        assertEquals(2, store.dailyCountsReads)

        // A change of exclusions clears the report builder's caches (MonitorReportFlow.invalidateCache).
        store.dailyRows += row(10100, 1)
        assertEquals(1L, builder.report(from, to).earlier.single().count)
        builder.clearGroupCache()
        assertEquals(1L, builder.report(from, to).earlier.single().count)
        assertEquals(4, store.dailyCountsReads)
    }
}