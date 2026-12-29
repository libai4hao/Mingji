// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

/**
 * How the system's own slots and the monitor's records of a window add up: one rule, so the chart,
 * an app's categories and its total always agree.
 *
 * The two overlap: while the monitor ran, the system counted the same reads. So, per slot and per
 * app and kind of data, the larger of the two stands, never their sum. What a slot holds beyond the
 * records inside it is its [Extra]. Where the monitor saw an app's standalone requests of a kind
 * inside a slot, the records stand: a permission's use counts something else and cannot replace them.
 * A slot reaching past the window counts its share inside it, by time; nobody can tell where in a
 * slot its reads fell.
 */
object SystemShare {
    /** What [slot] adds to the window beyond the monitor's records in it; [background] is within [count]. */
    data class Extra(val slot: SystemSlot, val count: Long, val background: Long)

    /** Records per app and kind of data, by start, to be counted slot by slot. */
    private class Records(n: Int) {
        val t = LongArray(n)
        val count = LongArray(n)
        val background = LongArray(n)
        val call = BooleanArray(n)
        var size = 0
    }

    /** The part of [slot]'s count and background inside [from, to], rounded as [Activity] divides it. */
    fun inWindow(slot: SystemSlot, from: Long, to: Long): Pair<Long, Long> {
        val length = slot.to - slot.from
        val a = maxOf(slot.from, from)
        val b = minOf(slot.to, to)
        if (length <= 0) return if (slot.from in from..to) slot.count to slot.background else 0L to 0L
        if (a >= b) return 0L to 0L
        if (a == slot.from && b == slot.to) return slot.count to slot.background
        val count = slot.count * (b - slot.from) / length - slot.count * (a - slot.from) / length
        val behind = (slot.background * (b - slot.from) / length - slot.background * (a - slot.from) / length)
            .coerceIn(0L, count)
        return count to behind
    }

    /**
     * Each slot's [Extra] over [from, to], for the monitor's [entries] (one app's or every app's).
     * Refused attempts gave nothing and are not records here. [routine] keys never count background.
     */
    fun extras(entries: List<LogEntry>, slots: List<SystemSlot>, from: Long, to: Long,
               routine: Set<AppKey> = emptySet(), category: String? = null): List<Extra> {
        if (slots.isEmpty()) return emptyList()
        val wanted = slots.mapTo(HashSet()) { it.key to it.category }
        val sizes = HashMap<Pair<AppKey, String>, Int>()
        fun each(visit: (AppKey, String, Long, Long, Boolean, Boolean) -> Unit) {
            for (e in entries) {
                val members = (e.item as? TimelineItem.Segment)?.members ?: listOf(e.item)
                for (m in members) when (m) {
                    is TimelineItem.AccessItem -> if (!m.access.denied) visit(e.key, m.category, m.access.t,
                        m.access.count.toLong(), Behavior.unattended(m.access.state, m.access.screen), false)
                    is TimelineItem.CallItem -> visit(e.key, m.category, m.call.t, m.call.count.toLong(),
                        Behavior.unattended(m.call.state, m.call.screen), true)
                    else -> Unit
                }
            }
        }
        each { key, c, t, _, _, _ -> if (t in from..to && (key to c) in wanted) sizes.merge(key to c, 1, Int::plus) }
        val byKey = sizes.mapValues { Records(it.value) }
        each { key, c, t, n, behind, call ->
            if (t !in from..to) return@each
            val r = byKey[key to c] ?: return@each
            val i = r.size++
            r.t[i] = t; r.count[i] = n; r.background[i] = if (behind && key !in routine) n else 0L; r.call[i] = call
        }
        byKey.values.forEach { r -> sortByTime(r) }
        return slots.mapNotNull { s ->
            if (category != null && s.category != category) return@mapNotNull null
            val (share, shareBehind) = inWindow(s, from, to)
            if (share <= 0L) return@mapNotNull null
            val r = byKey[s.key to s.category]
            var recorded = 0L
            var recordedBehind = 0L
            if (r != null) {
                // Records are the window's already; a slot runs from its start up to, not including, its end.
                var i = lowerBound(r, s.from)
                while (i < r.size && r.t[i] < s.to) {
                    if (r.call[i]) return@mapNotNull null
                    recorded += r.count[i]
                    recordedBehind += r.background[i]
                    i++
                }
            }
            val extra = share - recorded
            if (extra <= 0L) return@mapNotNull null
            val behindSystem = if (s.key in routine) 0L else shareBehind
            val behind = (maxOf(recordedBehind, behindSystem).coerceAtMost(recorded + extra) - recordedBehind).coerceIn(0L, extra)
            Extra(s, extra, behind)
        }
    }

    private fun lowerBound(r: Records, t: Long): Int {
        var lo = 0
        var hi = r.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (r.t[mid] < t) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun sortByTime(r: Records) {
        // Summary entries are merged in time order, so this usually returns without allocating.
        var sorted = true
        for (i in 1 until r.size) if (r.t[i] < r.t[i - 1]) { sorted = false; break }
        if (sorted) return
        val order = (0 until r.size).sortedBy { r.t[it] }
        val t = LongArray(r.size)
        val count = LongArray(r.size)
        val background = LongArray(r.size)
        val call = BooleanArray(r.size)
        for (k in order.indices) {
            val i = order[k]
            t[k] = r.t[i]; count[k] = r.count[i]; background[k] = r.background[i]; call[k] = r.call[i]
        }
        System.arraycopy(t, 0, r.t, 0, r.size)
        System.arraycopy(count, 0, r.count, 0, r.size)
        System.arraycopy(background, 0, r.background, 0, r.size)
        System.arraycopy(call, 0, r.call, 0, r.size)
    }
}
