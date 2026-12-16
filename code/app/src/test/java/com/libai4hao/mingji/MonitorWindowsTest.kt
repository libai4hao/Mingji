// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.data.Coverage
import com.libai4hao.mingji.data.MingjiStore
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/** The window a report is built for, and the local midnight it starts from. */
class MonitorWindowsTest {
    @Test
    fun todayReachesFromLocalMidnightToNow() = inZone("Asia/Shanghai") {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = LocalDateTime.of(2026, 3, 15, 10, 30).atZone(zone).toInstant().toEpochMilli()

        val (from, to) = reportWindow(MonitorController.Range.TODAY, session = null, now = now, keptDays = 30)

        assertEquals(LocalDate.of(2026, 3, 15).atStartOfDay(zone).toInstant().toEpochMilli(), from)
        assertEquals(now, to)
    }

    @Test
    fun aWeekIsSevenLocalDaysEndingToday() = inZone("Asia/Shanghai") {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = LocalDateTime.of(2026, 3, 15, 10, 30).atZone(zone).toInstant().toEpochMilli()

        val (from, to) = reportWindow(MonitorController.Range.WEEK, session = null, now = now, keptDays = 30)

        assertEquals(LocalDate.of(2026, 3, 9).atStartOfDay(zone).toInstant().toEpochMilli(), from)
        assertEquals(now, to)
    }

    @Test
    fun aMonthTakesTheDaysTheStoreKeeps() = inZone("Asia/Shanghai") {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = LocalDateTime.of(2026, 3, 15, 10, 30).atZone(zone).toInstant().toEpochMilli()

        val (from, _) = reportWindow(MonitorController.Range.MONTH, session = null, now = now, keptDays = 30)

        assertEquals(LocalDate.of(2026, 2, 14).atStartOfDay(zone).toInstant().toEpochMilli(), from)
    }

    @Test
    fun aSessionCoversItsOwnStartToEndOrToNow() {
        val session = MingjiStore.Session(id = 1, start = 1_000, end = 2_000)
        val view = MonitorController.SessionView(session, Coverage.compute(1_000, 2_000, emptyList(), 3_000), measuredAt = 3_000, latest = false)

        assertEquals(1_000L to 2_000L, reportWindow(MonitorController.Range.SESSION, view, now = 3_000, keptDays = 30))
        assertEquals(
            1_000L to 3_000L,
            reportWindow(MonitorController.Range.SESSION, view.copy(session = session.copy(end = null)), now = 3_000, keptDays = 30)
        )
        // Before the first session the range is empty rather than starting at the epoch.
        assertEquals(3_000L to 3_000L, reportWindow(MonitorController.Range.SESSION, null, now = 3_000, keptDays = 30))
    }

    @Test
    fun aSessionOlderThanWhatIsKeptStartsAtTheOldestKeptDay() = inZone("Asia/Shanghai") {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = LocalDateTime.of(2026, 3, 15, 10, 30).atZone(zone).toInstant().toEpochMilli()
        val keptFrom = LocalDate.of(2026, 2, 14).atStartOfDay(zone).toInstant().toEpochMilli()
        val start = LocalDateTime.of(2026, 1, 1, 8, 0).atZone(zone).toInstant().toEpochMilli()
        val coverage = Coverage.compute(start, null, emptyList(), now)

        val running = MonitorController.SessionView(MingjiStore.Session(1, start, null), coverage, now, false)
        assertEquals(keptFrom to now, reportWindow(MonitorController.Range.SESSION, running, now, keptDays = 30))

        // A session that ended before that has nothing left: its window is empty at its end.
        val ended = running.copy(session = MingjiStore.Session(1, start, keptFrom - 1))
        assertEquals(
            (keptFrom - 1) to (keptFrom - 1),
            reportWindow(MonitorController.Range.SESSION, ended, now, keptDays = 30)
        )
    }

    @Test
    fun aDaylightSavingDayStillStartsAtLocalMidnight() = inZone("America/New_York") {
        val zone = ZoneId.of("America/New_York")
        // 2026-03-08 is the day the clocks move forward: it is 23 hours long.
        val now = LocalDateTime.of(2026, 3, 8, 12, 0).atZone(zone).toInstant().toEpochMilli()

        val from = daysEndingToday(now, 1)

        assertEquals(LocalDate.of(2026, 3, 8).atStartOfDay(zone).toInstant().toEpochMilli(), from)
        val nextMidnight = LocalDate.of(2026, 3, 9).atStartOfDay(zone).toInstant().toEpochMilli()
        assertEquals(23, (nextMidnight - from) / 3_600_000L)
    }

    private fun inZone(zone: String, block: () -> Unit) {
        val original = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        try {
            block()
        } finally {
            TimeZone.setDefault(original)
        }
    }
}
