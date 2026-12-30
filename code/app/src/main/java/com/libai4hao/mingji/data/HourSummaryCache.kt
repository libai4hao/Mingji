// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.util.TreeMap

/**
 * Decoded rows of clean hours, one entry per hour, so repeated summary reads of an unchanged hour
 * do not query and decode its event strings again. Writes that mark an hour dirty, a replaced
 * hour, a reset and a prune drop the affected entries. Kept within [budget] by weight (rows plus
 * their events); hours outside the requested range go first, oldest first, then the oldest hours
 * inside it, so a long ascending scan keeps the most recent hours in memory and looking at an older
 * range does not evict the hours it just read.
 */
internal class HourSummaryCache {
    private class CachedHour(val rows: List<HourSummaryRow>, val weight: Int)

    private val lock = Any()
    private val hours = TreeMap<Long, CachedHour>()
    private var weight = 0
    private var epoch = 0L

    /** Weight budget of the decoded hour cache: one per row plus one per event it carries. */
    @Volatile
    var budget = 20_000

    /** Drops cached rows of hours in [first]..[last] and stops a concurrent read from filling them back. */
    fun invalidate(first: Long, last: Long) {
        synchronized(lock) {
            epoch++
            if (hours.isEmpty()) return
            var hour = first
            while (hour <= last) {
                hours.remove(hour)?.let { weight -= it.weight }
                hour += HourSummaryRow.HOUR_MS
            }
        }
    }

    fun invalidate(hour: Long) = invalidate(hour, hour)

    fun invalidateAll(dropped: Collection<Long>) {
        if (dropped.isEmpty()) return
        synchronized(lock) {
            epoch++
            for (hour in dropped) hours.remove(hour)?.let { weight -= it.weight }
        }
    }

    fun clear() {
        synchronized(lock) {
            hours.clear()
            weight = 0
            epoch++
        }
    }

    /**
     * Rows of whole hours in [fromHour]..[toHour), from the cache or [readMissing] for each
     * consecutive stretch of hours not cached. Anything not aligned to a whole hour stays uncached.
     */
    fun rows(fromHour: Long, toHour: Long, readMissing: (Long, Long) -> List<HourSummaryRow>): List<HourSummaryRow> {
        if (fromHour >= toHour) return emptyList()
        val hourMs = HourSummaryRow.HOUR_MS
        // Callers ask by whole hours; anything else keeps the old uncached query.
        if (fromHour % hourMs != 0L || toHour % hourMs != 0L) return readMissing(fromHour, toHour)
        val found = HashMap<Long, List<HourSummaryRow>>()
        val missing = ArrayList<Long>()
        val started = synchronized(lock) {
            var hour = fromHour
            while (hour < toHour) {
                val cached = hours[hour]?.rows
                if (cached != null) found[hour] = cached else missing += hour
                hour += hourMs
            }
            epoch
        }
        if (missing.isNotEmpty()) {
            val read = HashMap<Long, MutableList<HourSummaryRow>>()
            var i = 0
            while (i < missing.size) {
                var j = i + 1
                while (j < missing.size && missing[j] == missing[j - 1] + hourMs) j++
                val rows = readMissing(missing[i], missing[j - 1] + hourMs)
                for (k in i until j) read[missing[k]] = ArrayList()
                for (row in rows) read[row.hour]?.add(row)
                i = j
            }
            synchronized(lock) {
                if (started == epoch) {
                    for (hour in missing) {
                        val rows = read[hour] ?: emptyList()
                        hours.remove(hour)?.let { weight -= it.weight }
                        val entryWeight = rows.sumOf { 1 + it.events.size + it.deniedEvents.size }
                        hours[hour] = CachedHour(rows, entryWeight)
                        weight += entryWeight
                    }
                    // Keep this request's hours: drop hours outside [fromHour, toHour) first, oldest
                    // first, then the oldest remaining hours until back within budget.
                    if (weight > budget) {
                        for (hour in hours.keys.filter { it < fromHour || it >= toHour }) {
                            if (weight <= budget) break
                            hours.remove(hour)?.let { weight -= it.weight }
                        }
                    }
                    while (weight > budget && hours.isNotEmpty()) {
                        val eldest = hours.pollFirstEntry() ?: break
                        weight -= eldest.value.weight
                    }
                }
            }
            for (hour in missing) found[hour] = read[hour] ?: emptyList()
        }
        val result = ArrayList<HourSummaryRow>()
        var hour = fromHour
        while (hour < toHour) {
            found[hour]?.let { result += it }
            hour += hourMs
        }
        return result
    }
}

/**
 * Dirty hours held until a write batch commits, so a page of rows writes hour_dirty once.
 * [MingjiStore.writeBatch] owns the begin/commit/discard sequence; a batch belongs to the thread
 * that opened it, so a write from another thread is never held in it: [hold] answers false for
 * any thread but the owner and that caller writes its dirty marks directly.
 */
internal class HourDirtyBatch {
    private val lock = Any()
    private var owner: Thread? = null
    private val hours = HashSet<Long>()

    /** Whether the calling thread has a batch open; another thread's batch does not count. */
    fun isActive(): Boolean = synchronized(lock) { owner === Thread.currentThread() }

    fun begin() {
        synchronized(lock) {
            check(owner == null || owner === Thread.currentThread()) { "another thread's dirty batch is open" }
            hours.clear()
            owner = Thread.currentThread()
        }
    }

    /** Holds every hour in [first]..[last] (inclusive) when the calling thread's batch is open; false leaves them to the caller. */
    fun hold(first: Long, last: Long): Boolean = synchronized(lock) {
        if (owner !== Thread.currentThread()) return@synchronized false
        var hour = first
        while (hour <= last) {
            hours += hour
            hour += HourSummaryRow.HOUR_MS
        }
        true
    }

    /** Writes the owner's held hours; another thread's call leaves them to their owner. */
    fun flush(db: SQLiteDatabase) {
        val held = synchronized(lock) {
            if (owner !== Thread.currentThread()) return
            owner = null
            val sorted = hours.sorted()
            hours.clear()
            sorted
        }
        // SQLite's oldest supported builds cap bound arguments at 999; 200 fits with room to spare.
        for (chunk in held.chunked(200)) {
            val placeholders = chunk.joinToString(",") { "(?)" }
            val args = chunk.map { it as Any }.toTypedArray()
            db.execSQL("INSERT OR IGNORE INTO hour_dirty (hour) VALUES $placeholders", args)
            // New rows start at seq 0 above and existing rows keep their count; one increment advances both.
            val marks = chunk.joinToString(",") { "?" }
            db.execSQL("UPDATE hour_dirty SET seq = seq + 1 WHERE hour IN ($marks)", args)
        }
    }

    /** Drops the owner's held hours; another thread's call leaves them to their owner. */
    fun discard() {
        synchronized(lock) {
            if (owner !== Thread.currentThread()) return
            owner = null
            hours.clear()
        }
    }
}