// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

/**
 * Per-uid traffic reads reused for a minute. The system buckets traffic by about two hours, so a
 * live window (whose end is close to now) is read up to its minute and reused within that minute;
 * a fixed window keeps its exact end, so bytes in its final partial minute are never left out.
 */
internal class TrafficCache(
    private val read: (from: Long, to: Long) -> Map<Int, NetworkUsage.Traffic>,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private class Entry(val at: Long, val byUid: Map<Int, NetworkUsage.Traffic>)
    private val entries = LinkedHashMap<Pair<Long, Long>, Entry>(MAX_ENTRIES, 0.75f, true)

    @Synchronized
    fun readWindow(from: Long, to: Long): Map<Int, NetworkUsage.Traffic> {
        val now = clock()
        val queryTo = queryEnd(to, now)
        val key = from to queryTo
        entries[key]?.let { if (now - it.at in 0 until TRAFFIC_CACHE_MS) return it.byUid }
        val byUid = read(from, queryTo)
        if (entries.size >= MAX_ENTRIES) entries.remove(entries.keys.first())
        entries[key] = Entry(now, byUid)
        return byUid
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    companion object {
        const val TRAFFIC_CACHE_MS = 60_000L
        const val LIVE_TOLERANCE_MS = 5_000L
        private const val MAX_ENTRIES = 4

        /** The end to query for a window ending at [to] at [now]: minute-aligned while live, exact otherwise. */
        fun queryEnd(to: Long, now: Long): Long =
            if (to >= now - LIVE_TOLERANCE_MS) to - Math.floorMod(to, TRAFFIC_CACHE_MS) else to
    }
}