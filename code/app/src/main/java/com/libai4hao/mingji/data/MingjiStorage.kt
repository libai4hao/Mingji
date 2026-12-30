// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import android.database.sqlite.SQLiteDatabase
import com.libai4hao.mingji.probe.MonitoringExclusions

/**
 * What the monitor controller, the sync and the reports ask of the local record. [MingjiStore] is
 * the SQLite implementation on the phone; tests hand in an in-memory fake to drive the
 * orchestration without a database.
 */
interface MingjiStorage {
    val exclusions: MonitoringExclusions

    /** A database for a transaction around the `insert*(db, ...)` calls below. */
    fun database(): SQLiteDatabase

    fun prune(before: Long)

    /** Per-day totals kept for months beyond the detail window; [pruneDaily] drops days before [beforeDay]. */
    fun dailyCounts(fromDay: String, toDay: String, uid: Int? = null, pkg: String? = null): List<DailyAgg.Row>
    fun pruneDaily(beforeDay: String)

    /**
     * A number that changes whenever the daily totals may have changed (a record counted into a day,
     * a prune, a backfill). A reader caching what [dailyCounts] answered compares it before reusing.
     */
    fun dailyRevision(): Long

    /** Per-day observation coverage, kept for months beyond the detail window; see [DayCoverage]. */
    fun dayCoverage(fromDay: String, toDay: String): List<DayCoverage.Row>
    /** The days at or before [through] that already have a coverage row; an earlier pass froze them. */
    fun dayCoverageDays(through: String): Set<String>
    /** Writes [rows]; days after [frozenThrough] replace what is on record, earlier days are only added. */
    fun saveDayCoverage(rows: List<DayCoverage.Row>, frozenThrough: String)
    fun replaceOpCounts(counts: List<MingjiStore.OpCount>, since: Long, slots: List<LongRange>): Boolean
    fun opCounts(from: Long, to: Long = Long.MAX_VALUE, uid: Int? = null): List<MingjiStore.OpCount>

    fun lookups(from: Long, to: Long = Long.MAX_VALUE, uid: Int? = null): List<MingjiStore.Lookup>
    fun forEachLookup(from: Long, to: Long, uid: Int? = null, each: (MingjiStore.Lookup) -> Unit)
    /**
     * Changes whenever stored lookups are dropped or renumbered (a prune that removed rows); a
     * constant unknown value (the default) tells the report builder the store cannot say, so it
     * reads lookups in full every time. Appends do not move it: they are picked up incrementally
     * by rowid through [forEachLookupAfter].
     */
    fun dnsRevision(): Long = Long.MIN_VALUE
    /**
     * Positive-answer lookups (rcode 0) starting at or after [from] whose rowid is above [afterRowId],
     * in rowid order, hidden uids skipped like [forEachLookup]; answers the highest rowid scanned
     * (negative answers advance it too, so they are not read again), or null when the store cannot
     * serve incremental reads. There is no upper time bound: a lookup past a window's end cannot name
     * a connection inside it, and a later, wider window reuses the cursor.
     */
    fun forEachLookupAfter(afterRowId: Long, from: Long, each: (MingjiStore.Lookup) -> Unit): Long? = null

    fun insertUserAction(a: MingjiStore.UserAction)
    fun insertPackageEvent(t: Long, uid: Int, pkg: String, event: MingjiStore.PackageEvent)
    /**
     * When [pkg]'s newest unfreeze attempt whose result was not confirmed was made, or null when there
     * is none; a freeze watch reads it so an automatic refreeze does not undo the user's unfreeze.
     */
    fun latestUnconfirmedUnfreeze(pkg: String): Long?
    fun userActions(from: Long, to: Long = Long.MAX_VALUE, pkg: String? = null): List<MingjiStore.UserAction>
    fun managementLog(from: Long, to: Long = Long.MAX_VALUE, pkg: String? = null, uid: Int? = null): List<MingjiStore.UserAction>
    fun managementLogPage(limit: Int, offset: Int): List<MingjiStore.UserAction>

    /** Attention items marked as matching expectations; kept outside the monitoring window. */
    fun expectations(): List<MingjiStore.Expectation>
    fun setExpectation(pkg: String, item: String, expected: Boolean, at: Long)

    /** What each package declared when last captured, and what each update since brought. */
    fun updateBaselines(): List<MingjiStore.UpdateBaseline>
    fun saveUpdateBaseline(b: MingjiStore.UpdateBaseline)
    fun updateNotes(pkg: String? = null): List<MingjiStore.UpdateNote>
    fun insertUpdateNote(note: MingjiStore.UpdateNote)

    fun startSession(t: Long): Long
    fun endSession(id: Long, t: Long)
    fun sessions(): List<MingjiStore.Session>
    fun hasOpenSession(): Boolean

