// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import java.util.TreeSet

/**
 * Owns the build state of the hourly summary cache: the rebuild lock, the background queue with its
 * worker flag, and the per-hour failure cooldown. A report asks [prepare] for the hours that are
 * ready and reads those from the store; every write to `hour_summary` goes through one of
 * [HourSummaryBuilder]'s builds, so one hour is rebuilt by one caller at a time and a failure on the
 * synchronous or background path is recorded and reported the same way.
 *
 * Lock order: [hourSummaryLock] before [summaryBuildLock]. [computeHourRows] runs while
 * [hourSummaryLock] is held.
 */
internal class HourSummaryBuilder(
    private val store: MingjiStorage,
    private val computeHourRows: (Long) -> List<HourSummaryRow>,
    private val onHourBuildFailure: (Long, Throwable) -> Unit
) {
    private val hourSummaryLock = Any()

    /** Hours queued for the background hour builder; [summaryBuildLock] guards the queue and worker flag. */
    private val summaryBuildLock = Any()
    private val summaryBuildQueue = TreeSet<Long>()
    private var summaryBuildVersion: String? = null
    private var summaryBuildRunning = false

    /** Hours whose rebuild failed recently, retried after a minute instead of every refresh. */
    private val failedHourUntil = HashMap<Long, Long>()

    /**
     * Prepares cached hourly rows for whole hours in [fromHour]..[toHour) and answers which hours
     * are ready to read. Built and clean hours are ready at once; hours with no raw row at all are
     * marked built by one query instead of being classified one by one; a few missing or dirty hours
     * are rebuilt here as before. When many hours need building (a rule, exclusion or provider change
     * discards them all), the newest hour is rebuilt here and the rest are queued for a background
     * worker, newest first; until an hour is built the caller classifies it from raw records, so
     * every report stays exact meanwhile.
     *
     * [version] is the cache key of [HourSummaryRow]; a store whose summary version differs is reset
     * before anything is rebuilt or queued.
     */
    fun prepare(fromHour: Long, toHour: Long, version: String): Set<Long> {
        val failures = ArrayList<Pair<Long, Throwable>>()
        val ready = synchronized(hourSummaryLock) {
            if (store.hourSummaryVersion() != version) {
                store.resetHourSummaries(version)
                synchronized(summaryBuildLock) { failedHourUntil.clear() }
            }
            val ready = HashSet<Long>()
            val missing = ArrayList<Long>()
            val built = store.hourSummaryBuiltHours(fromHour, toHour)
            val dirty = store.hourSummaryDirtyHours(fromHour, toHour)
            var hour = fromHour
            while (hour < toHour) {
                if (hour in built && hour !in dirty) ready += hour else missing += hour
                hour += HourSummaryRow.HOUR_MS
            }
            if (missing.isEmpty()) return@synchronized ready
            // One query over the raw tables skips every hour that holds nothing to summarise.
            val nonEmpty = store.hoursWithRows(missing.first(), missing.last() + HourSummaryRow.HOUR_MS)
            if (nonEmpty != null) {
                val empty = missing.filter { it !in nonEmpty }
                if (empty.isNotEmpty()) {
                    val marked = store.markHoursBuiltEmpty(empty)
                    if (marked.isNotEmpty()) {
                        ready += marked
                        missing.removeAll(marked)
                    }
                    if (missing.isEmpty()) return@synchronized ready
                }
            }
            val now = System.currentTimeMillis()
            if (missing.size <= SYNC_BUILD_LIMIT) {
                for (h in missing) {
                    if (hourBuildSuppressed(h, now)) continue
                    if (rebuildHourOrRecordFailure(h, failures)) ready += h
                }
            } else {
                // The newest hour is what the running session and today's views read first: build it here.
                val newest = missing.removeAt(missing.lastIndex)
                if (!hourBuildSuppressed(newest, now) && rebuildHourOrRecordFailure(newest, failures)) {
                    ready += newest
                } else {
                    missing += newest
                }
                scheduleHourBuilds(missing, version)
            }
            ready
        }
        for ((hour, error) in failures) onHourBuildFailure(hour, error)
        return ready
    }

    /** Whether a recent failure put [hour] in its retry cooldown; called while holding [hourSummaryLock]. */
    private fun hourBuildSuppressed(hour: Long, now: Long): Boolean = synchronized(summaryBuildLock) {
        if (failedHourUntil.isNotEmpty()) failedHourUntil.entries.removeAll { it.value <= now }
        (failedHourUntil[hour] ?: 0L) > now
    }

    /**
     * Rebuilds one hour for the calling thread; a failure is recorded for a retry after [HOUR_BUILD_RETRY_MS]
     * instead of escaping into the report caller. Called while holding [hourSummaryLock].
     */
    private fun rebuildHourOrRecordFailure(hour: Long, failures: MutableList<Pair<Long, Throwable>>): Boolean {
        val result = runCatching { store.rebuildHourSummary(hour) { computeHourRows(hour) } }
        val error = result.exceptionOrNull() ?: return result.getOrDefault(false)
        synchronized(summaryBuildLock) {
            failedHourUntil[hour] = System.currentTimeMillis() + HOUR_BUILD_RETRY_MS
        }
        failures += hour to error
        return false
    }

    /** Queues hours for the background worker; called while holding [hourSummaryLock]. */
    private fun scheduleHourBuilds(hours: List<Long>, version: String) {
        synchronized(summaryBuildLock) {
            val now = System.currentTimeMillis()
            if (failedHourUntil.isNotEmpty()) failedHourUntil.entries.removeAll { it.value <= now }
            if (summaryBuildVersion != version) {
                summaryBuildQueue.clear()
                summaryBuildVersion = version
            }
            val eligible = hours.filter { (failedHourUntil[it] ?: 0L) <= now }
            if (eligible.isEmpty()) return
            summaryBuildQueue.addAll(eligible)
            if (!summaryBuildRunning) {
                summaryBuildRunning = true
                val thread = Thread(::runHourBuilds, "mingji-hour-summary")
                thread.isDaemon = true
                thread.start()
            }
        }
    }

    /**
     * Builds queued hours one by one, newest first, with a short pause between them so other work is
     * not starved. An hour already built clean is skipped; a superseded version or a failed build
     * ends the run (only a queue still belonging to the failed version is dropped), and the next
     * summary request queues what is still missing again.
     */
    private fun runHourBuilds() {
        while (true) {
            val hour: Long
            val version: String
            synchronized(summaryBuildLock) {
                if (summaryBuildQueue.isEmpty()) {
                    summaryBuildRunning = false
                    return
                }
                val v = summaryBuildVersion
                if (v == null) {
                    summaryBuildQueue.clear()
                    summaryBuildRunning = false
                    return
                }
                hour = summaryBuildQueue.pollLast()
                version = v
            }
            var stop = false
            var failure: Throwable? = null
            synchronized(hourSummaryLock) {
                if (store.hourSummaryVersion() != version) {
                    stop = true
                } else {
                    val end = hour + HourSummaryRow.HOUR_MS
                    val built = store.hourSummaryBuiltHours(hour, end)
                    val dirty = store.hourSummaryDirtyHours(hour, end)
                    if (hour !in built || hour in dirty) {
                        val result = runCatching { store.rebuildHourSummary(hour) { computeHourRows(hour) } }
                        failure = result.exceptionOrNull()
                        if (failure != null) stop = true
                    }
                }
            }
            failure?.let { error ->
                synchronized(summaryBuildLock) { failedHourUntil[hour] = System.currentTimeMillis() + HOUR_BUILD_RETRY_MS }
                onHourBuildFailure(hour, error)
            }
            if (stop) {
                synchronized(summaryBuildLock) {
                    if (summaryBuildVersion == version) {
                        summaryBuildQueue.clear()
                    }
                    if (summaryBuildQueue.isEmpty()) {
                        summaryBuildRunning = false
                        return
                    }
                }
            } else {
                try {
                    Thread.sleep(BUILD_GAP_MS)
                } catch (_: InterruptedException) {
                    synchronized(summaryBuildLock) { summaryBuildRunning = false }
                    return
                }
            }
        }
    }

    private companion object {
        /** More missing hours than this are rebuilt in the background instead of on the calling thread. */
        const val SYNC_BUILD_LIMIT = 4
        /** Pause between two background hour builds so report reads and sync writes are not starved. */
        const val BUILD_GAP_MS = 5L
        const val HOUR_BUILD_RETRY_MS = 60_000L
    }
}
