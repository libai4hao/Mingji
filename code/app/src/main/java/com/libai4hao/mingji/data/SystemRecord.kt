// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

/**
 * The system's own per-access record repeats what the monitor saw while it ran. Where both hold the
 * same access, the monitor's row, which knows more (the screen, how often within its minute), stands
 * for both; the system's row counts only where the monitor saw nothing of it.
 *
 * Same access: one operation, UID, package and attribution tag, at overlapping times. The monitor folds repeats into
 * one row spanning up to a minute, so its whole span is compared, not its start. Many phones keep the
 * record's times to the minute, so the access may lie up to a minute after the time the record gives.
 * Only a confirmed direct observation can stand for a system record.
 */
object SystemRecord {
    /** Clock slack between the two sources. */
    const val SLACK_MS = 2_000L
    /** How far a record time kept to the minute may lie before the access it stands for. */
    const val MINUTE_MS = 60_000L

    /** Earliest start and latest end of monitor rows that can cover a record row in [from, to]. */
    fun monitorWindow(from: Long, to: Long): Pair<Long, Long> =
        from - SLACK_MS to (if (to == Long.MAX_VALUE) to else to + MINUTE_MS + SLACK_MS)

    /**
     * [rows] without the system's rows that a row in [monitor] already stands for. [monitor] holds the
     * monitor's rows around [rows], which may reach past them at either end.
     */
    fun withoutRepeats(rows: List<MingjiStore.Access>, monitor: List<MingjiStore.Access>): List<MingjiStore.Access> {
        if (rows.none { it.source == SYSTEM }) return rows
        val repeats = Repeats()
        monitor.sortedBy { it.t }.forEach(repeats::add)
        return rows.filterNot(repeats::covers)
    }

    /**
     * What the monitor's rows say about the system's rows, filled as the monitor's rows are read in
     * time order. [covers] tells whether a row of the system's record is one the monitor already saw;
     * [undecided] whether a row read at a later time could still change that answer.
     */
    class Repeats {
        private val spans = HashMap<Key, Spans>()

        fun add(row: MingjiStore.Access) {
            if (row.source in MONITOR && row.allowed && !row.proxied) {
                spans.getOrPut(Key(row.op, row.uid, row.pkg, row.attr)) { Spans() }.add(row)
            }
        }

        fun covers(a: MingjiStore.Access): Boolean = a.source == SYSTEM &&
            spans[Key(a.op, a.uid, a.pkg, a.attr)]?.overlaps(a.t - SLACK_MS, maxOf(a.t, a.end) + MINUTE_MS + SLACK_MS) == true

        fun undecided(a: MingjiStore.Access, readAt: Long): Boolean =
            a.source == SYSTEM && readAt <= maxOf(a.t, a.end) + MINUTE_MS + SLACK_MS
    }

    private data class Key(val op: String, val uid: Int, val pkg: String?, val attr: String?)

    /** Monitor rows of one key by start, with the latest end among each prefix; added by start. */
    private class Spans {
        private var starts = LongArray(8)
        private var latestEnd = LongArray(8)
        private var size = 0

        fun add(row: MingjiStore.Access) {
            if (size == starts.size) {
                starts = starts.copyOf(size * 2)
                latestEnd = latestEnd.copyOf(size * 2)
            }
            starts[size] = row.t
            latestEnd[size] = maxOf(if (size == 0) Long.MIN_VALUE else latestEnd[size - 1], row.t, row.end)
            size++
        }

        /** Whether any span meets [lo, hi]: among those starting by [hi], the latest end reaches [lo]. */
        fun overlaps(lo: Long, hi: Long): Boolean {
            var low = 0
            var high = size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (starts[mid] <= hi) low = mid + 1 else high = mid
            }
            return low > 0 && latestEnd[low - 1] >= lo
        }
    }

    private const val SYSTEM = "system"
    private val MONITOR = setOf("live", "active")
}