    /** Stores one note; the row id, or -1 when a note of the same time and state is already held. */
    fun insertMonitorEvent(db: SQLiteDatabase, e: MingjiStore.MonitorEvent): Long
    fun monitorEvents(from: Long, to: Long): List<MingjiStore.MonitorEvent>
    /** The newest note in [state] at or before [atOrBefore], or null when there is none. */
    fun lastMonitorEvent(state: String, atOrBefore: Long): MingjiStore.MonitorEvent?
    fun forEachMonitorEvent(from: Long, to: Long, each: (MingjiStore.MonitorEvent) -> Unit)
    fun insertConnection(db: SQLiteDatabase, c: MingjiStore.Connection)
    fun connections(from: Long, to: Long = Long.MAX_VALUE, uid: Int? = null): List<MingjiStore.Connection>
    fun forEachConnection(from: Long, to: Long, uid: Int? = null, each: (MingjiStore.Connection) -> Unit)
    /**
     * Changes whenever stored connections change (an insert, a prune); a constant unknown value
     * (the default) tells the report builder the store cannot say, so it never caches conversations.
     */
    fun connectionsRevision(): Long = Long.MIN_VALUE
    /**
     * Time of the newest stored connection, or [Long.MIN_VALUE] when none is stored. The default
     * answers [Long.MAX_VALUE], so a store that cannot say keeps exact-window connection matching.
     */
    fun latestConnectionTime(): Long = Long.MAX_VALUE

    fun meta(key: String): Long
    fun recordedPackages(query: String, user: Int): List<AppKey>
    fun setMeta(db: SQLiteDatabase, key: String, value: Long)
    fun insertAccess(db: SQLiteDatabase, a: MingjiStore.Access): Boolean
    fun closeSession(db: SQLiteDatabase, op: String, uid: Int, pkg: String?, attr: String?, end: Long)
    fun insertCall(db: SQLiteDatabase, c: MingjiStore.Call)
    fun calls(from: Long, to: Long = Long.MAX_VALUE, uid: Int? = null): List<MingjiStore.Call>
    fun forEachCall(from: Long, to: Long, uid: Int? = null, each: (MingjiStore.Call) -> Unit)
    fun insertProcess(db: SQLiteDatabase, p: MingjiStore.ProcessStart)
    fun accesses(from: Long, to: Long = Long.MAX_VALUE, uid: Int? = null): List<MingjiStore.Access>
    fun uids(from: Long, to: Long): List<Int>
    fun forEachAccess(from: Long, to: Long, uid: Int? = null, each: (MingjiStore.Access) -> Unit)
    /**
     * Accesses of [uid] (or of every uid) that began before [before] and still ran at or after
     * [reach], in time order: long sessions whose start lies before a summary context but whose
     * span still meets it.
     */
    fun forEachAccessSpanningBefore(before: Long, reach: Long, uid: Int? = null, each: (MingjiStore.Access) -> Unit) {}
    fun processStarts(from: Long, to: Long, uid: Int? = null): List<MingjiStore.ProcessStart>
    fun forEachProcessStart(from: Long, to: Long, uid: Int? = null, each: (MingjiStore.ProcessStart) -> Unit)

    /**
     * Changes whenever any stored record a report reads is written, pruned or updated; a constant
     * unknown value (the default) tells a refresh it cannot rely on the revision and must rebuild.
     */
    fun dataRevision(): Long = Long.MIN_VALUE

    /** Whether this store keeps classified hourly summaries for the summary read path. */
    val supportsHourSummary: Boolean get() = false
    /** The rule/exclusion version the cached hours were built under; null before the first build. */
    fun hourSummaryVersion(): String? = null
    /** Drops every cached hour and records [version] as the current one. */
    fun resetHourSummaries(version: String) {}
    /** Hours with at least one cached row or an explicit empty marker inside [fromHour]..[toHour). */
    fun hourSummaryBuiltHours(fromHour: Long, toHour: Long): Set<Long> = emptySet()
    /** Hours inside [fromHour]..[toHour) whose raw rows changed since their cached rows were built. */
    fun hourSummaryDirtyHours(fromHour: Long, toHour: Long): Set<Long> = emptySet()
    /**
     * Hours inside [fromHour]..[toHour) with at least one access or call row starting inside them,
     * from one query over the raw tables; null when the store cannot answer it in one query.
     */
    fun hoursWithRows(fromHour: Long, toHour: Long): Set<Long>? = null
    /**
     * Records as built with no cached rows the hours in [hours] that still hold no raw row, clearing
     * their dirty mark, and answers which hours were marked: an hour a concurrent write filled
     * meanwhile stays out and is rebuilt like any other missing hour.
     */
    fun markHoursBuiltEmpty(hours: Collection<Long>): Set<Long> = hours.toSet()
    /**
     * Runs [block] and the hour dirty marks and revision bumps its writes produced on [db] as one
     * transaction belonging to the calling thread: the marks are flushed together before commit and
     * dropped on failure, so a caller cannot commit data without its dirty hours or leave marks
     * behind after a rollback. A write from another thread is never part of the batch. The default
     * runs [block] as is.
     */
    fun <T> writeBatch(db: SQLiteDatabase, block: () -> T): T = block()
    /** Cached rows for hours in [fromHour]..[toHour). */
    fun hourSummaryRows(fromHour: Long, toHour: Long): List<HourSummaryRow> = emptyList()
    /** Replaces one hour's rows and marks the hour built and clean. */
    fun replaceHourSummary(hour: Long, rows: List<HourSummaryRow>) {}
    /**
     * Classifies one hour with [compute] outside any transaction, then in a short transaction writes
     * the rows and marks the hour built and clean only if no write touched the hour during compute;
     * answers true when written, false when the hour stayed dirty for a later rebuild.
     */
    fun rebuildHourSummary(hour: Long, compute: () -> List<HourSummaryRow>): Boolean {
        replaceHourSummary(hour, compute())
        return true
    }
}
