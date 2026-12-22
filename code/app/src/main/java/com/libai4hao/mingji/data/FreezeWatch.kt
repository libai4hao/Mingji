// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import android.os.SystemClock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Watches apps frozen from here for ones the monitor now reads running free.
 *
 * It owns the pacing (at most every [EVERY_MS]) and what is written for each lapse: the lapse itself
 * once, then the automatic refreeze when auto-refreeze is on and the app may be frozen at all — every
 * attempt is audited, whether it worked or not. It reads the management record and the monitor's
 * package list under the management [lock], so a change made here meanwhile is never taken for a
 * lapse, and it only reads what the monitor listed — an app the monitor did not read is left alone.
 */
class FreezeWatch(
    private val lock: Mutex,
    private val records: () -> List<MingjiStore.UserAction>,
    private val packages: () -> List<ShellPackage>,
    private val autoRefreeze: () -> Boolean,
    private val canFreeze: (String) -> Boolean,
    /**
     * When [pkg]'s newest unfreeze ended unconfirmed (it may have taken effect although the record
     * still shows the app frozen), or null when there is none; see [MingjiStorage.latestUnconfirmedUnfreeze].
     */
    private val unconfirmedUnfreezeAt: (String) -> Long?,
    /** Marks the shell's package list stale, after a lapse was found. */
    private val shellListStale: () -> Unit,
    private val record: (Long, Int, String, MingjiStore.PackageEvent) -> Unit,
    /** Writes the audit row of an automatic refreeze attempt, whether it worked or not. */
    private val audit: (MingjiStore.UserAction) -> Unit,
    private val now: () -> Long = { SystemClock.elapsedRealtime() }
) {
    /** How an automatic refreeze attempt ended; [result] names it as the management log does. */
    data class Refreeze(val ok: Boolean, val result: String, val identity: String? = null, val detail: String? = null)

    private var checked = false
    private var checkedAt = 0L

    /** Looks again on the next [check] rather than waiting out the pace. */
    fun reset() {
        checked = false
    }

    /**
     * The lapsed apps dealt with, or none when it is not yet time to look or nothing lapsed.
     * [freezeAgain] freezes [pkg] again as the monitor; its answer is what gets recorded.
     */
    suspend fun check(freezeAgain: (String) -> Refreeze): List<ShellPackage> {
        val at = now()
        if (checked && at - checkedAt < EVERY_MS) return emptyList()
        checked = true
        checkedAt = at
        val lapsed = lock.withLock {
            val records = records()
            val standings = Freezes.standings(records)
            if (standings.values.none { it.first == Freezes.Standing.FROZEN }) return@withLock emptyList()
            val lapsed = Freezes.lapsed(records, packages())
            lapsed.forEach { p ->
                val t = System.currentTimeMillis()
                record(t, p.uid, p.pkg, MingjiStore.PackageEvent.LAPSED)
                if (!autoRefreeze() || !canFreeze(p.pkg)) return@forEach
                // The user may have unfrozen the app with an answer that never arrived: the timeline
                // still ends in a freeze because only confirmed actions are in it. Do not undo that.
                val uncertain = unconfirmedUnfreezeAt(p.pkg)
                if (uncertain != null && uncertain >= (standings[p.pkg]?.second?.t ?: 0L)) return@forEach
                val attempt = freezeAgain(p.pkg)
                audit(MingjiStore.UserAction(
                    t = t, uid = p.uid, pkg = p.pkg, action = ManageAction.DISABLE.id,
                    ok = attempt.ok, result = attempt.result, identity = attempt.identity,
                    scope = Management.SCOPE_USER, detail = attempt.detail,
                    requested = ManageAction.DISABLE.id, keepData = false, resetUpdates = false, auto = true
                ))
                if (attempt.ok) record(System.currentTimeMillis(), p.uid, p.pkg, MingjiStore.PackageEvent.REFROZEN)
            }
            if (lapsed.isNotEmpty()) shellListStale()
            lapsed
        }
        return lapsed
    }

    companion object {
        /** Runs at most this often; the monitor is the only reader of every app's state. */
        const val EVERY_MS = 5 * 60_000L
    }
}
