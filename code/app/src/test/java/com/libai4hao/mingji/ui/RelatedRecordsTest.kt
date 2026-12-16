// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.LogEntry
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.TimelineItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelatedRecordsTest {

    private val app = AppKey(10100, "com.example.app")
    private val base = 1_000_000L

    private fun entry(t: Long, key: AppKey = app): LogEntry = LogEntry(key,
        TimelineItem.ProcessItem(MingjiStore.ProcessStart(t, 1, key.uid, "proc", "reason", "")))

    @Test
    fun keepsSameAppNearbyRecordsNewestFirst() {
        val target = entry(base)
        val timeline = listOf(
            entry(base + 31_000),          // outside the 30 s window
            entry(base + 5_000),           // after, nearest
            entry(base - 5_000),           // before, farther
            entry(base + 1_000, AppKey(10101, "com.example.other")),
            entry(base),                   // the record being viewed
            entry(base - 20_000, AppKey(10100, "com.example.shared"))
        )

        assertEquals(listOf(base + 5_000, base - 5_000), relatedRecords(timeline, target).map { it.item.t })
    }

    @Test
    fun keepsTheEightNearestRecords() {
        val target = entry(base)
        val timeline = listOf(target) + (1..12).map { entry(base + it * 1_000L) }

        val result = relatedRecords(timeline, target)

        assertEquals(8, result.size)
        assertEquals((8 downTo 1).map { base + it * 1_000L }, result.map { it.item.t })
        assertTrue(result.none { it.item.t > base + 8_000L })
    }

    @Test
    fun anchorsAMergedRunAtItsFirstRecord() {
        val first = entry(base)
        val last = entry(base + 6_000)
        val segment = LogEntry(app, TimelineItem.Segment(listOf(last.item, first.item)))
        val nearStart = entry(base - 2_000)
        val nearEndOnly = entry(base + 40_000) // 34 s from the end, 40 s from the start
        val timeline = listOf(segment, nearStart, nearEndOnly)

        assertEquals(listOf(nearStart), relatedRecords(timeline, segment))
    }

    @Test
    fun aMemberDoesNotListTheRunThatContainsIt() {
        val first = entry(base)
        val second = entry(base + 2_000)
        val segment = LogEntry(app, TimelineItem.Segment(listOf(second.item, first.item)))
        val sibling = entry(base + 4_000)
        val timeline = listOf(segment, sibling)
        val member = LogEntry(app, second.item)

        assertEquals(listOf(sibling), relatedRecords(timeline, member).filter { it.item is TimelineItem.ProcessItem })
        assertTrue(relatedRecords(timeline, member).none { it.item is TimelineItem.Segment })
    }
}