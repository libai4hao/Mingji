// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import java.time.Instant
import java.time.ZoneId

/**
 * Per-day, per-app, per-category totals of accesses that outlive the 30-day detail window: the
 * `daily_agg` table, kept for [KEEP_DAYS] days by local calendar day.
 *
 * They are a trend only: no times, no individual records, no evidence levels. A day is the local
 * date of the access's start, never a UTC date. [Row.count] is what went through, [Row.denied] what
 * was refused, and [Row.background] what went through while the app was not in use.
 */
object DailyAgg {
    const val KEEP_DAYS = 180
    const val DAY_MS = 24 * 3_600_000L
    private const val PERSISTENT = "pers"
    private val UNATTENDED = setOf("fgsvc", "bg", "cch", "gone")

    data class Row(
        val day: String, val uid: Int, val pkg: String, val category: String,
        val count: Long, val denied: Long, val background: Long, val lastT: Long
    )

    /** All apps of one local day added up. */
    data class Total(val day: String, val count: Long, val denied: Long, val background: Long)

    /** The local calendar date of [t] as `YYYY-MM-DD`, the day boundary the record uses. */
    fun dayOf(t: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(t).atZone(zone).toLocalDate().toString()

    /** The same meaning as the report's "not in use": a background state or the screen off, not the system itself. */
    fun unattended(state: String?, screen: Boolean?): Boolean =
        state != PERSISTENT && (state in UNATTENDED || screen == false)

    /** Rows summed per day, oldest first. */
    fun summarize(rows: List<Row>): List<Total> = rows.groupBy { it.day }.map { (day, list) ->
        Total(day, list.sumOf { it.count }, list.sumOf { it.denied }, list.sumOf { it.background })
    }.sortedBy { it.day }

    /** Whole days strictly before [before] within the kept window, summed per day. */
    fun earlier(store: MingjiStorage, before: Long, zone: ZoneId = ZoneId.systemDefault()): List<Total> {
        val date = Instant.ofEpochMilli(before).atZone(zone).toLocalDate()
        return summarize(store.dailyCounts(date.minusDays(KEEP_DAYS.toLong()).toString(), date.minusDays(1).toString()))
    }
}