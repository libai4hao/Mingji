// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

/**
 * One action, seen twice: when a method call and a permission record of the same caller fall
 * together, in the call's category or one the rules say records it, the system noted the call it
 * served (getConnectionInfo is noted as a Wi-Fi scan, a contacts query as reading contacts). Such
 * calls are counted once, as the access; each access absorbs at most as many calls as it counts,
 * accesses of the call's own category first, and the rest of a call stays a call of its own.
 */
object Overlap {
    /** Clock slack between the two sources, which bucket their records separately. */
    const val SLACK_MS = 5_000L

    /** [calls] left to count on their own, with what was absorbed taken off; [absorbed] per access. */
    class Result(
        val calls: List<Pair<MingjiStore.Call, String>>,
        val absorbed: Map<MingjiStore.Access, List<MingjiStore.Call>>
    )

    /**
     * A bucket's accesses in start order, with the furthest end of any access up to each index:
     * looking for the accesses that can meet a call starts at the first index whose prefix reaches
     * back to the call, and stops once a start runs past its end.
     */
    private class Bucket(val list: List<MingjiStore.Access>, val maxEnd: LongArray)

    /**
     * Absorbs matching calls into accesses. Input order does not matter: accesses within a bucket
     * are handled in start-time order (stable for equal starts) and calls in start-time order, so
     * the result is the same as the row-by-row reading over time-ordered accesses.
     */
    fun absorb(
        accesses: List<Pair<MingjiStore.Access, String>>,
        calls: List<Pair<MingjiStore.Call, String>>,
        ownerOf: (MingjiStore.Call) -> String?,
        recordedAs: (category: String) -> Set<String> = { emptySet() }
    ): Result {
        val room = HashMap<MingjiStore.Access, Int>()
        accesses.forEach { (a, _) -> room[a] = a.count }
        val grouped = HashMap<Pair<AppKey, String>, MutableList<MingjiStore.Access>>()
        for ((access, category) in accesses) {
            if (access.pkg == null) continue
            grouped.getOrPut(AppKey(access.uid, access.pkg) to category) { ArrayList() } += access
        }
        val byKey = HashMap<Pair<AppKey, String>, Bucket>(grouped.size)
        for ((k, list) in grouped) {
            val ordered = if (isSortedByStart(list)) list else list.sortedBy { it.t }
            val maxEnd = LongArray(ordered.size)
            var furthest = Long.MIN_VALUE
            for (i in ordered.indices) {
                val a = ordered[i]
                val end = maxOf(a.t, a.end)
                if (end > furthest) furthest = end
                maxEnd[i] = furthest
            }
            byKey[k] = Bucket(ordered, maxEnd)
        }
        val absorbed = LinkedHashMap<MingjiStore.Access, MutableList<MingjiStore.Call>>()
        val left = ArrayList<Pair<MingjiStore.Call, String>>()
        for (entry in calls.sortedBy { it.first.t }) {
            val (call, category) = entry
            var remaining = call.count
            val key = AppKey(call.uid, ownerOf(call))
            val categories = ArrayList<String>(1 + recordedAs(category).size)
            categories += category
            for (other in recordedAs(category)) if (other != category) categories += other
            for (c in categories) {
                val bucket = byKey[key to c] ?: continue
                val limit = call.end + SLACK_MS
                var i = firstReaching(bucket.maxEnd, call.t - SLACK_MS)
                while (remaining > 0 && i < bucket.list.size && bucket.list[i].t <= limit) {
                    val a = bucket.list[i++]
                    if (call.t > maxOf(a.t, a.end) + SLACK_MS) continue
                    val take = minOf(remaining, room.getValue(a))
                    if (take == 0) continue
                    room[a] = room.getValue(a) - take
                    remaining -= take
                    absorbed.getOrPut(a) { ArrayList() } += call.copy(count = take)
                }
                if (remaining == 0) break
            }
            if (remaining > 0) left += (if (remaining == call.count) call else call.copy(count = remaining)) to category
        }
        return Result(left, absorbed)
    }

    private fun isSortedByStart(list: List<MingjiStore.Access>): Boolean {
        for (i in 1 until list.size) if (list[i].t < list[i - 1].t) return false
        return true
    }

    /** The first index whose prefix of accesses reaches back to [limit], or the size when none does. */
    private fun firstReaching(maxEnd: LongArray, limit: Long): Int {
        var low = 0
        var high = maxEnd.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (maxEnd[mid] >= limit) high = mid else low = mid + 1
        }
        return low
    }
}