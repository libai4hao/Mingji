// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

/**
 * Collects the stretches in which a record was not being taken into one note per interrupted
 * stretch, carrying both ends: where the miss began and where records were kept again (or the
 * watcher stopped). A failure that repeats while the stretch is open — a start retried every few
 * minutes, every failed trace read of a session — extends the same stretch instead of noting
 * another break, and a miss that reaches back before the stretch's start moves the start.
 *
 * The caller passes wall-clock milliseconds and writes the note in [emit]. Use is confined to one
 * thread; the note goes out when the stretch closes, so an open stretch leaves no note until then.
 */
internal class GapStretch(private val emit: (from: Long, until: Long, reason: String) -> Unit) {
    private var from = 0L
    private var until = 0L
    private var reason: String? = null

    /** The record was missed from [from] to [until] because of [reason]; joins the stretch open, if any. */
    fun miss(from: Long, until: Long, reason: String) {
        if (this.reason == null) {
            this.reason = reason
            this.from = from
            this.until = maxOf(from, until)
        } else {
            this.from = minOf(this.from, from)
            this.until = maxOf(this.until, until)
        }
    }

    /**
     * The record was kept again, or the watcher stopped, at [at]: an open stretch ends there (at
     * the later of [at] and the last known miss) and is written if it covers any time at all.
     */
    fun close(at: Long) {
        val why = reason ?: return
        val start = from
        val end = maxOf(until, at)
        reason = null
        from = 0L
        until = 0L
        if (end > start) emit(start, end, why)
    }
}