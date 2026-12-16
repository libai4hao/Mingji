// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** A day's records fold into a day header, and only the rows asked for are indexed. */
class TimelineIndexTest {
    private val key = AppKey(UID, PKG)

    private fun at(date: LocalDate, hour: Int): Long =
        date.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun read(t: Long) = LogEntry(key, TimelineItem.AccessItem(
        MingjiStore.Access(t, t, "read_contacts", UID, PKG, null, 1, "top", true, 0, false, "live"), "contacts"))

    private fun action(t: Long) = LogEntry(key, TimelineItem.ActionItem(MingjiStore.UserAction(t, UID, PKG, "disable")))

    @Test fun daysAreCutAtLocalMidnight() = runBlocking {
        val tomorrow = DAY.plusDays(1)
        val rows = listOf(read(at(tomorrow, 10)), read(at(tomorrow, 9)), read(at(DAY, 22)))
        val index = TimelineIndex.build(rows, LogEntry::item, { true })
        assertEquals(2, index.days.size)
        assertEquals(at(tomorrow, 0), index.days[0].time)
        assertEquals(2, index.days[0].count)
        assertEquals(0, index.days[0].start)
        assertEquals(1, index.days[1].count)
        assertEquals(3, index.records.size)
        assertEquals(rows[0], index.records.at(0))
        assertEquals(rows[2], index.records.at(2))
    }

    @Test fun onlyTheRowsAskedForAreCounted() = runBlocking {
        val rows = listOf(read(at(DAY, 12)), action(at(DAY, 11)))
        val index = TimelineIndex.build(rows, LogEntry::item, matches = { it.item is TimelineItem.ActionItem })
        assertEquals(1, index.records.size)
        assertEquals(1, index.days.sumOf { it.count })
        assertEquals(rows[1], index.records.at(0))
    }

    @Test fun theSameActionTwiceKeepsTwoKeys() = runBlocking {
        // Two tables may report the same action: the list still needs a key per row.
        val t = at(DAY, 12)
        val index = TimelineIndex.build(listOf(action(t), action(t)), LogEntry::item, { true })
        assertEquals(2, index.records.size)
        assertNotEquals(index.records.keyAt(0), index.records.keyAt(1))
    }

    private companion object {
        const val UID = 10_123
        const val PKG = "com.example.app"
        val DAY: LocalDate = LocalDate.of(2026, 1, 5)
    }
}
