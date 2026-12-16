// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.LogEntry
import com.libai4hao.mingji.data.TimelineItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Records opened from a list come back by id, and browsing many of them can't grow the set without bound. */
class OpenedLogsTest {
    private fun entry(t: Long) = LogEntry(AppKey(UID, PKG), TimelineItem.ActionItem(MingjiStore.UserAction(t, UID, PKG, "disable")))

    /** Leaves the set at its limit, whichever tests ran before this one. */
    private fun fill() = repeat(200) { OpenedLogs.put(entry(it.toLong())) }

    @Test fun aRecordComesBackById() {
        val id = OpenedLogs.put(entry(1))
        assertEquals(entry(1), OpenedLogs.get(id))
        assertNull(OpenedLogs.get(Int.MAX_VALUE))
    }

    @Test fun theOldestFallOutOnceTheLimitIsPassed() {
        fill()
        val ids = (1L..64L).map { OpenedLogs.put(entry(it)) }
        val newest = OpenedLogs.put(entry(65))
        assertNull(OpenedLogs.get(ids.first()))
        assertNotNull(OpenedLogs.get(ids.last()))
        assertNotNull(OpenedLogs.get(newest))
    }

    @Test fun aRecordReadAgainOutlivesOlderOnes() {
        fill()
        val kept = OpenedLogs.put(entry(1))
        repeat(60) { OpenedLogs.put(entry(it + 2L)) }
        OpenedLogs.get(kept)
        repeat(10) { OpenedLogs.put(entry(it + 100L)) }
        assertNotNull(OpenedLogs.get(kept))
    }

    private companion object {
        const val UID = 10_123
        const val PKG = "com.example.app"
    }
}
