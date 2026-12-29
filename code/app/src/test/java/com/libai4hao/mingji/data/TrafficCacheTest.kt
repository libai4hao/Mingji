// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class TrafficCacheTest {
    private val minute = 1_800_000_000_000L // a whole minute

    @Test fun liveWindowsReadUpToTheirMinuteWhileFixedWindowsKeepTheirEnd() {
        val now = minute + 40_000L
        assertEquals(minute, TrafficCache.queryEnd(now, now))
        assertEquals(minute, TrafficCache.queryEnd(now - TrafficCache.LIVE_TOLERANCE_MS, now))
        assertEquals(minute + 34_999L, TrafficCache.queryEnd(now - TrafficCache.LIVE_TOLERANCE_MS - 1, now))
        // A fixed window's end is not rounded down, so its last partial minute is kept.
        val fixedEnd = now - 60_000L + 35_000L
        assertEquals(fixedEnd, TrafficCache.queryEnd(fixedEnd, now))
    }

    @Test fun aWindowIsReusedForAMinuteAndDifferentWindowsAreKeptSeparately() {
        var now = minute + 40_000L
        val reads = ArrayList<Pair<Long, Long>>()
        val result = mapOf(7 to NetworkUsage.Traffic(1, 2, 0))
        val cache = TrafficCache({ from, to -> reads += from to to; result.toMap() }, clock = { now })

        val live = cache.readWindow(1_000L, now)
        val laterSameMinute = cache.readWindow(1_000L, now + 15_000L)
        assertSame(live, laterSameMinute)
        assertEquals(listOf(1_000L to minute), reads)

        // Another fixed window does not evict the first read, and its exact end is queried.
        val fixedEnd = now - 120_000L + 35_000L
        val fixed = cache.readWindow(2_000L, fixedEnd)
        assertEquals(listOf(1_000L to minute, 2_000L to fixedEnd), reads)
        assertSame(fixed, cache.readWindow(2_000L, fixedEnd))
        assertSame(live, cache.readWindow(1_000L, now + 10_000L))

        // After a minute the read is done again.
        now += TrafficCache.TRAFFIC_CACHE_MS
        val reread = cache.readWindow(1_000L, now)
        assertNotSame(live, reread)
        assertEquals(3, reads.size)
    }

    @Test fun clearingDropsCachedReads() {
        val now = minute + 20_000L
        var calls = 0
        val cache = TrafficCache({ _, _ -> calls++; mapOf(1 to NetworkUsage.Traffic(1, 1, 0)) }, clock = { now })
        val first = cache.readWindow(5_000L, now)
        cache.clear()
        val second = cache.readWindow(5_000L, now)
        assertEquals(2, calls)
        assertNotSame(first, second)
    }
}