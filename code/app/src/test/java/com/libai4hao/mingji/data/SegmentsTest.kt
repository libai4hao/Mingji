// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Repeated records fold into one entry; a longer gap, another kind of data or a refusal keeps them apart. */
class SegmentsTest {
    private fun access(t: Long, end: Long = t, count: Int = 1, result: Int = 0) =
        MingjiStore.Access(t, end, "read_contacts", UID, PKG, null, count, "bg", true, result, false, "live")

    private fun read(t: Long, end: Long = t, category: String = CONTACTS) =
        TimelineItem.AccessItem(access(t, end), category)

    private fun net(t: Long, addr: String = FIRST, port: Int = 443) =
        TimelineItem.NetItem(MingjiStore.Connection(t, t, UID, "tcp", addr, port, 1, "bg", true), addr, false)

    private fun action(t: Long) = TimelineItem.ActionItem(MingjiStore.UserAction(t, UID, PKG, "disable"))

    @Test fun readsWithinTheGapBecomeOneEntry() {
        val segment = Segments.merge(listOf(read(0), read(Segments.GAP_MS))).single() as TimelineItem.Segment
        assertEquals(2, segment.members.size)
        assertEquals(2, segment.count)
        assertEquals(Segments.GAP_MS, segment.head.t)
        assertEquals(0L, segment.first)
    }

    @Test fun aLongerGapKeepsThemApart() {
        assertEquals(2, Segments.merge(listOf(read(0), read(Segments.GAP_MS + 1))).size)
    }

    @Test fun aRunStaysOpenWhileItsLastReadLasts() {
        // A read that lasted ten minutes reaches one that starts just after it ended, but not one that
        // starts beyond the gap: the run is open to its own end, not indefinitely.
        val segment = Segments.merge(listOf(read(0, end = 10 * MINUTE), read(10 * MINUTE + 1_000))).single()
        assertEquals(2, (segment as TimelineItem.Segment).members.size)
        assertEquals(2, Segments.merge(listOf(read(0, end = 10 * MINUTE),
            read(10 * MINUTE + Segments.GAP_MS + 1))).size)
    }

    @Test fun aRunNeverCrossesMidnight() {
        val day = 24 * 60 * MINUTE
        val late = day - 2 * MINUTE
        // Two reads a minute apart fold, and stay apart, by whether they fall on the same day.
        assertEquals(1, Segments.merge(listOf(read(late), read(late + MINUTE)), dayOf = { it / day }).size)
        assertEquals(2, Segments.merge(listOf(read(late), read(day + MINUTE)), dayOf = { it / day }).size)
    }

    @Test fun aRefusalDoesNotJoinAnAllowedRead() {
        assertEquals(2, Segments.merge(listOf(read(0), TimelineItem.AccessItem(access(1_000, result = 1), CONTACTS))).size)
    }

    @Test fun anotherKindOfDataStaysApart() {
        assertEquals(2, Segments.merge(listOf(read(0), read(1_000, category = "location"))).size)
    }

    @Test fun connectionsCloseTogetherFoldWhateverTheyReached() {
        val segment = Segments.merge(listOf(net(0), net(1_000, addr = SECOND))).single() as TimelineItem.Segment
        assertEquals(2, segment.count)
        assertEquals(setOf(FIRST, SECOND), segment.destinations.toSet())
    }

    @Test fun whatTheUserDidStandsAlone() {
        assertEquals(2, Segments.merge(listOf(action(0), action(1_000))).size)
    }

    @Test fun mergedEntriesComeNewestFirst() {
        val items = Segments.merge(listOf(read(0), read(1_000), read(20 * MINUTE)))
        assertEquals(listOf(20 * MINUTE, 1_000L), items.map { it.t })
        val segment = items[1] as TimelineItem.Segment
        assertEquals(0L, segment.first)
    }

    private companion object {
        const val UID = 10_123
        const val PKG = "com.example.app"
        const val CONTACTS = "contacts"
        const val FIRST = "198.51.100.7"
        const val SECOND = "203.0.113.9"
        const val MINUTE = 60_000L
    }
}
