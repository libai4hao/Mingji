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
 * once, then the refreeze when auto-refreeze is on and the app may be frozen at all. It reads the
 * management record and the monitor's package list under the management [lock], so a change made
 * here meanwhile is never taken for a lapse, and it only reads what the monitor listed — an app the
 * monitor did not read is left alone.
 */
class FreezeWatch(
    private val lock: Mutex,
    private val records: () -> List<MingjiStore.UserAction>,
    private val packages: () -> List<ShellPackage>,
    private val autoRefreeze: () -> Boolean,
    private val canFreeze: (String) -> Boolean,
    /** Marks the shell's package list stale, after a lapse was found. */
    private val shellListStale: () -> Unit,
    private val record: (Long, Int, String, MingjiStore.PackageEvent) -> Unit,
    private val now: () -> Long = { SystemClock.elapsedRealtime() }
) {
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
    suspend fun check(freezeAgain: (String) -> Boolean): List<ShellPackage> {
        val at = now()
        if (checked && at - checkedAt < EVERY_MS) return emptyList()
        checked = true
        checkedAt = at
        val lapsed = lock.withLock {
            val records = records()
            if (Freezes.standings(records).values.none { it.first == Freezes.Standing.FROZEN }) return@withLock emptyList()
            val lapsed = Freezes.lapsed(records, packages())
            lapsed.forEach { p ->
                record(System.currentTimeMillis(), p.uid, p.pkg, MingjiStore.PackageEvent.LAPSED)
                if (!autoRefreeze() || !canFreeze(p.pkg)) return@forEach
                if (freezeAgain(p.pkg)) record(System.currentTimeMillis(), p.uid, p.pkg, MingjiStore.PackageEvent.REFROZEN)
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
