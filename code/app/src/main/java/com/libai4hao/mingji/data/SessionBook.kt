// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

/**
 * When a session opens, when it ends, and the count that tells a report begun before either apart.
 *
 * The store is reached through the functions given rather than held, so the book's own rules — at most
 * one open session, endings that only touch open ones, a change counted once per opening or ending —
 * are decided here and can be tested without a database.
 */
class SessionBook(
    private val sessions: () -> List<MingjiStore.Session>,
    private val startSession: (Long) -> Long,
    private val endSession: (Long, Long) -> Unit,
    private val lock: Any = Any()
) {
    /**
     * Counts openings and endings. Read before a report is built and once more before it is shown: a
     * report begun before a change is not shown, since the next rebuild will carry it.
     */
    @Volatile
    private var changes = 0

    val changesSoFar: Int get() = changes

    fun openSession(): MingjiStore.Session? = sessions().firstOrNull { it.end == null }

    fun hasOpenSession(): Boolean = openSession() != null

    /** Opens a session at [now] unless one is open; returns whether it opened one. */
    fun open(now: Long): Boolean {
        if (hasOpenSession()) return false
        startSession(now).let { }
        count()
        return true
    }

    /** Ends every open session at [now]; returns how many were ended. */
    fun endAll(now: Long): Int {
        val open = sessions().filter { it.end == null }
        if (open.isEmpty()) return 0
        open.forEach { endSession(it.id, now) }
        count()
        return open.size
    }

    /** Whether a report begun when [changesSoFar] read [snapshot] is still the one to show. */
    fun unchangedSince(snapshot: Int): Boolean = changes == snapshot

    private fun count() = synchronized(lock) { changes++ }
}
