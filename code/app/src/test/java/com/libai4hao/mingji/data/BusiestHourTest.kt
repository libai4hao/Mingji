// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The busiest hour a category spent: a window that slides over the records rather than buckets them,
 * so a burst either side of a clock boundary still counts as one hour.
 */
class BusiestHourTest {
    private fun minutes(n: Long) = n * 60_000L

    private fun peak(vararg records: Pair<Long, Int>) = ReportBuilder.busiestHour(CATEGORY, records.toList())

    @Test fun aBurstAcrossTheHourCountsInFull() {
        val p = peak(0L to 1, minutes(30) to 1, minutes(59) to 1)
        assertEquals(Peak(CATEGORY, 3, 0L, minutes(59)), p)
    }

    @Test fun aRecordAnHourOldIsOutsideTheWindow() {
        // A burst of five an hour before: it does not add to the one that follows it.
        val p = peak(0L to 5, minutes(60) to 1)
        assertEquals(5, p?.count)
        assertEquals(0L, p?.from)
    }

    @Test fun theWindowIsTheSumNotTheSingleBusiestRecord() {
        // Four twice inside 20 minutes beats one record of nine on its own.
        val p = peak(0L to 4, minutes(20) to 4, minutes(70) to 9)
        assertEquals(Peak(CATEGORY, 13, minutes(20), minutes(70)), p)
    }

    @Test fun aTieKeepsTheEarlierWindow() {
        val p = peak(0L to 3, minutes(70) to 3, minutes(140) to 3)
        assertEquals(Peak(CATEGORY, 3, 0L, 0L), p)
    }

    @Test fun noRecordsNoPeak() {
        assertNull(peak())
    }

    @Test fun recordsThatCountNothingHaveNoPeak() {
        assertNull(peak(0L to 0, minutes(10) to 0))
    }

    private companion object {
        const val CATEGORY = "camera"
    }
}
