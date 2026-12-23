// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.ProbeProtocol

/**
 * How much of a monitoring session the monitor actually covered. The monitor notes "start" when it
 * launches, "alive" every few minutes and "stop" when it is stopped; two consecutive notes no more
 * than [MAX_GAP_MS] apart mean it ran in between. A longer silence is an interruption (a reboot,
 * Wireless debugging turned off), unless the heartbeat that ends the silence says the device slept
 * through it: the monitor was alive, only its notes were late. A start inside the session is held to
 * the same silence, so the monitor ending by itself when its APK is replaced — and coming back at
 * once — is a handover, not a break. A note that the tracer broke ([ProbeProtocol.TRACE_GAP]) is
 * neither: the monitor kept running, only its calls are missing for that session, so it is counted
 * on its own. A note that watching process starts broke off ([ProbeProtocol.PROC_GAP]) is counted
 * apart in the same way: process starts are missing, the monitor itself kept running.
 */
object Coverage {
    /** Heartbeats come every five minutes; one and a half periods of silence is a gap. */
    const val MAX_GAP_MS = 7 * 60_000L + 30_000L

    /** [spans]: the stretches the monitor ran, in order; [coveredMs] is their total. */
    data class Result(
        val coveredMs: Long, val interruptions: Int, val lostEvents: Long,
        val lastSeen: Long?, val partialTrace: Boolean = false, val spans: List<LongRange> = emptyList(),
        /** Breaks in the tracing itself, where calls are missing while the monitor kept running. */
        val traceGaps: Int = 0,
        /** Breaks in watching process starts, where starts are missing while the monitor kept running. */
        val procGaps: Int = 0
    )

    /** [events] may begin up to [MAX_GAP_MS] before [start]. */
    fun compute(start: Long, end: Long?, events: List<MingjiStore.MonitorEvent>, now: Long): Result {
        val until = end ?: now
        var covered = 0L
        var interruptions = 0
        var lost = 0L
        var last: Long? = null
        var stopped = false
        var partialTrace = false
        var traceGaps = 0
        var procGaps = 0
        val spans = ArrayList<LongRange>()
        fun run(from: Long, to: Long) {
            covered += to - from
            val joined = spans.lastOrNull()
            if (joined != null && joined.last == from) spans[spans.lastIndex] = joined.first..to else spans += from..to
        }
        for (e in events.sortedBy { it.t }) {
            if (e.t > until) continue
            // A note that the spool's epoch changed says nothing about the monitor running or not.
            if (e.state == EPOCH_CHANGED) continue
            // A note that a collection profile took effect says which data was collected from then
            // on, not whether the monitor ran: neither covered time nor an interruption.
            if (e.state == ProbeProtocol.COLLECTION_CHANGED) continue
            // A capability snapshot says what the phone could see, not whether the monitor ran: same.
            if (e.state == ProbeProtocol.CAPABILITY) continue
            // The monitor usually starts just before the session opens: it was running at the start.
            if (e.t < start) {
                if (start - e.t <= MAX_GAP_MS && e.state != "lost") { last = start; stopped = e.state == "stop" }
                continue
            }
            // A tracer break says the calls of one session are missing, not that the monitor was gone:
            // it is counted apart and changes neither the covered time nor the interruptions.
            if (e.state == ProbeProtocol.TRACE_GAP) { traceGaps++; continue }
            // A break in watching process starts says starts are missing while the monitor ran: same.
            if (e.state == ProbeProtocol.PROC_GAP) { procGaps++; continue }
            if (e.state == "lost") { lost += e.reason?.toLongOrNull() ?: 0L; continue }
            val previous = last
            when {
                previous == null -> if (e.t - start <= MAX_GAP_MS) run(start, e.t)
                // A start is a restart unless the silence before it is longer than any note gets: the
                // monitor ends by itself when its APK is replaced and comes back at once, so the stop it
                // wrote just before is part of that handover rather than an interruption.
                e.state == "start" -> if (e.t - previous <= MAX_GAP_MS) run(previous, e.t) else interruptions++
                stopped -> interruptions++
                e.t - previous <= MAX_GAP_MS -> run(previous, e.t)
                e.state == "alive" && e.reason == ProbeProtocol.ALIVE_AFTER_SLEEP -> run(previous, e.t)
                else -> interruptions++
            }
            last = e.t
            stopped = e.state == "stop"
            if (stopped && e.reason == ProbeProtocol.STOP_PARTIAL_TRACE) partialTrace = true
        }
        // Still running: the time since the last note counts while it is recent.
        val tail = last
        if (end == null && tail != null && !stopped && now - tail <= MAX_GAP_MS) run(tail, now)
        return Result(covered, interruptions, lost, last, partialTrace, spans, traceGaps, procGaps)
    }
}
