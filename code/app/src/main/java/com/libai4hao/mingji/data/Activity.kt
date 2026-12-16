// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

/** What one slot raised for attention: records per attention item, and the apps behind them. */
data class Hits(val byItem: Map<String, Int>, val apps: Set<AppKey>) {
    val total: Int get() = byItem.values.sum()
}

/**
 * A window told slot by slot: the reads and calls of personal data in each ([buckets]), whether the
 * monitor watched any of it ([covered]), and what each slot raised for attention ([hits]). A slot the
 * monitor did not watch and that holds no record is a gap, not a quiet stretch; slots after [until]
 * are still to come.
 */
class Activity(val buckets: Buckets, val covered: BooleanArray, val hits: List<Hits>, val until: Long,
               private val offsetMs: (Long) -> Long = Behavior::localOffset,
               /** Of each slot's records, those made while the app was not in front of the user. */
               val background: IntArray = IntArray(buckets.size),
               /** Slots whose count is a share of a longer count of the system's, divided by time. */
               val shared: BooleanArray = BooleanArray(buckets.size)) {
    val size: Int get() = buckets.size

    /** Records per slot; null for a gap or a slot still to come. */
    val values: List<Int?> = (0 until buckets.size).map { i ->
        val count = buckets.total[i]
        when {
            startOf(i) > until -> null
            count == 0 && !covered[i] -> null
            else -> count
        }
    }

    fun startOf(i: Int): Long = Behavior.startOf(buckets, i, offsetMs)

    /** Whether slot [i] holds a count the monitor did not watch: only the system's own record tells it. */
    fun fromSystem(i: Int): Boolean = values[i] != null && !covered[i]

    /** Every record over the window, gaps aside. */
    val total: Int get() = values.sumOf { it ?: 0 }

    /** Records made in the background over the window, gaps aside. */
    val backgroundTotal: Int get() = values.indices.sumOf { if (values[it] == null) 0 else background[it] }

    /** Whether slot [i] holds no record and was not watched, as opposed to being still to come. */
    fun unrecorded(i: Int): Boolean = values[i] == null && startOf(i) <= until

    companion object {
        /**
         * [entries]: the window's records, every app's or one app's; [attention] and [apps] tell which
         * apps were raised for what, so a slot only counts what made an app's item. [spans] are the
         * stretches the monitor ran. Attention by background reads and by uploads is placed at each
         * record; frequent reads at the start of the busiest 60 minutes that reached the threshold. The
         * system's long-term counts ([system]) are placed in the slot that holds the middle of theirs, when
         * theirs lies in the window and is no longer than ours; any other is divided by time over the
         * slots it covers, and those slots are marked [shared]. Only what a slot holds beyond the
         * records in it is placed ([SystemShare]): the two overlap, so they are never added up. [category], when given, keeps only that kind of data.
         */
        fun of(
            entries: List<LogEntry>, attention: List<Attention>, apps: List<AppSummary>,
            from: Long, to: Long, spans: List<LongRange>, system: List<SystemSlot> = emptyList(),
            category: String? = null, routineKinds: Set<String> = emptySet(),
            offsetMs: (Long) -> Long = Behavior::localOffset
        ): Activity {
            // Routine system callers have no app state to speak of: their records never count as background.
            val routine = apps.filter { it.kind.id in routineKinds }.map { it.key }.toSet()
            fun keep(item: TimelineItem) = category == null || when (item) {
                is TimelineItem.AccessItem -> item.category == category
                is TimelineItem.CallItem -> item.category == category
                else -> false
            }
            val flat = entries.flatMap { e ->
                ((e.item as? TimelineItem.Segment)?.members ?: listOf(e.item)).filter(::keep).map { LogEntry(e.key, it) }
            }
            // A refused attempt gave the app nothing: the chart counts what went through.
            val plotted = flat.map { it.item }.filter { (it as? TimelineItem.AccessItem)?.access?.denied != true }
            val buckets = Behavior.chart(plotted, from, to, offsetMs = offsetMs)
            val covered = BooleanArray(buckets.size)
            spans.forEach { span ->
                val a = maxOf(span.first, from)
                val b = minOf(span.last, to)
                if (a >= b) return@forEach
                val first = Behavior.index(buckets, a, offsetMs).coerceAtLeast(0)
                val last = Behavior.index(buckets, b - 1, offsetMs).coerceAtMost(buckets.size - 1)
                for (i in first..last) covered[i] = true
            }

            val raised = attention.associate { it.id to it.apps.toSet() }
            val counts = Array(buckets.size) { HashMap<String, Int>() }
            val background = IntArray(buckets.size)
            fun behind(key: AppKey, t: Long, n: Int) {
                if (key in routine) return
                val i = Behavior.index(buckets, t, offsetMs)
                if (i in 0 until buckets.size) background[i] += n
            }
            val who = Array(buckets.size) { HashSet<AppKey>() }
            fun add(item: String, key: AppKey, t: Long, n: Int) {
                if (key !in raised[item].orEmpty() || n <= 0) return
                val i = Behavior.index(buckets, t, offsetMs)
                if (i !in 0 until buckets.size) return
                counts[i].merge(item, n, Int::plus)
                who[i] += key
            }
            flat.forEach { entry ->
                entry.item.let { item ->
                    when (item) {
                        is TimelineItem.AccessItem -> with(item.access) {
                            if (!denied && ReportBuilder.isUnattended(state, screen)) {
                                add(AttentionRules.BACKGROUND, entry.key, t, count)
                                behind(entry.key, t, count)
                            }
                        }
                        is TimelineItem.CallItem -> with(item.call) {
                            if (ReportBuilder.isUnattended(state, screen)) {
                                add(AttentionRules.BACKGROUND, entry.key, t, count)
                                behind(entry.key, t, count)
                            }
                        }
                        is TimelineItem.NetItem -> if (item.sentInBackground) add(AttentionRules.SENT_IN_BACKGROUND, entry.key, item.t, 1)
                        else -> Unit
                    }
                }
            }
            val keys = entries.map { it.key }.toSet()
            apps.filter { it.key in keys }.forEach { app ->
                app.frequent?.takeIf { category == null || it.category == category }?.let { add(AttentionRules.FREQUENT, app.key, it.from, it.count) }
                app.frequentDenied?.takeIf { category == null || it.category == category }
                    ?.let { add(AttentionRules.FREQUENT_DENIED, app.key, it.from, it.count) }
            }
            // What the system's slots hold beyond the records in them, by the rule every count shares.
            val raisedBackground = raised[AttentionRules.BACKGROUND].orEmpty()
            val shared = BooleanArray(buckets.size)
            fun place(i: Int, count: Long, behind: Long) {
                buckets.total[i] = (buckets.total[i] + count).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                background[i] = (background[i] + behind).coerceAtMost(buckets.total[i].toLong()).toInt()
            }
            for (x in SystemShare.extras(entries, system, from, to, routine, category)) {
                val s = x.slot
                // The system cuts its own slots (a quarter hour lately, about a day or longer before),
                // not on our boundaries: one inside the window and no longer than ours, give or take a
                // tenth, goes where its middle falls. Any other is divided by time over the slots it
                // covers within the window; where within it nobody can tell, so it is drawn apart and
                // raises nothing.
                if (s.from >= from && s.to <= to && s.to - s.from <= buckets.stepMs + buckets.stepMs / 10) {
                    val i = Behavior.index(buckets, s.from + (s.to - s.from) / 2, offsetMs)
                    if (i !in 0 until buckets.size) continue
                    place(i, x.count, x.background)
                    if (s.key in raisedBackground && x.background > 0) {
                        counts[i].merge(AttentionRules.BACKGROUND, x.background.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), Int::plus)
                        who[i] += s.key
                    }
                } else {
                    val part = SystemSlot(maxOf(s.from, from), minOf(s.to, to), s.key, s.category, x.count, x.background)
                    share(part, buckets, from, to, offsetMs) { i, count, behind ->
                        place(i, count, behind)
                        shared[i] = true
                    }
                }
            }
            val hits = (0 until buckets.size).map { Hits(counts[it], who[it]) }
            return Activity(buckets, covered, hits, to, offsetMs, background, shared)
        }

        /**
         * [slot]'s count and background part divided over the buckets it overlaps between [from] and
         * [to], in proportion to the time of each; rounded as it goes, so the shares add up.
         */
        private fun share(slot: SystemSlot, buckets: Buckets, from: Long, to: Long, offsetMs: (Long) -> Long,
                          place: (Int, Long, Long) -> Unit) {
            val length = slot.to - slot.from
            val a = maxOf(slot.from, from)
            val b = minOf(slot.to, to)
            if (length <= 0 || a >= b) return
            val first = Behavior.index(buckets, a, offsetMs).coerceAtLeast(0)
            val last = Behavior.index(buckets, b - 1, offsetMs).coerceAtMost(buckets.size - 1)
            var covered = a - slot.from
            var count = slot.count * covered / length
            var behind = slot.background * covered / length
            for (i in first..last) {
                val end = minOf(b, Behavior.startOf(buckets, i + 1, offsetMs))
                covered = end - slot.from
                val nextCount = slot.count * covered / length
                val nextBehind = slot.background * covered / length
                if (nextCount > count) place(i, nextCount - count, nextBehind - behind)
                count = nextCount
                behind = nextBehind
            }
        }
    }
}
