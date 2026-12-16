// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

/**
 * The time the report covers: one session, or a span reaching back from [now].
 *
 * Kept out of [MonitorController] so the window a report is built for can be checked on its own,
 * apart from the state that decides which session and range are on show.
 */
internal fun reportWindow(
    range: MonitorController.Range, session: MonitorController.SessionView?, now: Long, keptDays: Int
): Pair<Long, Long> = when (range) {
    // A session that has just been opened covers nothing yet; it is shown as running from its start.
    // Records are kept for keptDays: a session that began earlier is shown from the oldest day still
    // kept, so its overview agrees with the records, the ranking and the export.
    MonitorController.Range.SESSION -> session?.let {
        val end = it.session.end ?: now
        minOf(maxOf(it.session.start, daysEndingToday(now, keptDays)), end) to end
    } ?: (now to now)
    MonitorController.Range.TODAY -> daysEndingToday(now, 1) to now
    MonitorController.Range.WEEK -> daysEndingToday(now, 7) to now
    MonitorController.Range.MONTH -> daysEndingToday(now, keptDays) to now
}

/**
 * Local midnight [days] - 1 days before today's: the day is the local calendar's, so a daylight
 * saving change makes it 23 or 25 hours long rather than shifting the boundary.
 */
internal fun daysEndingToday(now: Long, days: Int): Long = java.util.Calendar.getInstance().apply {
    timeInMillis = now
    set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
    set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    add(java.util.Calendar.DAY_OF_YEAR, 1 - days)
}.timeInMillis
