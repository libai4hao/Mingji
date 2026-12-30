// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import android.database.sqlite.SQLiteDatabase
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.DailyAgg
import com.libai4hao.mingji.data.DayCoverage
import com.libai4hao.mingji.data.MingjiStorage
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.probe.MonitoringExclusions
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * In-memory [MingjiStorage] for controller flow tests. It keeps every record in lists, never touches
 * SQLite, and writes what happened into [journal] so a test can assert the order of storage effects.
 * The collections are thread-safe because a controller refresh runs on an IO thread while a test
 * reads the same rows, just as the real store is shared between threads.
 */
class FakeMingjiStorage(override val exclusions: MonitoringExclusions = MonitoringExclusions()) : MingjiStorage {
    val journal = CopyOnWriteArrayList<String>()

    val metaValues: MutableMap<String, Long> = ConcurrentHashMap()
    val accessRows = CopyOnWriteArrayList<MingjiStore.Access>()
    val callRows = CopyOnWriteArrayList<MingjiStore.Call>()
    val connectionRows = CopyOnWriteArrayList<MingjiStore.Connection>()
    val lookupRows = CopyOnWriteArrayList<MingjiStore.Lookup>()
    val processRows = CopyOnWriteArrayList<MingjiStore.ProcessStart>()
    val monitorEvents = CopyOnWriteArrayList<MingjiStore.MonitorEvent>()
    val userActionRows = CopyOnWriteArrayList<MingjiStore.UserAction>()
    val packageEvents = CopyOnWriteArrayList<Triple<Long, Int, String>>()
    val sessionRows = CopyOnWriteArrayList<MingjiStore.Session>()
    @Volatile var opCounts = emptyList<MingjiStore.OpCount>()
        private set
    @Volatile var opSlots = emptyList<LongRange>()
        private set
    private val nextSessionId = AtomicLong(1L)

    // Sync wraps its writes in a transaction on this handle; the fake ignores it.
    private val databaseHandle: SQLiteDatabase by lazy { SQLiteDatabase.create(null) }
    override fun database(): SQLiteDatabase = databaseHandle

    override fun prune(before: Long) {
        journal += "prune($before)"
        accessRows.removeAll { it.t < before }
        callRows.removeAll { it.t < before }
        connectionRows.removeAll { it.t < before }
        lookupRows.removeAll { it.t < before }
        processRows.removeAll { it.t < before }
        monitorEvents.removeAll { it.t < before }
        userActionRows.removeAll { it.t < before }
    }

    val dailyRows = CopyOnWriteArrayList<DailyAgg.Row>()
    val coverageRows = CopyOnWriteArrayList<DayCoverage.Row>()

    /** How many times [dailyCounts] was called; lets a test see that a cached read did not touch the store. */
    @Volatile var dailyCountsReads = 0
        private set

    override fun dailyCounts(fromDay: String, toDay: String, uid: Int?, pkg: String?): List<DailyAgg.Row> {
        dailyCountsReads++
        return dailyRows.filter {
            it.day >= fromDay && it.day <= toDay && (uid == null || it.uid == uid) && (pkg == null || it.pkg == pkg)
        }
    }

    /** Derived from the rows themselves, so a test writing [dailyRows] directly moves it too. */
    override fun dailyRevision(): Long = dailyRows.hashCode().toLong()

    /** Derived from the tracked collections, so rows appended directly by a test move the revision too. */
    override fun dataRevision(): Long = listOf(
        accessRows, callRows, connectionRows, lookupRows, processRows, monitorEvents, userActionRows,
        packageEvents, sessionRows, dailyRows, coverageRows, expectationRows, baselineRows, noteRows, opCounts, opSlots
    ).fold(1L) { h, value -> h * 31 + value.hashCode() }

    override fun pruneDaily(beforeDay: String) {
        journal += "pruneDaily($beforeDay)"
        dailyRows.removeAll { it.day < beforeDay }
        coverageRows.removeAll { it.day < beforeDay }
    }

    override fun dayCoverage(fromDay: String, toDay: String): List<DayCoverage.Row> =
        coverageRows.filter { it.day in fromDay..toDay }.sortedBy { it.day }

    override fun dayCoverageDays(through: String): Set<String> =
        coverageRows.filter { it.day <= through }.mapTo(sortedSetOf()) { it.day }

    override fun saveDayCoverage(rows: List<DayCoverage.Row>, frozenThrough: String) {
        for (r in rows) {
            if (r.day > frozenThrough) coverageRows.removeAll { it.day == r.day }
            if (r.day > frozenThrough || coverageRows.none { it.day == r.day }) coverageRows += r
        }
        journal += "saveDayCoverage(${rows.size})"
    }

