// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyAggTest {
    @Test fun aDayIsTheLocalCalendarDateNotAUtcOne() {
        // 2023-11-14T22:13:20Z is already the 15th in Shanghai (UTC+8) and still the 14th in UTC.
        val t = 1_700_000_000_000L
        assertEquals("2023-11-14", DailyAgg.dayOf(t, ZoneId.of("UTC")))
        assertEquals("2023-11-15", DailyAgg.dayOf(t, ZoneId.of("Asia/Shanghai")))
    }

    @Test fun unattendedMeansTheReportSNotInUse() {
        assertTrue(DailyAgg.unattended("bg", true))
        assertTrue(DailyAgg.unattended("top", false))
        assertFalse(DailyAgg.unattended("top", true))
        assertFalse(DailyAgg.unattended("pers", false))
    }

    @Test fun rowsAreSummedPerDayOldestFirst() {
        val rows = listOf(
            DailyAgg.Row("2026-12-01", 1, "a", "camera", 2, 1, 0, 10),
            // The second row's counts include three system-history accesses, two of them in the background.
            DailyAgg.Row("2026-12-01", 2, "b", "camera", 6, 0, 4, 11, systemCount = 3, systemBackground = 2),
            DailyAgg.Row("2026-11-30", 1, "a", "camera", 1, 0, 1, 9)
        )
        val totals = DailyAgg.summarize(rows)
        assertEquals(
            listOf(DailyAgg.Total("2026-11-30", 1, 0, 1), DailyAgg.Total("2026-12-01", 8, 1, 4, systemCount = 3)),
            totals
        )
        // What monitoring itself saw leaves the system-history part out.
        assertEquals(5L, totals.last().monitoredCount)
        assertEquals(1L, totals.last().denied)
    }
}