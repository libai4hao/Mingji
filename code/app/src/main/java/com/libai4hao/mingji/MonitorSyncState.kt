// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex

/**
 * Owns the sync and report-rebuild state: the lock that serialises pulling records and rebuilding
 * the report, when pruning and rebuilding last ran and what they cost, and which timelines are
 * scrolling. The controller keeps only the operations; the fields below are accessed under [withLock]
 * or [tryWithLock].
 */
internal class MonitorSyncState {
    private val mutex = Mutex()
    private val scrollingTimelines = ConcurrentHashMap.newKeySet<Any>()

    var pendingLive = false
    var prunedAt = 0L
    var rebuiltAt = 0L
    var rebuildCostMs = 0L
    var liveCostMs = 0L
    var rebuilds = 0

    suspend fun <T> withLock(block: suspend () -> T): T {
        mutex.lock()
        try {
            return block()
        } finally {
            mutex.unlock()
        }
    }

    /** Runs [block] only when no sync holds the lock; true when it ran. */
    suspend fun tryWithLock(block: suspend () -> Unit): Boolean {
        if (!mutex.tryLock()) return false
        try {
            block()
        } finally {
            mutex.unlock()
        }
        return true
    }

    /** Collecting and storing keep running while the UI is busy moving through older records. */
    fun timelineScrolling(owner: Any, scrolling: Boolean) {
        if (scrolling) scrollingTimelines.add(owner) else scrollingTimelines.remove(owner)
    }

    val isTimelineScrolling: Boolean get() = scrollingTimelines.isNotEmpty()

    fun markLivePulled(changed: Boolean) {
        pendingLive = pendingLive || changed
    }

    fun markRebuilt(startedAt: Long, finishedAt: Long) {
        rebuiltAt = finishedAt
        rebuildCostMs = finishedAt - startedAt
        rebuilds++
        pendingLive = false
    }
}