    override fun replaceOpCounts(counts: List<MingjiStore.OpCount>, since: Long, slots: List<LongRange>): Boolean {
        val changed = counts != opCounts || slots != opSlots
        opCounts = counts
        opSlots = slots
        journal += "replaceOpCounts(${counts.size})"
        return changed
    }

    override fun opCounts(from: Long, to: Long, uid: Int?): List<MingjiStore.OpCount> =
        opCounts.filter { it.to > from && it.from < to && (uid == null || it.uid == uid) }

    override fun lookups(from: Long, to: Long, uid: Int?): List<MingjiStore.Lookup> =
        lookupRows.filter { it.t in from..to && (uid == null || it.uid == uid) }

    override fun forEachLookup(from: Long, to: Long, uid: Int?, each: (MingjiStore.Lookup) -> Unit) {
        lookups(from, to, uid).forEach(each)
    }

    override fun insertUserAction(a: MingjiStore.UserAction) {
        userActionRows += a
        journal += "insertUserAction(${a.action})"
    }

    override fun insertPackageEvent(t: Long, uid: Int, pkg: String, event: MingjiStore.PackageEvent) {
        packageEvents += Triple(t, uid, pkg)
        journal += "insertPackageEvent(${event.id})"
    }

    override fun userActions(from: Long, to: Long, pkg: String?): List<MingjiStore.UserAction> =
        userActionRows.filter { it.ok && !it.auto && it.t in from..to && (pkg == null || it.pkg == pkg) }
            .sortedBy { it.t }

    override fun latestUnconfirmedUnfreeze(pkg: String): Long? =
        userActionRows.filter {
            it.pkg == pkg && !it.ok && it.action == com.libai4hao.mingji.data.ManageAction.ENABLE.id &&
                it.result == com.libai4hao.mingji.probe.PackageChangeFailure.UNVERIFIED.name
        }.maxOfOrNull { it.t }

    override fun managementLog(from: Long, to: Long, pkg: String?, uid: Int?): List<MingjiStore.UserAction> =
        userActionRows.filter { it.t in from..to && (pkg == null || it.pkg == pkg) && (uid == null || it.uid == uid) }
            .sortedByDescending { it.t }

    override fun managementLogPage(limit: Int, offset: Int): List<MingjiStore.UserAction> =
        userActionRows.sortedByDescending { it.t }.drop(offset).take(limit)

    val expectationRows = CopyOnWriteArrayList<MingjiStore.Expectation>()

    override fun expectations(): List<MingjiStore.Expectation> = expectationRows.toList()

    override fun setExpectation(pkg: String, item: String, expected: Boolean, at: Long) {
        if (expected) {
            if (expectationRows.none { it.pkg == pkg && it.item == item }) expectationRows += MingjiStore.Expectation(pkg, item, at)
        } else expectationRows.removeAll { it.pkg == pkg && it.item == item }
    }

    val baselineRows = CopyOnWriteArrayList<MingjiStore.UpdateBaseline>()
    val noteRows = CopyOnWriteArrayList<MingjiStore.UpdateNote>()

    override fun updateBaselines(): List<MingjiStore.UpdateBaseline> = baselineRows.toList()

    override fun saveUpdateBaseline(b: MingjiStore.UpdateBaseline) {
        baselineRows.removeAll { it.pkg == b.pkg }
        baselineRows += b
    }

    override fun updateNotes(pkg: String?): List<MingjiStore.UpdateNote> =
        noteRows.filter { pkg == null || it.pkg == pkg }.sortedByDescending { it.updatedAt }

    override fun insertUpdateNote(note: MingjiStore.UpdateNote) {
        noteRows.removeAll { it.pkg == note.pkg && it.updatedAt == note.updatedAt }
        noteRows += note
    }

    override fun startSession(t: Long): Long {
        val id = nextSessionId.getAndIncrement()
        sessionRows.add(0, MingjiStore.Session(id, t, null))
        journal += "startSession($id)"
        return id
    }

    override fun endSession(id: Long, t: Long) {
        val index = sessionRows.indexOfFirst { it.id == id }
        if (index >= 0) sessionRows[index] = sessionRows[index].copy(end = t)
        journal += "endSession($id)"
    }

    override fun sessions(): List<MingjiStore.Session> = sessionRows.sortedByDescending { it.start }

    override fun hasOpenSession(): Boolean = sessionRows.any { it.end == null }

    override fun insertMonitorEvent(db: SQLiteDatabase, e: MingjiStore.MonitorEvent): Long {
        if (monitorEvents.any { it.t == e.t && it.state == e.state }) return -1L
        monitorEvents += e
        journal += "insertMonitorEvent(${e.state})"
        return monitorEvents.size.toLong()
    }

    override fun monitorEvents(from: Long, to: Long): List<MingjiStore.MonitorEvent> =
        monitorEvents.filter { it.t in from..to }.sortedBy { it.t }

    override fun lastMonitorEvent(state: String, atOrBefore: Long): MingjiStore.MonitorEvent? =
        monitorEvents.filter { it.state == state && it.t <= atOrBefore }.maxByOrNull { it.t }

    override fun forEachMonitorEvent(from: Long, to: Long, each: (MingjiStore.MonitorEvent) -> Unit) {
        monitorEvents(from, to).forEach(each)
    }

    override fun insertConnection(db: SQLiteDatabase, c: MingjiStore.Connection) {
        connectionRows += c
        journal += "insertConnection"
    }

    override fun connections(from: Long, to: Long, uid: Int?): List<MingjiStore.Connection> =
        connectionRows.filter { it.t in from..to && (uid == null || it.uid == uid) }

    override fun forEachConnection(from: Long, to: Long, uid: Int?, each: (MingjiStore.Connection) -> Unit) {
        connections(from, to, uid).forEach(each)
    }

    override fun latestConnectionTime(): Long = connectionRows.maxOfOrNull { it.t } ?: Long.MIN_VALUE

    override fun meta(key: String): Long = metaValues[key] ?: 0L

    override fun recordedPackages(query: String, user: Int): List<AppKey> = buildList {
        val uids = accessRows.map { it.uid } + userActionRows.map { it.uid }
        val seen = LinkedHashSet<AppKey>()
        for (uid in uids) {
            if (uid / 100_000 != user) continue
            if (uid >= 0) {
                accessRows.filter { it.uid == uid }.mapNotNull { it.pkg }.forEach {
                    if (query.isEmpty() || it.contains(query)) seen += AppKey(uid, it)
                }
            }
        }
        addAll(seen)
    }

    override fun setMeta(db: SQLiteDatabase, key: String, value: Long) {
        metaValues[key] = value
        journal += "setMeta($key)"
    }

    override fun insertAccess(db: SQLiteDatabase, a: MingjiStore.Access): Boolean {
        if (accessRows.any {
                it.t == a.t && it.op == a.op && it.uid == a.uid && it.pkg == a.pkg && it.attr == a.attr && it.source == a.source
            }) return false
        accessRows += a
        journal += "insertAccess(${a.source})"
        return true
    }

    override fun closeSession(db: SQLiteDatabase, op: String, uid: Int, pkg: String?, attr: String?, end: Long) {
        journal += "closeSession($op)"
    }

    override fun insertCall(db: SQLiteDatabase, c: MingjiStore.Call) {
        callRows += c
        journal += "insertCall"
    }

    override fun calls(from: Long, to: Long, uid: Int?): List<MingjiStore.Call> =
        callRows.filter { it.t in from..to && (uid == null || it.uid == uid) }

    override fun forEachCall(from: Long, to: Long, uid: Int?, each: (MingjiStore.Call) -> Unit) {
        calls(from, to, uid).forEach(each)
    }

    override fun insertProcess(db: SQLiteDatabase, p: MingjiStore.ProcessStart) {
        processRows += p
        journal += "insertProcess"
    }

    override fun accesses(from: Long, to: Long, uid: Int?): List<MingjiStore.Access> =
        accessRows.filter { it.t in from..to && (uid == null || it.uid == uid) }

    override fun uids(from: Long, to: Long): List<Int> =
        accesses(from, to).map { it.uid }.distinct()

    override fun forEachAccess(from: Long, to: Long, uid: Int?, each: (MingjiStore.Access) -> Unit) {
        accesses(from, to, uid).forEach(each)
    }

    override fun forEachAccessSpanningBefore(before: Long, reach: Long, uid: Int?, each: (MingjiStore.Access) -> Unit) {
        accessRows.filter { it.t < before && it.end >= reach && it.end > it.t && (uid == null || it.uid == uid) }
            .sortedBy { it.t }.forEach(each)
    }

    override fun processStarts(from: Long, to: Long, uid: Int?): List<MingjiStore.ProcessStart> =
        processRows.filter { it.t in from..to && (uid == null || it.uid == uid) }

    override fun forEachProcessStart(from: Long, to: Long, uid: Int?, each: (MingjiStore.ProcessStart) -> Unit) {
        processStarts(from, to, uid).forEach(each)
    }
}
