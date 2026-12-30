// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.edit
import androidx.core.database.sqlite.transaction
import com.libai4hao.mingji.probe.MonitoringExclusions
import com.libai4hao.mingji.probe.PackageChangeFailure
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Local record of observed accesses and process starts. Nothing leaves the device.
 *
 * source: "live" (watched note) or "active" (watched start/stop session), captured by the monitor; or
 * "system", read from the system's own per-access record, which also covers time the monitor was not
 * running. ("history" marks rows of an earlier import, which reports leave out.)
 */
class MingjiStore(
    context: Context,
    private val exclusionState: StateFlow<MonitoringExclusions>,
    /** Maps an access's operation to its category for the months-long daily totals; null keeps no totals. */
    private val rules: AccessRules? = null
) :
    SQLiteOpenHelper(context, "mingji.db", null, VERSION), MingjiStorage {
    init {
        // WAL lets reports keep reading while the background hour builder or sync writes commit; on the
        // measured device the platform default was TRUNCATE, where concurrent reports stalled behind
        // those writers. preserveNewerDatabase moves the -wal/-shm companions with the database.
        setWriteAheadLoggingEnabled(true)
    }

    override val exclusions: MonitoringExclusions get() = exclusionState.value
    private val appContext = context.applicationContext
    private val preferences: android.content.SharedPreferences
        get() = appContext.getSharedPreferences("mingji_store", Context.MODE_PRIVATE)

    /** Dirty hours held until [writeBatch] commits, so a page of rows writes hour_dirty once. */
    private val dirtyBatch = HourDirtyBatch()

    /** Decoded rows of clean hours, bounded by [hourSummaryCacheBudget] (see [HourSummaryCache]). */
    private val hourSummaryCache = HourSummaryCache()

    /** Weight budget of the decoded hour cache: one per row plus one per event it carries. */
    internal var hourSummaryCacheBudget: Int
        get() = hourSummaryCache.budget
        set(value) { hourSummaryCache.budget = value }

    /** Revision counters reports cache by, and the thread-owned batch marks of [writeBatch]. */
    private val revisions = TableRevisions()

    /** Bumped after connections change; the report builder caches merged conversations by this value. */
    override fun connectionsRevision(): Long = revisions.connectionRevision()

    override fun latestConnectionTime(): Long = readableDatabase.rawQuery("SELECT MAX(t) FROM connection", null).use { c ->
        if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else Long.MIN_VALUE
    }

    /** Bumped by every write that can change what a report reads; see [MingjiStorage.dataRevision]. */
    override fun dataRevision(): Long = revisions.dataRevision()

    private fun bumpDataRevision() = revisions.bumpData()

    /**
     * Bumped after a prune drops lookup rows (which may renumber what is left); new lookups are read
     * incrementally by rowid and do not move it. The report builder caches domain names by this value.
     */
    override fun dnsRevision(): Long = revisions.dnsRevision()

    override fun database(): SQLiteDatabase = writableDatabase

    /**
     * Name of the file holding a record set aside from a newer build, until the user has been told
     * about it once; null when nothing was set aside or the notice was already dismissed.
     */
    fun keptDatabaseNotice(): String? = preferences.getString(KEY_KEPT_DATABASE, null)

    /** The user has seen the notice that an older record was kept aside; do not show it again. */
    fun dismissKeptDatabaseNotice() {
        preferences.edit { remove(KEY_KEPT_DATABASE) }
    }

    /** Remembers which kept file to tell the user about; committed so a later process still shows it. */
    private fun rememberKeptDatabase(kept: File) {
        preferences.edit(commit = true) { putString(KEY_KEPT_DATABASE, kept.name) }
    }

    data class Access(
        val t: Long, val end: Long, val op: String, val uid: Int, val pkg: String?, val attr: String?,
        val count: Int, val state: String?, val screen: Boolean?, val result: Int, val proxied: Boolean, val source: String
    ) {
        /** AppOpsManager.MODE_IGNORED or MODE_ERRORED; MODE_DEFAULT (3) defers to the permission and is not a denial. */
        val denied: Boolean get() = result == 1 || result == 2
        val allowed: Boolean get() = result == 0
    }

    /**
     * A traced call to a system-service method or content-provider operation; [process] and [thread]
     * are the caller's.
     */
    data class Call(
        val t: Long, val end: Long, val uid: Int, val pid: Int, val process: String?, val iface: String, val method: String,
        val count: Int, val state: String?, val screen: Boolean?, val thread: String? = null
    )

    /**
     * A remote destination a uid was seen talking to between [t] and [end], over [count] sockets.
     * [sent] and [received] are the bytes counted from packet metadata, null where it is unavailable;
     * [sentUnattended] is the part sent while the app was in the background or the screen was off.
     * An empty [addr] holds traffic of connections too short to be seen in the socket table.
     */
    data class Connection(
        val t: Long, val end: Long, val uid: Int, val proto: String, val addr: String, val port: Int,
        val count: Int, val state: String?, val screen: Boolean?, val sent: Long? = null, val received: Long? = null,
        val sentUnattended: Long? = null
    )

    data class ProcessStart(val t: Long, val pid: Int, val uid: Int, val process: String, val reason: String, val component: String) {
        val appKey get() = processStartKey(uid, process, component)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS access (
                t INTEGER NOT NULL, end_t INTEGER NOT NULL, op TEXT NOT NULL, uid INTEGER NOT NULL,
                pkg TEXT, attr TEXT, count INTEGER NOT NULL, state TEXT, screen INTEGER,
                result INTEGER NOT NULL, proxied INTEGER NOT NULL, source TEXT NOT NULL)"""
        )
        // NULLs are distinct in a plain UNIQUE constraint; compare missing package or tag as equal.
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS access_identity ON access (t, op, uid, IFNULL(pkg, ''), IFNULL(attr, ''), source)")
        db.execSQL("CREATE INDEX IF NOT EXISTS access_time ON access (t)")
        db.execSQL("CREATE INDEX IF NOT EXISTS access_uid ON access (uid, t)")
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS process_start (
                t INTEGER NOT NULL, pid INTEGER NOT NULL, uid INTEGER NOT NULL, process TEXT NOT NULL,
                reason TEXT NOT NULL, component TEXT NOT NULL, UNIQUE (t, pid))"""
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS process_uid ON process_start (uid, t)")
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS call (
                t INTEGER NOT NULL, end_t INTEGER NOT NULL, uid INTEGER NOT NULL, pid INTEGER NOT NULL, process TEXT,
                iface TEXT NOT NULL, method TEXT NOT NULL, count INTEGER NOT NULL, state TEXT, screen INTEGER)"""
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS call_identity ON call (t, uid, IFNULL(process, ''), iface, method)")
        db.execSQL("CREATE INDEX IF NOT EXISTS call_uid ON call (uid, t)")
        db.execSQL("CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value INTEGER NOT NULL)")
        // A new store is built as version 1 and taken through every step, as an old one is.
        onUpgrade(db, 1, VERSION)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createConnectionTable(db)
        if (oldVersion < 3) addConnectionBytes(db)
        if (oldVersion < 4) addUnattendedBytes(db)
        if (oldVersion < 5) addCallThread(db)
        if (oldVersion < 6) createSessionTables(db)
        if (oldVersion < 7) createUserActionTable(db)
        if (oldVersion < 8) createLookupTable(db)
        if (oldVersion < 9) createOpHistoryTable(db)
        if (oldVersion < 10) createPackageEventTable(db)
        if (oldVersion < 11) indexRecordTimes(db)
        if (oldVersion < 12) addUserActionAudit(db)
        if (oldVersion < 13) addUserActionRequestAndOptions(db)
        if (oldVersion < 14) addUserActionAuto(db)
        if (oldVersion < 15) createExpectationAndUpdateTables(db)
        if (oldVersion < 16) createDailyAgg(db)
        // A v16 record has daily_agg without the source split: add the two columns and count what the
        // system's own history rows already added. Older records (and a fresh one, built as v1) get the
        // columns with the table itself in createDailyAgg, so only exactly v16 takes this step.
        if (oldVersion == 16) addDailySystemColumns(db)
        if (oldVersion < 17) createDayCoverage(db)
        if (oldVersion < 18) addGapStretches(db)
        if (oldVersion < 19) createHourSummaryTables(db)
        if (oldVersion < 20) addCoverageRuleVersion(db)
        if (oldVersion < 21) createAccessSpanIndex(db)
        if (oldVersion < 22) addHourDirtySeq(db)
    }

    /**
     * v22: the write sequence on each dirty hour lets a rebuild compute outside the transaction and
     * still refuse to publish a summary when another write touched the hour meanwhile.
     */
    private fun addHourDirtySeq(db: SQLiteDatabase) {
        addColumn(db, "hour_dirty", "seq", "INTEGER NOT NULL DEFAULT 0")
    }

    /**
     * v21: the rows that run past their start (closed active sessions and long records), indexed by
     * caller and end so an hour's context finds the ones still crossing it without walking the
     * hours of history before it.
     */
    private fun createAccessSpanIndex(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS access_span ON access (uid, end_t) WHERE end_t > t")
    }

    /** v20: which calculation version worked out a `day_coverage` row (earlier rows read as 1). */
    private fun addCoverageRuleVersion(db: SQLiteDatabase) {
        addColumn(db, "day_coverage", "rule_version", "INTEGER NOT NULL DEFAULT 1")
    }

    /**
     * v19: classified hourly totals for the summary read path (notices and alerts), a marker of
     * which hours are built, dirty hours touched by later writes, and a small text meta table for
     * the rule/exclusion version the cache was built under.
     */
    private fun createHourSummaryTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS hour_summary (
                hour INTEGER NOT NULL, uid INTEGER NOT NULL, pkg TEXT NOT NULL, category TEXT NOT NULL,
                accesses INTEGER NOT NULL, denied INTEGER NOT NULL, background INTEGER NOT NULL,
                calls INTEGER NOT NULL, last_t INTEGER NOT NULL, events TEXT NOT NULL, denied_events TEXT NOT NULL,
                PRIMARY KEY (hour, uid, pkg, category))"""
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS hour_summary_built (hour INTEGER PRIMARY KEY)")
        db.execSQL("CREATE TABLE IF NOT EXISTS hour_dirty (hour INTEGER PRIMARY KEY, seq INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS meta_text (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    /** Months-long per-day totals, and a backfill of whatever access rows the 30-day detail still holds. */
    private fun createDailyAgg(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS daily_agg (
                day TEXT NOT NULL, uid INTEGER NOT NULL, pkg TEXT NOT NULL, category TEXT NOT NULL,
                count INTEGER NOT NULL, denied INTEGER NOT NULL, background INTEGER NOT NULL, last_t INTEGER NOT NULL,
                system_count INTEGER NOT NULL DEFAULT 0, system_background INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (day, uid, pkg, category))"""
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS daily_agg_uid ON daily_agg (uid, day)")
        if (rules == null) return
        db.rawQuery(
            "SELECT t, end_t, op, uid, pkg, count, state, screen, result, source FROM access WHERE pkg IS NOT NULL", null
        ).use { c ->
            while (c.moveToNext()) {
                val t = c.getLong(0)
                recordDaily(
                    db, t, c.getLong(1), c.getString(2), c.getInt(3), c.getString(4), c.getInt(5), c.getString(6),
                    if (c.isNull(7)) null else c.getInt(7) == 1, c.getInt(8) == 1 || c.getInt(8) == 2, c.getString(9)
                )
            }
        }
    }

    /**
     * The v16 record of daily totals kept every access row together; the system's own history rows
     * repeat what the monitor saw while it ran. Add the columns that hold that part apart and fill
     * them from the access rows the detail window still holds.
     */
    private fun addDailySystemColumns(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE daily_agg ADD COLUMN system_count INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE daily_agg ADD COLUMN system_background INTEGER NOT NULL DEFAULT 0")
        if (rules == null) return
        db.rawQuery(
            "SELECT t, end_t, op, uid, pkg, count, state, screen FROM access WHERE pkg IS NOT NULL AND source = 'system'", null
        ).use { c ->
            while (c.moveToNext()) {
                val t = c.getLong(0)
                val op = c.getString(2)
                val pkg = c.getString(4)
                val count = c.getInt(5)
                val state = c.getString(6)
                val screen = if (c.isNull(7)) null else c.getInt(7) == 1
                if (!systemPart(db, t, c.getLong(1), op, c.getInt(3), pkg, count, state, screen)) {
                    recordDaily(db, t, c.getLong(1), op, c.getInt(3), pkg, count, state, screen, denied = false, source = "system")
                }
            }
        }
    }

    /** Per-day observation coverage, kept for months beyond the 30-day detail window; see [DayCoverage]. */
    private fun createDayCoverage(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS day_coverage (
                day TEXT NOT NULL PRIMARY KEY, covered_ms INTEGER NOT NULL, calls_ms INTEGER NOT NULL,
                bytes_ms INTEGER NOT NULL, trace_gaps INTEGER NOT NULL, proc_gaps INTEGER NOT NULL,
                lost_events INTEGER NOT NULL, computed_at INTEGER NOT NULL)"""
        )
    }

    /**
     * v18: a gap note may carry the stretch it covers (`monitor_event.until_t`, null for a break
     * whose stretch is not known), and the daily table how long call tracing was broken inside
     * covered time (`day_coverage.calls_gap_ms`, zero for rows worked out before). Older rows keep
     * their meaning: a null stretch is a break counted apart, a missing duration is zero.
     */
    private fun addGapStretches(db: SQLiteDatabase) {
        addColumn(db, "monitor_event", "until_t", "INTEGER")
        addColumn(db, "day_coverage", "calls_gap_ms", "INTEGER NOT NULL DEFAULT 0")
    }

    /**
     * Adds one access to its day, app and category. The access row is inserted only once (its unique
     * index ignores a repeat), so this is called only for a row that was really stored.
     *
     * [source] is the access row's: a row from the system's own history (`system`) also goes into
     * `system_count`/`system_background`, so what monitoring itself saw is `count - system_count`.
     */
    private fun recordDaily(
        db: SQLiteDatabase, t: Long, end: Long, op: String, uid: Int, pkg: String?, count: Int,
        state: String?, screen: Boolean?, denied: Boolean, source: String
    ) {
        val category = rules?.categoryOf(op) ?: return
        if (pkg == null) return
        val day = DailyAgg.dayOf(t)
        val fromSystem = source == "system"
        val allowed = if (denied) 0L else count.toLong()
        val refused = if (denied) count.toLong() else 0L
        val background = if (!denied && DailyAgg.unattended(state, screen)) count.toLong() else 0L
        val systemCount = if (fromSystem) allowed else 0L
        val systemBackground = if (fromSystem) background else 0L
        val last = maxOf(t, end)
        val updated = db.compileStatement(
            "UPDATE daily_agg SET count = count + ?, denied = denied + ?, background = background + ?, last_t = MAX(last_t, ?), " +
                "system_count = system_count + ?, system_background = system_background + ? " +
                "WHERE day = ? AND uid = ? AND pkg = ? AND category = ?"
        ).use { st ->
            st.bindLong(1, allowed)
            st.bindLong(2, refused)
            st.bindLong(3, background)
            st.bindLong(4, last)
            st.bindLong(5, systemCount)
            st.bindLong(6, systemBackground)
            st.bindString(7, day)
            st.bindLong(8, uid.toLong())
            st.bindString(9, pkg)
            st.bindString(10, category)
            st.executeUpdateDelete()
        }
        if (updated == 0) {
            db.execSQL(
                "INSERT OR IGNORE INTO daily_agg (day, uid, pkg, category, count, denied, background, last_t, " +
                    "system_count, system_background) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any>(day, uid, pkg, category, allowed, refused, background, last, systemCount, systemBackground)
            )
        }
        // Only an earlier day changes what a cached trend can show: a trend holds the days strictly
        // before a window, and a running window's own day is never one of them.
        if (day < DailyAgg.dayOf(System.currentTimeMillis())) bumpDailyRevision()
    }

    /**
     * Adds a system-history row's part to the daily row it already belongs to; false when that row is
     * not on record (the caller then records the access instead).
     */
    private fun systemPart(
        db: SQLiteDatabase, t: Long, end: Long, op: String, uid: Int, pkg: String, count: Int, state: String?, screen: Boolean?
    ): Boolean {
        val category = rules?.categoryOf(op) ?: return true
        val day = DailyAgg.dayOf(t)
        val background = if (DailyAgg.unattended(state, screen)) count.toLong() else 0L
        return db.compileStatement(
            "UPDATE daily_agg SET system_count = system_count + ?, system_background = system_background + ? " +
                "WHERE day = ? AND uid = ? AND pkg = ? AND category = ?"
        ).use { st ->
            st.bindLong(1, count.toLong())
            st.bindLong(2, background)
            st.bindString(3, day)
            st.bindLong(4, uid.toLong())
            st.bindString(5, pkg)
            st.bindString(6, category)
            st.executeUpdateDelete() > 0
        }
    }

    /** Bumped whenever a daily total is written or pruned; see [MingjiStorage.dailyRevision]. */
    override fun dailyRevision(): Long = revisions.dailyRevision()

    private fun bumpDailyRevision() = revisions.bumpDaily()

    override fun dailyCounts(fromDay: String, toDay: String, uid: Int?, pkg: String?): List<DailyAgg.Row> {
        val where = "day >= ? AND day <= ?" + (if (uid != null) " AND uid = ?" else "") + (if (pkg != null) " AND pkg = ?" else "")
        val args = listOfNotNull(fromDay, toDay, uid?.toString(), pkg).toTypedArray()
        return readableDatabase.rawQuery(
            "SELECT day, uid, pkg, category, count, denied, background, last_t, system_count, system_background " +
                "FROM daily_agg WHERE $where ORDER BY day, count DESC, pkg, category", args
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val row = DailyAgg.Row(c.getString(0), c.getInt(1), c.getString(2), c.getString(3),
                        c.getLong(4), c.getLong(5), c.getLong(6), c.getLong(7), c.getLong(8), c.getLong(9))
                    if (!exclusions.hides(row.uid, row.pkg)) add(row)
                }
            }
        }
    }

    /** Drops daily totals (and observation coverage) of days before [beforeDay]; the 30-day detail prune leaves them alone. */
    override fun pruneDaily(beforeDay: String) {
        val db = writableDatabase
        db.transaction {
            delete("daily_agg", "day < ?", arrayOf(beforeDay))
            delete("day_coverage", "day < ?", arrayOf(beforeDay))
        }
        bumpDailyRevision()
        bumpDataRevision()
    }

    override fun dayCoverage(fromDay: String, toDay: String): List<DayCoverage.Row> =
        readableDatabase.rawQuery(
            "SELECT day, covered_ms, calls_ms, bytes_ms, calls_gap_ms, trace_gaps, proc_gaps, lost_events, computed_at, rule_version " +
                "FROM day_coverage WHERE day >= ? AND day <= ? ORDER BY day", arrayOf(fromDay, toDay)
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(DayCoverage.Row(c.getString(0), c.getLong(1), c.getLong(2), c.getLong(3), c.getLong(4), c.getInt(5),
                        c.getInt(6), c.getLong(7), c.getLong(8), c.getInt(9)))
                }
            }
        }

    override fun dayCoverageDays(through: String): Set<String> =
        readableDatabase.rawQuery("SELECT day FROM day_coverage WHERE day <= ?", arrayOf(through)).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }

    /**
     * Writes [rows]: a day after [frozenThrough] replaces what is on record, an earlier day is only
     * added when absent (a row of an earlier pass is never recomputed from notes an earlier prune
     * may have shortened).
     */
    override fun saveDayCoverage(rows: List<DayCoverage.Row>, frozenThrough: String) {
        if (rows.isEmpty()) return
        val db = writableDatabase
        db.transaction {
            for (r in rows) {
                val verb = if (r.day > frozenThrough) "INSERT OR REPLACE" else "INSERT OR IGNORE"
                execSQL(
                    "$verb INTO day_coverage (day, covered_ms, calls_ms, bytes_ms, calls_gap_ms, trace_gaps, proc_gaps, lost_events, " +
                        "computed_at, rule_version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any>(r.day, r.coveredMs, r.callsMs, r.bytesMs, r.callsGapMs, r.traceGaps, r.procGaps, r.lostEvents,
                        r.computedAt, r.ruleVersion)
                )
            }
        }
        bumpDataRevision()
    }

    /** Expectations and update baselines: small, kept outside the monitoring window, and no sensitive content. */
    private fun createExpectationAndUpdateTables(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS app_expectation (
            pkg TEXT NOT NULL, item TEXT NOT NULL, created_at INTEGER NOT NULL, PRIMARY KEY (pkg, item))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS app_update_baseline (
            pkg TEXT PRIMARY KEY, version_code INTEGER NOT NULL, updated_at INTEGER NOT NULL,
            permissions TEXT NOT NULL, captured_at INTEGER NOT NULL, first_install_time INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS app_update_note (
            pkg TEXT NOT NULL, from_version INTEGER, to_version INTEGER NOT NULL, updated_at INTEGER NOT NULL,
            added_permissions TEXT NOT NULL, captured_at INTEGER NOT NULL, PRIMARY KEY (pkg, updated_at))""")
    }

    override fun expectations(): List<Expectation> =
        readableDatabase.rawQuery("SELECT pkg, item, created_at FROM app_expectation ORDER BY created_at, pkg, item", null)
            .use { c -> buildList { while (c.moveToNext()) add(Expectation(c.getString(0), c.getString(1), c.getLong(2))) } }

    override fun setExpectation(pkg: String, item: String, expected: Boolean, at: Long) {
        if (expected) {
            // Marking again keeps the original time; unmarking removes the row so a later mark starts over.
            writableDatabase.execSQL(
                "INSERT OR IGNORE INTO app_expectation (pkg, item, created_at) VALUES (?, ?, ?)", arrayOf<Any>(pkg, item, at)
            )
        } else {
            writableDatabase.execSQL("DELETE FROM app_expectation WHERE pkg = ? AND item = ?", arrayOf<Any>(pkg, item))
        }
        bumpDataRevision()
    }

    override fun updateBaselines(): List<UpdateBaseline> =
        readableDatabase.rawQuery(
            "SELECT pkg, version_code, updated_at, permissions, captured_at, first_install_time FROM app_update_baseline ORDER BY pkg", null
        ).use { c -> buildList {
            while (c.moveToNext()) add(UpdateBaseline(c.getString(0), c.getLong(1), c.getLong(2),
                decodeList(c.getString(3)), c.getLong(4), c.getLong(5)))
        } }

    override fun saveUpdateBaseline(b: UpdateBaseline) {
        writableDatabase.insertWithOnConflict("app_update_baseline", null, ContentValues().apply {
            put("pkg", b.pkg); put("version_code", b.versionCode); put("updated_at", b.updatedAt)
            put("permissions", encodeList(b.permissions)); put("captured_at", b.capturedAt)
            put("first_install_time", b.firstInstallTime)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        bumpDataRevision()
    }

    override fun updateNotes(pkg: String?): List<UpdateNote> {
        val where = if (pkg != null) "WHERE pkg = ?" else ""
        val args = pkg?.let { arrayOf(it) }
        return readableDatabase.rawQuery(
            "SELECT pkg, from_version, to_version, updated_at, added_permissions, captured_at FROM app_update_note $where " +
                "ORDER BY updated_at DESC", args
        ).use { c -> buildList {
            while (c.moveToNext()) add(UpdateNote(c.getString(0), if (c.isNull(1)) null else c.getLong(1), c.getLong(2),
                c.getLong(3), decodeList(c.getString(4)), c.getLong(5)))
        } }
    }

    override fun insertUpdateNote(note: UpdateNote) {
        writableDatabase.insertWithOnConflict("app_update_note", null, ContentValues().apply {
            put("pkg", note.pkg); put("from_version", note.fromVersion); put("to_version", note.toVersion)
            put("updated_at", note.updatedAt); put("added_permissions", encodeList(note.addedPermissions))
            put("captured_at", note.capturedAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        bumpDataRevision()
    }

    /** Package names never contain a comma, so a comma-joined list round-trips without a JSON layer. */
    private fun encodeList(items: List<String>): String = items.joinToString(",")
    private fun decodeList(text: String?): List<String> = text?.split(',')?.filter { it.isNotEmpty() }.orEmpty()

    /**
     * An older build than the one that wrote this database cannot read it, and would fail on every
     * read rather than once. Before the helper opens a database written by a newer build (a higher
     * `user_version`), the whole file is renamed aside next to the live one (see [keptDatabaseFile])
     * and a fresh database takes its place: the older app opens with an empty history, not a crash,
     * and nothing this phone recorded — including the management audit in `user_action`, which is
     * promised never to be pruned — is dropped. The kept file can be read with SQLite or copied off
     * the phone while the app's data directory is accessible.
     *
     * The helper's own downgrade path is only reached when the newer file could not be set aside
     * before the open (see [preserveNewerDatabase]). It never rebuilds in place — dropping the
     * tables would take the record and the audit with it. It throws [NewerDatabaseException] and
     * the helper's transaction is rolled back with the file untouched; [getWritableDatabase]
     * catches that, sets the newer file aside then and opens a fresh database in its place. If the
     * file still cannot be set aside, initialization stops with [DatabaseUnavailableException] and
     * the newer file stays as it was.
     */
    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        android.util.Log.w(TAG, "database at version $oldVersion, this build reads $newVersion: keeping it aside, not rebuilding")
        throw NewerDatabaseException(oldVersion, newVersion)
    }

    /**
     * Renames a database written by a newer build aside before [SQLiteOpenHelper] would open it.
     * `-wal`, `-shm` and `-journal` companions move with the main file so the kept database stays
     * consistent. Only runs while the helper is about to open for the first time in this object;
     * the file's own `user_version` is read through SQLite so a version change still living in the
     * write-ahead log counts too. Opening and moving are serialized across all helpers in this
     * process, so two of them cannot move or open the same files at once.
     */
    override fun getWritableDatabase(): SQLiteDatabase = synchronized(databaseOpenLock) {
        preserveNewerDatabase()
        try {
            super.getWritableDatabase()
        } catch (refused: NewerDatabaseException) {
            openAfterDowngradeRefusal(refused)
        }
    }

    override fun getReadableDatabase(): SQLiteDatabase = synchronized(databaseOpenLock) {
        preserveNewerDatabase()
        try {
            super.getReadableDatabase()
        } catch (refused: NewerDatabaseException) {
            openAfterDowngradeRefusal(refused)
        }
    }

    /**
     * Logs the journal mode the database is using when it is opened ([setWriteAheadLoggingEnabled]
     * asks for WAL in the initializer). The line lets a device check confirm the mode from logcat
     * without attaching a debugger. A failed probe is logged as unknown and never keeps the database
     * from opening.
     */
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        val mode = runCatching {
            db.rawQuery("PRAGMA journal_mode", null).use { if (it.moveToFirst()) it.getString(0) else "?" }
        }.getOrDefault("?")
        android.util.Log.i(TAG, "database journal mode: $mode")
    }

    /**
     * The helper itself found the file newer than [VERSION] (the upfront check could not isolate it
     * first, for example because reading its version failed for a moment). Nothing was changed: the
     * upgrade transaction was rolled back. Set the newer file aside now and open a fresh database
     * in its place; if that cannot be done, initialization stops rather than touch the file.
     */
    private fun openAfterDowngradeRefusal(refused: NewerDatabaseException): SQLiteDatabase {
        recordedIdentities.clear()
        checkedForNewerDatabase = false
        preserveNewerDatabase()
        return try {
            super.getWritableDatabase()
        } catch (again: NewerDatabaseException) {
            throw DatabaseUnavailableException(
                "A record written by a newer Mingji (version ${again.oldVersion}) could not be set aside; it was left unchanged.", again
            )
        }
    }

    @Synchronized
    private fun preserveNewerDatabase() {
        if (checkedForNewerDatabase) return
        // Finish a move an earlier process was stopped in the middle of before anything opens the
        // live files: a half-moved set of database and companions is never opened as the record.
        recoverPendingMove()
        if (!databaseFile.exists()) {
            checkedForNewerDatabase = true
            return
        }
        val onDisk = try {
            SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.version }
        } catch (e: SQLiteException) {
            // Leave a file SQLite itself cannot open to SQLiteOpenHelper's own handling; should the
            // helper then still find it newer, [onDowngrade] refuses and the refusal is handled above.
            null
        }
        if (onDisk == null || onDisk <= VERSION) {
            checkedForNewerDatabase = true
            return
        }
        val kept = keptDatabaseFile(onDisk)
        try {
            // Journal the move first, then move the companions and the main file last: if the
            // process stops in the middle, the next start finds the journal and finishes the move.
            writeMoveJournal(kept)
            moveDatabaseFiles(kept)
            journalFile.delete()
        } catch (e: IOException) {
            throw DatabaseUnavailableException(
                "A record written by a newer Mingji (version $onDisk) could not be set aside; it was left for the next start.", e
            )
        }
        rememberKeptDatabase(kept)
        android.util.Log.w(TAG, "database at version $onDisk, this build reads $VERSION: kept as ${kept.name}, starting the record over")
        recordedIdentities.clear()
        checkedForNewerDatabase = true
    }

    private val journalFile: File get() = File(databaseFile.parentFile, "${databaseFile.name}.move")

    /** Records the target of a move about to start, so an interrupted move can be finished later. */
    private fun writeMoveJournal(kept: File) {
        val pending = File(kept.parentFile, "${journalFile.name}.tmp")
        pending.writeText(kept.name)
        try {
            Files.move(pending.toPath(), journalFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(pending.toPath(), journalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /**
     * Moves the database and its companions to [kept], companions first and the main file last so
     * the live path only loses its database once its WAL moved with it. An existing target is not
     * overwritten: the move stops with an [IOException] instead.
     */
    private fun moveDatabaseFiles(kept: File) {
        for (suffix in COMPANION_SUFFIXES) {
            val from = File(databaseFile.path + suffix)
            if (!from.exists()) continue
            val to = File(kept.path + suffix)
            if (to.exists()) throw IOException("${to.name} already exists; not overwriting it")
            try {
                Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: IOException) {
                // Different volume or a file system without atomic rename: fall back to a plain move.
                Files.move(from.toPath(), to.toPath())
            }
        }
    }

    /** Finishes a move that was interrupted between its journal and its last file. */
    private fun recoverPendingMove() {
        val journal = journalFile
        if (!journal.exists()) return
        val parent = databaseFile.parentFile
        val name = runCatching { journal.readText().trim() }.getOrNull().orEmpty()
        val kept = parent?.let { File(it, name) }
        if (kept == null || name.isEmpty() || kept.parentFile != parent || !name.startsWith(databaseFile.name + ".kept-v")) {
            throw DatabaseUnavailableException(
                "A pending move of a newer record cannot be read (${journal.name}); the record was left unchanged."
            )
        }
        try {
            moveDatabaseFiles(kept)
            journal.delete()
        } catch (e: IOException) {
            throw DatabaseUnavailableException(
                "A newer record could not be set aside while finishing an earlier move; it was left unchanged.", e
            )
        }
        rememberKeptDatabase(kept)
        android.util.Log.w(TAG, "finished moving a newer database aside: ${kept.name}")
        recordedIdentities.clear()
    }

    /** Test hook: pretends the newer-database check already ran, to reach the helper's downgrade path. */
    internal fun pretendNewerDatabaseWasChecked() {
        checkedForNewerDatabase = true
    }

    /** Where a database written at [oldVersion] is kept after a downgrade; numbered if that name is taken. */
    internal fun keptDatabaseFile(oldVersion: Int): File {
        val base = File(databaseFile.parentFile, "${databaseFile.name}.kept-v$oldVersion")
        if (!base.exists()) return base
        var n = 2
        while (true) {
            val candidate = File(base.parentFile, "${base.name}.$n")
            if (!candidate.exists()) return candidate
            n++
        }
    }

    /** Lets [prune] find old rows of every table by time alone. */
    private fun indexRecordTimes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS call_time ON call (t)")
        db.execSQL("CREATE INDEX IF NOT EXISTS connection_time ON connection (t)")
        db.execSQL("CREATE INDEX IF NOT EXISTS process_time ON process_start (t)")
    }

    /**
     * Drops the monitoring records from before [before], and the sessions that ended before it: the
     * store keeps a rolling window, so its size, and the time a report takes, stop growing. What the
     * user did to apps from here is kept: it is small and tells an app's management history.
     */
    override fun prune(before: Long) {
        val db = writableDatabase
        val args = arrayOf(before.toString())
        // What went, by what reads it: a prune that removed nothing (most hourly runs do) must leave
        // every revision and the decoded hour cache as they were, or the next report starts cold.
        var hourRows = 0
        var connectionRows = 0
        var dnsRows = 0
        var allRows = 0
        db.beginTransaction()
        try {
            for (table in listOf("access", "call", "connection", "dns", "process_start", "monitor_event")) {
                val n = db.delete(table, "t < CAST(? AS INTEGER)", args)
                allRows += n
                if (table == "access" || table == "call") hourRows += n
                if (table == "connection") connectionRows += n
                if (table == "dns") dnsRows += n
            }
            // An hour holding pruned rows no longer matches what it summed; drop it and its markers.
            // A dropped summary needs the cache cleared; markers alone (an empty hour's built flag)
            // leave the cached empty answer valid.
            val summaryRows = db.delete("hour_summary", "hour < CAST(? AS INTEGER)", args)
            hourRows += summaryRows
            allRows += summaryRows
            for (table in listOf("hour_summary_built", "hour_dirty")) {
                allRows += db.delete(table, "hour < CAST(? AS INTEGER)", args)
            }
            allRows += db.delete("op_history", "span_to <= CAST(? AS INTEGER)", args)
            allRows += db.delete("session", "end_t IS NOT NULL AND end_t < CAST(? AS INTEGER)", args)
            db.setTransactionSuccessful()
            recordedIdentities.clear()
        } finally {
            db.endTransaction()
        }
        // Cleared after the commit so a read between the delete and commit cannot cache pruned rows.
        if (hourRows > 0) hourSummaryCache.clear()
        if (connectionRows > 0) revisions.bumpConnections()
        if (dnsRows > 0) revisions.bumpDns()
        if (allRows > 0) bumpDataRevision()
    }

    /** The system's long-term access counts, one row per app, operation and time slot (see [OpCount]). */
    private fun createOpHistoryTable(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS op_history (
                span_from INTEGER NOT NULL, span_to INTEGER NOT NULL, uid INTEGER NOT NULL, pkg TEXT NOT NULL, op TEXT NOT NULL,
                fg INTEGER NOT NULL, bg INTEGER NOT NULL, fg_rejected INTEGER NOT NULL, bg_rejected INTEGER NOT NULL,
                duration INTEGER NOT NULL, UNIQUE (span_from, uid, pkg, op))"""
        )
    }

    /**
     * How often [pkg] used [op] between [from] and [to] by the system's count: in the foreground, in
     * the background, and refused in each. [from] to [to] is one of the system's time slots: a quarter
     * of an hour lately, up to days or weeks for older ones.
     */
    data class OpCount(
        val from: Long, val to: Long, val uid: Int, val pkg: String, val op: String,
        val fg: Long, val bg: Long, val fgRejected: Long, val bgRejected: Long, val durationMs: Long
    )

    /**
     * Refreshes the system counts, retaining cached slots the allowlist prevents us from reading.
     * Reports whether the table changed: an empty read is a whole refresh too, and it drops the
     * slots the system no longer counts.
     */
    override fun replaceOpCounts(counts: List<OpCount>, since: Long, slots: List<LongRange>): Boolean {
        val db = writableDatabase
        var changed = false
        db.beginTransaction()
        try {
            val policy = exclusions
            val retained = if (policy.rules.isEmpty()) emptyList() else {
                val packages = policy.rules.mapTo(HashSet()) { it.pkg }
                db.rawQuery(
                    "SELECT span_from, span_to, uid, pkg, op, fg, bg, fg_rejected, bg_rejected, duration FROM op_history",
                    null
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            if (cursor.getString(3) !in packages) continue
                            val row = cursor.readOpCount()
                            if (keepCachedOpCount(row, policy, since, slots)) add(row)
                        }
                    }
                }
            }
            val stored = db.rawQuery("SELECT COUNT(*) FROM op_history", null)
                .use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
            db.delete("op_history", null, null)
            for (c in retained + counts) db.insertWithOnConflict("op_history", null, ContentValues().apply {
                put("span_from", c.from); put("span_to", c.to); put("uid", c.uid); put("pkg", c.pkg); put("op", c.op)
                put("fg", c.fg); put("bg", c.bg); put("fg_rejected", c.fgRejected); put("bg_rejected", c.bgRejected)
                put("duration", c.durationMs)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
            recordedIdentities.clear()
            // A count that was read is worth redrawing even when it lands on rows that already exist;
            // an empty read changed the table only by dropping rows it still held.
            changed = counts.isNotEmpty() || stored != retained.size
            return changed
        } finally {
            db.endTransaction()
            if (changed) bumpDataRevision()
        }
    }

    /** Counts of slots whose middle falls within [from, to), optionally of one uid. */
    override fun opCounts(from: Long, to: Long, uid: Int?): List<OpCount> {
        // Every slot that reaches into the window; what of it counts there is the reader's to cut.
        val range = "span_to > ? AND span_from < ?"
        val where = if (uid == null) range else "$range AND uid = ?"
        val args = listOfNotNull(from.toString(), to.toString(), uid?.toString()).toTypedArray()
        return readableDatabase.rawQuery(
            "SELECT span_from, span_to, uid, pkg, op, fg, bg, fg_rejected, bg_rejected, duration FROM op_history WHERE $where", args
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(c.readOpCount())
            }.filterNot { exclusions.hides(it.uid, it.pkg) }
        }
    }

    private fun createLookupTable(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS dns (
                t INTEGER NOT NULL, end_t INTEGER NOT NULL, uid INTEGER NOT NULL, domain TEXT NOT NULL, qtype INTEGER NOT NULL,
                answers TEXT NOT NULL, rcode INTEGER NOT NULL, count INTEGER NOT NULL)"""
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS dns_uid ON dns (uid, t)")
        db.execSQL("CREATE INDEX IF NOT EXISTS dns_time ON dns (t)")
    }

    /**
     * Lookups of one name of one type by [uid] between [t] and [end], [count] of them, as the domain
     * recorder saw them pass; [answers] are the addresses given, [rcode] the DNS result (0 found,
     * 3 no such name), -1 when no answer came.
     */
    data class Lookup(
        val t: Long, val end: Long, val uid: Int, val domain: String, val type: Int, val answers: List<String>,
        val rcode: Int, val count: Int
    )

    /**
     * Writes a batch of lookups as one transaction: all of them or none. A row that cannot be written
     * raises, so the caller keeps what it passed instead of taking a failed write for a stored one.
     */
    fun insertLookups(lookups: List<Lookup>) {
        if (lookups.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val policy = exclusions
            for (l in lookups) {
                if (policy.blocks(l.uid, null, l.t, l.end)) continue
                // insertOrThrow rather than insert, which turns a failure into -1 and logs it: a row that
                // did not reach the disk must raise here, or the caller takes it for written and drops it.
                // executeInsert can also answer -1 without throwing, so the promise is checked as well.
                val row = db.insertOrThrow("dns", null, ContentValues().apply {
                    put("t", l.t); put("end_t", l.end); put("uid", l.uid); put("domain", l.domain); put("qtype", l.type)
                    put("answers", l.answers.joinToString(",")); put("rcode", l.rcode); put("count", l.count)
                })
                check(row != -1L) { "a lookup was not written" }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bumpDataRevision()
    }

    override fun lookups(from: Long, to: Long, uid: Int?): List<Lookup> =
        buildList { forEachLookup(from, to, uid) { add(it) } }

    /** The lookups [lookups] returns, one row at a time. */
    override fun forEachLookup(from: Long, to: Long, uid: Int?, each: (Lookup) -> Unit) {
        readableDatabase.rawQuery(
            "SELECT t, end_t, uid, domain, qtype, answers, rcode, count FROM dns WHERE t >= ? AND t <= ?" +
                (if (uid == null) "" else " AND uid = ?") + " ORDER BY t",
            listOfNotNull(from.toString(), to.toString(), uid?.toString()).toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                val lookup = Lookup(
                    c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3), c.getInt(4),
                    c.getString(5).split(',').filter { it.isNotEmpty() }, c.getInt(6), c.getInt(7)
                )
                if (!exclusions.hides(lookup.uid)) each(lookup)
            }
        }
    }

    /**
     * Positive-answer lookups (rcode 0) starting at or after [from] whose rowid is above [afterRowId],
     * in rowid order: only rows a [DomainNames] can use, read incrementally by the report builder.
     * Answers the highest rowid scanned ([afterRowId] when none), advancing across negative answers
     * too so they are not rescanned on every later report; hidden uids are skipped like
     * [forEachLookup]. There is no upper time bound on purpose: a row past a window's end is never
     * matched by a connection inside it (matches are searched by answer time up to the connection),
     * and skipping it here could hide it from a later, wider window that reuses the same cursor.
     */
    override fun forEachLookupAfter(afterRowId: Long, from: Long, each: (Lookup) -> Unit): Long {
        var last = afterRowId
        readableDatabase.rawQuery(
            "SELECT rowid, rcode, t, end_t, uid, domain, qtype, answers, count FROM dns " +
                "WHERE rowid > ? AND t >= ? ORDER BY rowid",
            arrayOf(afterRowId.toString(), from.toString())
        ).use { c ->
            while (c.moveToNext()) {
                last = c.getLong(0)
                // Negative answers still move the cursor but never build a Lookup or reach the index.
                if (c.getInt(1) != 0) continue
                val lookup = Lookup(
                    c.getLong(2), c.getLong(3), c.getInt(4), c.getString(5), c.getInt(6),
                    c.getString(7).split(',').filter { it.isNotEmpty() }, 0, c.getInt(8)
                )
                if (!exclusions.hides(lookup.uid)) each(lookup)
            }
        }
        return last
    }

    private fun createUserActionTable(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS user_action (t INTEGER NOT NULL, uid INTEGER NOT NULL, pkg TEXT NOT NULL, action TEXT NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS user_action_pkg ON user_action (pkg, t)")
    }

    /** What happened to frozen apps without the user asking here: see [PackageEvent]. */
    private fun createPackageEventTable(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS package_event (t INTEGER NOT NULL, uid INTEGER NOT NULL, pkg TEXT NOT NULL, event TEXT NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS package_event_pkg ON package_event (pkg, t)")
    }

    /**
     * Keeps why a management action ended as it did, who ran it and how far it reached: every action
     * is kept, including failures and attempts that did not run. Rows written before version 12 were
     * only recorded when they succeeded, so they read as [UserAction.ok] with no extra fields.
     */
    private fun addUserActionAudit(db: SQLiteDatabase) {
        addColumn(db, "user_action", "ok", "INTEGER NOT NULL DEFAULT 1")
        addColumn(db, "user_action", "result", "TEXT")
        addColumn(db, "user_action", "identity", "TEXT")
        addColumn(db, "user_action", "scope", "TEXT")
        addColumn(db, "user_action", "detail", "TEXT")
        db.execSQL("CREATE INDEX IF NOT EXISTS user_action_time ON user_action (t)")
    }

    /**
     * Keeps the action the user asked for apart from the one that took effect (a whole-phone removal
     * the phone narrowed to this user), and the choices made for it (whether data is kept, whether
     * updates are rolled back first).
     */
    private fun addUserActionRequestAndOptions(db: SQLiteDatabase) {
        addColumn(db, "user_action", "requested", "TEXT")
        addColumn(db, "user_action", "keep_data", "INTEGER")
        addColumn(db, "user_action", "reset_updates", "INTEGER")
    }

    /** Marks an attempt the app made without the user asking here: the automatic refreeze after a lapse. */
    private fun addUserActionAuto(db: SQLiteDatabase) {
        addColumn(db, "user_action", "auto", "INTEGER")
    }

    /**
     * A management record of an app: something the user did to it from here (disable, enable,
     * uninstall, remove, restore and so on), or, from [insertPackageEvent], an [PackageEvent] seen after.
     * [ok] is false for an attempt that failed or did not run; [result] names how it ended, [identity]
     * who ran it (shell or root), [scope] how far it reached (this user or the whole phone), and
     * [detail] holds any evidence or output the phone gave back. [requested] is the action asked for
     * when it differs from what took effect; [keepData] and [resetUpdates] are the choices made for it;
     * [auto] marks an attempt made without the user asking here (the automatic refreeze after a lapse),
     * which the audit keeps like any other but the app timeline does not show as the user's own act.
     */
    data class UserAction(
        val t: Long, val uid: Int, val pkg: String, val action: String,
        val ok: Boolean = true,
        val result: String? = null,
        val identity: String? = null,
        val scope: String? = null,
        val detail: String? = null,
        val requested: String? = null,
        val keepData: Boolean? = null,
        val resetUpdates: Boolean? = null,
        val auto: Boolean = false
    )

    /** One attention item of one app marked as matching expectations: reminders drop it, records stay. Keyed by package, never uid. */
    data class Expectation(val pkg: String, val item: String, val createdAt: Long)

    /** What a package looked like when last captured, to tell what an update changed. */
    data class UpdateBaseline(
        val pkg: String, val versionCode: Long, val updatedAt: Long,
        val permissions: List<String>, val capturedAt: Long,
        val firstInstallTime: Long = 0L
    )

    /** The difference one update brought for a package: what it newly declares; behavior is compared from records. */
    data class UpdateNote(
        val pkg: String, val fromVersion: Long?, val toVersion: Long, val updatedAt: Long,
        val addedPermissions: List<String>, val capturedAt: Long
    )

    /** Seen about an app frozen from here, without the user asking here. */
    enum class PackageEvent(val id: String) {
        /** Found turned on again after it was frozen from here; who turned it on is not known. */
        LAPSED("lapsed"),
        /** Frozen again from here, by the setting that does so when a freeze lapses. */
        REFROZEN("refrozen")
    }

    override fun insertUserAction(a: UserAction) {
        // insertOrThrow (and the -1 check) so a row that did not reach the disk raises instead of
        // being taken for written, as in insertLookups.
        val row = writableDatabase.insertOrThrow("user_action", null, ContentValues().apply {
            put("t", a.t); put("uid", a.uid); put("pkg", a.pkg); put("action", a.action)
            put("ok", if (a.ok) 1 else 0); put("result", a.result); put("identity", a.identity)
            put("scope", a.scope); put("detail", a.detail?.take(MAX_ACTION_DETAIL))
            put("requested", a.requested)
            put("keep_data", a.keepData?.let { if (it) 1 else 0 })
            put("reset_updates", a.resetUpdates?.let { if (it) 1 else 0 })
            put("auto", if (a.auto) 1 else 0)
        })
        check(row != -1L) { "a user action was not written" }
        recordedIdentities.clear()
        bumpDataRevision()
    }

    override fun insertPackageEvent(t: Long, uid: Int, pkg: String, event: PackageEvent) {
        val row = writableDatabase.insertOrThrow("package_event", null, ContentValues().apply {
            put("t", t); put("uid", uid); put("pkg", pkg); put("event", event.id)
        })
        check(row != -1L) { "a package event was not written" }
        bumpDataRevision()
    }

    /**
     * The user's actions that took effect and the [PackageEvent]s in [from]..[to], oldest first; the
     * event's id stands as the action. An attempt the app made on its own ([UserAction.auto]) is not
     * the user's act and is left to [managementLog]: a lapsed freeze looks like a freeze whether an
     * automatic refreeze worked or not.
     */
    override fun userActions(from: Long, to: Long, pkg: String?): List<UserAction> {
        val where = "t >= ? AND t <= ?" + (if (pkg != null) " AND pkg = ?" else "")
        val args = listOfNotNull(from.toString(), to.toString(), pkg)
        return readableDatabase.rawQuery(
            "SELECT t, uid, pkg, action FROM user_action WHERE ok = 1 AND COALESCE(auto, 0) = 0 AND $where UNION ALL " +
                "SELECT t, uid, pkg, event FROM package_event WHERE $where ORDER BY t",
            (args + args).toTypedArray()
        ).use { c -> buildList { while (c.moveToNext()) add(UserAction(c.getLong(0), c.getInt(1), c.getString(2), c.getString(3))) } }
    }

    /**
     * Every management attempt in [from]..[to], oldest first, successful or not, with how it ended,
     * who ran it, how far it reached and the phone's own output. Unlike monitoring rows, these are
     * never pruned.
     */
    override fun managementLog(from: Long, to: Long, pkg: String?, uid: Int?): List<UserAction> {
        val where = buildString {
            append("t >= ? AND t <= ?")
            if (pkg != null) append(" AND pkg = ?")
            if (uid != null) append(" AND uid = ?")
        }
        val args = listOfNotNull(from.toString(), to.toString(), pkg, uid?.toString())
        return readableDatabase.rawQuery(
            "SELECT t, uid, pkg, action, ok, result, identity, scope, detail, requested, keep_data, reset_updates, auto " +
                "FROM user_action WHERE $where ORDER BY t, rowid",
            args.toTypedArray()
        ).use { c -> buildList { while (c.moveToNext()) add(c.readManagementRow()) } }
    }

    /**
     * One page of [managementLog], newest first, for the page that shows the log without reading
     * every row into memory. [offset] is the number of newer rows already read.
     */
    override fun managementLogPage(limit: Int, offset: Int): List<UserAction> {
        if (limit <= 0 || offset < 0) return emptyList()
        return readableDatabase.rawQuery(
            "SELECT t, uid, pkg, action, ok, result, identity, scope, detail, requested, keep_data, reset_updates, auto " +
                "FROM user_action ORDER BY t DESC, rowid DESC LIMIT ? OFFSET ?",
            arrayOf(limit.toString(), offset.toString())
        ).use { c -> buildList { while (c.moveToNext()) add(c.readManagementRow()) } }
    }

    /**
     * When [pkg]'s newest unfreeze attempt whose result was not confirmed (ok = 0, result
     * [PackageChangeFailure.UNVERIFIED]) was made, or null when every unfreeze was confirmed one way
     * or the other. Such an attempt may have taken effect while the record still shows the app frozen,
     * so the freeze watch does not refreeze the app on its own.
     */
    override fun latestUnconfirmedUnfreeze(pkg: String): Long? =
        readableDatabase.rawQuery(
            "SELECT MAX(t) FROM user_action WHERE pkg = ? AND ok = 0 AND action = ? AND result = ?",
            arrayOf(pkg, ManageAction.ENABLE.id, PackageChangeFailure.UNVERIFIED.name)
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    private fun Cursor.readManagementRow() = UserAction(
        getLong(0), getInt(1), getString(2), getString(3),
        ok = getInt(4) != 0, result = getString(5), identity = getString(6),
        scope = getString(7), detail = getString(8), requested = getString(9),
        keepData = if (isNull(10)) null else getInt(10) != 0,
        resetUpdates = if (isNull(11)) null else getInt(11) != 0,
        auto = getInt(12) != 0
    )

    private fun createSessionTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS session (id INTEGER PRIMARY KEY AUTOINCREMENT, start_t INTEGER NOT NULL, end_t INTEGER)")
        db.execSQL("CREATE TABLE IF NOT EXISTS monitor_event (t INTEGER NOT NULL, state TEXT NOT NULL, reason TEXT, UNIQUE (t, state))")
    }

    /**
     * A monitoring session: from the user starting the monitor to the user stopping it; [end] is
     * null while it runs. Restarts and interruptions in between stay within the session.
     */
    data class Session(val id: Long, val start: Long, val end: Long?)

    /**
     * start, alive or stop from the monitor; lost marks spooled events dropped before the app read
     * them. [until] is the end of the stretch a gap note covers (`trace` and `proc`, protocol 42),
     * null for a note that marks a single moment or a break whose stretch is not known.
     */
    data class MonitorEvent(val t: Long, val state: String, val reason: String?, val until: Long? = null)

    override fun startSession(t: Long): Long =
        writableDatabase.insert("session", null, ContentValues().apply { put("start_t", t) }).also { bumpDataRevision() }

    override fun endSession(id: Long, t: Long) {
        writableDatabase.update("session", ContentValues().apply { put("end_t", t) }, "id = ?", arrayOf(id.toString()))
        bumpDataRevision()
    }

    override fun sessions(): List<Session> = readableDatabase.rawQuery("SELECT id, start_t, end_t FROM session ORDER BY start_t DESC", null).use { c ->
        buildList { while (c.moveToNext()) add(Session(c.getLong(0), c.getLong(1), if (c.isNull(2)) null else c.getLong(2))) }
    }

    override fun hasOpenSession(): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM session WHERE end_t IS NULL LIMIT 1", null).use { it.moveToFirst() }

    override fun insertMonitorEvent(db: SQLiteDatabase, e: MonitorEvent): Long =
        db.insertWithOnConflict("monitor_event", null, ContentValues().apply {
            put("t", e.t); put("state", e.state); put("reason", e.reason); put("until_t", e.until)
        }, SQLiteDatabase.CONFLICT_IGNORE).also { if (it != -1L) bumpDataRevision() }

    override fun monitorEvents(from: Long, to: Long): List<MonitorEvent> =
        buildList { forEachMonitorEvent(from, to) { add(it) } }

    /** The newest note in [state] at or before [atOrBefore], by its time; the row read for a collection profile in effect. */
    override fun lastMonitorEvent(state: String, atOrBefore: Long): MonitorEvent? =
        readableDatabase.rawQuery(
            "SELECT t, state, reason, until_t FROM monitor_event WHERE state = ? AND t <= ? ORDER BY t DESC LIMIT 1",
            arrayOf(state, atOrBefore.toString())
        ).use { c ->
            if (c.moveToFirst()) MonitorEvent(c.getLong(0), c.getString(1), c.getString(2), if (c.isNull(3)) null else c.getLong(3)) else null
        }

    /** The notes [monitorEvents] returns, one row at a time. */
    override fun forEachMonitorEvent(from: Long, to: Long, each: (MonitorEvent) -> Unit) {
        readableDatabase.rawQuery(
            "SELECT t, state, reason, until_t FROM monitor_event WHERE t >= ? AND t <= ? ORDER BY t", arrayOf(from.toString(), to.toString())
        ).use { c ->
            while (c.moveToNext()) each(MonitorEvent(c.getLong(0), c.getString(1), c.getString(2), if (c.isNull(3)) null else c.getLong(3)))
        }
    }

    private fun addCallThread(db: SQLiteDatabase) {
        addColumn(db, "call", "thread", "TEXT")
        db.execSQL("DROP INDEX IF EXISTS call_identity")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS call_identity ON call (t, uid, IFNULL(process, ''), IFNULL(thread, ''), iface, method)")
    }

    private fun createConnectionTable(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS connection (
                t INTEGER NOT NULL, end_t INTEGER NOT NULL, uid INTEGER NOT NULL, proto TEXT NOT NULL, addr TEXT NOT NULL,
                port INTEGER NOT NULL, count INTEGER NOT NULL, state TEXT, screen INTEGER, UNIQUE (t, uid, proto, addr, port))"""
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS connection_uid ON connection (uid, t)")
    }

    private fun addUnattendedBytes(db: SQLiteDatabase) {
        addColumn(db, "connection", "sent_unattended", "INTEGER")
    }

    private fun addConnectionBytes(db: SQLiteDatabase) {
        addColumn(db, "connection", "sent", "INTEGER")
        addColumn(db, "connection", "received", "INTEGER")
    }

    /**
     * Adds [column] unless the table already has it. A step normally runs once; it also runs against a
     * database [onDowngrade] rebuilt at this version, which already holds every column.
     */
    private fun addColumn(db: SQLiteDatabase, table: String, column: String, type: String) {
        val present = db.rawQuery("PRAGMA table_info(`$table`)", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(1)) }.any { it == column }
        }
        if (!present) db.execSQL("ALTER TABLE `$table` ADD COLUMN $column $type")
    }

    override fun insertConnection(db: SQLiteDatabase, c: Connection) {
        db.insertWithOnConflict("connection", null, ContentValues().apply {
            put("t", c.t); put("end_t", c.end); put("uid", c.uid); put("proto", c.proto); put("addr", c.addr)
            put("port", c.port); put("count", c.count); put("state", c.state); put("screen", c.screen?.let { if (it) 1 else 0 })
            put("sent", c.sent); put("received", c.received); put("sent_unattended", c.sentUnattended)
            // The monitor writes a connection again as it goes on, with the same start: the latest stands.
        }, SQLiteDatabase.CONFLICT_REPLACE)
        revisions.bumpConnections()
        bumpDataRevision()
    }

    override fun connections(from: Long, to: Long, uid: Int?): List<Connection> =
        buildList { forEachConnection(from, to, uid) { add(it) } }

    /** The connections [connections] returns, one row at a time. */
    override fun forEachConnection(from: Long, to: Long, uid: Int?, each: (Connection) -> Unit) {
        val where = if (uid == null) "t >= ? AND t <= ?" else "t >= ? AND t <= ? AND uid = ?"
        val args = listOfNotNull(from.toString(), to.toString(), uid?.toString()).toTypedArray()
        readableDatabase.rawQuery(
            "SELECT t, end_t, uid, proto, addr, port, count, state, screen, sent, received, sent_unattended FROM connection WHERE $where ORDER BY t", args
        ).use { c ->
            while (c.moveToNext()) {
                val connection = Connection(
                    c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3), c.getString(4), c.getInt(5), c.getInt(6),
                    c.getString(7), if (c.isNull(8)) null else c.getInt(8) == 1,
                    if (c.isNull(9)) null else c.getLong(9), if (c.isNull(10)) null else c.getLong(10),
                    if (c.isNull(11)) null else c.getLong(11)
                )
                if (!hidesRow(connection.uid, null)) each(connection)
            }
        }
    }

    override fun meta(key: String): Long = readableDatabase.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use {
        if (it.moveToFirst()) it.getLong(0) else 0L
    }

    /**
     * Package identities explicitly named by Android or a management record, newest first. The four
     * tables are read once per user and kept until one of them is written, so typing costs a walk
     * over the identities instead of a scan of every row.
     */
    override fun recordedPackages(query: String, user: Int): List<AppKey> {
        val needle = query.asciiLower()
        return buildList {
            val seen = HashSet<String>()
            for ((pkg, uid) in recordedIdentities.getOrPut(user) { readRecordedIdentities(user) }) {
                if (needle.isNotEmpty() && !pkg.asciiLower().contains(needle)) continue
                if (Management.isCatalogPackage(pkg) && !exclusions.hides(uid, pkg) && seen.add(pkg)) add(AppKey(uid, pkg))
            }
        }
    }

    /** Every identity the search may name, in the order [recordedPackages] lists them. */
    private fun readRecordedIdentities(user: Int): List<Pair<String, Int>> = readableDatabase.rawQuery(
        """SELECT pkg, uid, MAX(seen) AS last_seen FROM (
            SELECT pkg, uid, t AS seen FROM access WHERE pkg IS NOT NULL
            UNION ALL SELECT pkg, uid, span_to AS seen FROM op_history
            UNION ALL SELECT pkg, uid, t AS seen FROM user_action
            UNION ALL SELECT substr(ltrim(component, '{'), 1, instr(ltrim(component, '{'), '/') - 1), uid, t AS seen
                FROM process_start WHERE instr(component, '/') > 0
        ) WHERE uid >= ? AND uid < ?
        GROUP BY pkg, uid ORDER BY last_seen DESC, uid""",
        arrayOf((user * 100_000).toString(), ((user + 1) * 100_000).toString())
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getInt(1)) } }

    override fun setMeta(db: SQLiteDatabase, key: String, value: Long) {
        db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", key); put("value", value) },
            SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun insertAccess(db: SQLiteDatabase, a: Access): Boolean {
        recordedIdentities.clear()
        val inserted = db.insertWithOnConflict("access", null, ContentValues().apply {
            put("t", a.t); put("end_t", a.end); put("op", a.op); put("uid", a.uid); put("pkg", a.pkg); put("attr", a.attr)
            put("count", a.count); put("state", a.state); put("screen", a.screen?.let { if (it) 1 else 0 })
            put("result", a.result); put("proxied", if (a.proxied) 1 else 0); put("source", a.source)
        }, SQLiteDatabase.CONFLICT_IGNORE) != -1L
        if (inserted) {
            recordDaily(db, a.t, a.end, a.op, a.uid, a.pkg, a.count, a.state, a.screen, a.denied, a.source)
            markHoursDirty(db, a.t, a.end)
            bumpDataRevision()
        }
        return inserted
    }

    /**
     * Marks every hour whose cached summary can read a row from [t] to [end]: the hour it starts
     * in, the hour its end reaches, and one hour on either side for the 65-second context.
     */
    private fun markHoursDirty(db: SQLiteDatabase, t: Long, end: Long) {
        val pad = HourSummaryRow.PAD_MS
        val first = HourSummaryRow.hourOf(t - pad)
        val last = HourSummaryRow.hourOf(maxOf(t, end) + pad)
        hourSummaryCache.invalidate(first, last)
        if (dirtyBatch.hold(first, last)) return
        var hour = first
        while (hour <= last) {
            val inserted = db.insertWithOnConflict("hour_dirty", null, ContentValues().apply {
                put("hour", hour); put("seq", 1L)
            }, SQLiteDatabase.CONFLICT_IGNORE)
            if (inserted == -1L) {
                db.execSQL("UPDATE hour_dirty SET seq = seq + 1 WHERE hour = ?", arrayOf(hour.toString()))
            }
            hour += HourSummaryRow.HOUR_MS
        }
    }

    override fun <T> writeBatch(db: SQLiteDatabase, block: () -> T): T {
        db.beginTransaction()
        // After acquiring the transaction another thread's batch has already committed, so an open
        // batch on this thread here means the call is nested: refuse it before it can clear the outer batch.
        if (!revisions.beginBatch()) {
            // End just this nested transaction without failing the outer one.
            db.setTransactionSuccessful()
            db.endTransaction()
            error("writeBatch cannot be nested")
        }
        var committed = false
        try {
            dirtyBatch.begin()
            val result = block()
            dirtyBatch.flush(db)
            db.setTransactionSuccessful()
            db.endTransaction()
            committed = true
            // Bumped only after commit: a reader that sees the new revision must also see the new rows.
            revisions.commitBatch()
            return result
        } finally {
            if (!committed) {
                dirtyBatch.discard()
                if (db.inTransaction()) db.endTransaction()
                revisions.discardBatch()
            }
        }
    }

    /** Marks the hours of the open session row that [closeSession] ends, from its start through its new end. */
    private fun markOpenSessionHourDirty(
        db: SQLiteDatabase, op: String, uid: Int, pkg: String?, attr: String?, end: Long
    ) {
        val args = arrayOf(op, uid.toString(), pkg.orEmpty(), attr.orEmpty(),
            exclusions.resumedAt(uid, pkg, end).toString(), end.toString())
        db.rawQuery(
            """SELECT t FROM access WHERE source = 'active' AND op = ? AND uid = ? AND IFNULL(pkg, '') = ?
                AND IFNULL(attr, '') = ? AND end_t = t AND t BETWEEN ? AND ? ORDER BY t DESC LIMIT 1""", args
        ).use { c -> if (c.moveToFirst()) markHoursDirty(db, c.getLong(0), end) }
    }

    /** Closes the newest open session of the same operation and caller. */
    override fun closeSession(db: SQLiteDatabase, op: String, uid: Int, pkg: String?, attr: String?, end: Long) {
        markOpenSessionHourDirty(db, op, uid, pkg, attr, end)
        db.execSQL(
            """UPDATE access SET end_t = ? WHERE rowid = (
                SELECT rowid FROM access WHERE source = 'active' AND op = ? AND uid = ? AND pkg IS ? AND attr IS ?
                AND end_t = t AND t BETWEEN ? AND ? ORDER BY t DESC LIMIT 1)""",
            arrayOf<Any?>(end, op, uid, pkg, attr, exclusions.resumedAt(uid, pkg, end), end)
        )
        bumpDataRevision()
    }

    override fun insertCall(db: SQLiteDatabase, c: Call) {
        val inserted = db.insertWithOnConflict("call", null, ContentValues().apply {
            put("t", c.t); put("end_t", c.end); put("uid", c.uid); put("pid", c.pid); put("process", c.process)
            put("iface", c.iface); put("method", c.method); put("count", c.count); put("state", c.state); put("thread", c.thread)
            put("screen", c.screen?.let { if (it) 1 else 0 })
        }, SQLiteDatabase.CONFLICT_IGNORE) != -1L
        // A call already on record changed nothing, so its hours stay as they were.
        if (inserted) {
            markHoursDirty(db, c.t, c.end)
            bumpDataRevision()
        }
    }

    override fun calls(from: Long, to: Long, uid: Int?): List<Call> =
        buildList { forEachCall(from, to, uid) { add(it) } }

    /** The calls [calls] returns, one row at a time. */
    override fun forEachCall(from: Long, to: Long, uid: Int?, each: (Call) -> Unit) {
        val where = if (uid == null) "t >= ? AND t <= ?" else "t >= ? AND t <= ? AND uid = ?"
        val args = listOfNotNull(from.toString(), to.toString(), uid?.toString()).toTypedArray()
        readableDatabase.rawQuery(
            "SELECT t, end_t, uid, pid, process, iface, method, count, state, screen, thread FROM call WHERE $where ORDER BY t", args
        ).use { c ->
            while (c.moveToNext()) {
                val call = Call(
                    c.getLong(0), c.getLong(1), c.getInt(2), c.getInt(3), c.getString(4), c.getString(5), c.getString(6),
                    c.getInt(7), c.getString(8), if (c.isNull(9)) null else c.getInt(9) == 1, c.getString(10)
                )
                if (!hidesProcessRow(call.uid, call.process)) each(call)
            }
        }
    }

    override fun insertProcess(db: SQLiteDatabase, p: ProcessStart) {
        recordedIdentities.clear()
        val row = db.insertWithOnConflict("process_start", null, ContentValues().apply {
            put("t", p.t); put("pid", p.pid); put("uid", p.uid); put("process", p.process)
            put("reason", p.reason); put("component", p.component)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        if (row != -1L) bumpDataRevision()
    }

    /**
     * Accesses in [from, to], of [uid] or of every uid. The system's record repeats what the monitor
     * saw while it ran; [SystemRecord] keeps one row per access. The monitor's rows that may cover
     * a record row near either end are read as well, then left out of the result.
     */
    override fun accesses(from: Long, to: Long, uid: Int?): List<Access> =
        buildList { forEachAccess(from, to, uid) { add(it) } }

    /**
     * The uids with an access or a call in [from, to], so a report can be built one uid at a time: a
     * long window then never holds every row at once. [forEachAccess] emits only rows starting in the
     * window (the rows before it only stand for a record near its start), so no uid whose rows would
     * be counted is left out by reading from the monitor window's own start.
     */
    override fun uids(from: Long, to: Long): List<Int> {
        val (lo, hi) = SystemRecord.monitorWindow(from, to)
        val uids = linkedSetOf<Int>()
        readableDatabase.rawQuery(
            "SELECT uid FROM access WHERE t >= ? AND t <= ? AND source != 'history' UNION " +
                "SELECT uid FROM call WHERE t >= ? AND t <= ?",
            arrayOf(lo.toString(), hi.toString(), from.toString(), to.toString())
        ).use { c -> while (c.moveToNext()) uids += c.getInt(0) }
        return uids.toList()
    }

    /**
     * The accesses [accesses] returns, one row at a time, so a writer never holds the whole window.
     * Rows are read by time, and a row of the system's record is held back until no monitor row that
     * could stand for it can still follow. Before the window only the monitor rows that began
     * earlier and still reach into it are read: they are the only earlier ones that can stand for a
     * record near the window's start, and the partial index access_span finds them without walking
     * the hours that cannot.
     */
    override fun forEachAccess(from: Long, to: Long, uid: Int?, each: (Access) -> Unit) {
        val (lo, hi) = SystemRecord.monitorWindow(from, to)
        val repeats = SystemRecord.Repeats()
        val held = ArrayDeque<Access>()
        fun release(row: Access) {
            if (!repeats.covers(row)) each(row)
        }
        readableDatabase.rawQuery(spanningQuery("INDEXED BY access_span", uid), spanningArgs(lo, lo, uid)).use { c ->
            while (c.moveToNext()) {
                val row = readAccess(c)
                if (hidesRow(row.uid, row.pkg)) continue
                if (row.source != "system" && maxOf(row.t, row.end) >= lo) repeats.add(row)
            }
        }
        val where = "t >= ? AND t <= ?" + if (uid == null) "" else " AND uid = ?"
        val args = listOfNotNull(lo.toString(), hi.toString(), uid?.toString()).toTypedArray()
        readableDatabase.rawQuery(
            "SELECT $ACCESS_COLUMNS FROM access WHERE $where" +
                // Rows of an earlier import are left out.
                " AND source != 'history' ORDER BY t",
            args
        ).use { c ->
            while (c.moveToNext()) {
                val row = readAccess(c)
                if (hidesRow(row.uid, row.pkg)) continue
                // The monitor's rows near either end of the window are read to stand for a record row.
                if (row.source != "system" && maxOf(row.t, row.end) >= lo) repeats.add(row)
                if (row.t !in from..to) continue
                held.addLast(row)
                while (held.isNotEmpty() && !repeats.undecided(held.first(), row.t)) release(held.removeFirst())
            }
        }
        while (held.isNotEmpty()) release(held.removeFirst())
    }

    /**
     * Long rows that began before [before] and still ran at or after [reach], in time order, through
     * the partial index access_span. A summary context reads them beside the rows starting inside
     * it so calls near the start still see the session they belong to.
     */
    override fun forEachAccessSpanningBefore(before: Long, reach: Long, uid: Int?, each: (Access) -> Unit) {
        readableDatabase.rawQuery(spanningQuery("INDEXED BY access_span", uid), spanningArgs(before, reach, uid)).use { c ->
            while (c.moveToNext()) {
                val row = readAccess(c)
                if (!hidesRow(row.uid, row.pkg)) each(row)
            }
        }
    }

    private fun readAccess(c: Cursor): Access = Access(
        c.getLong(0), c.getLong(1), c.getString(2), c.getInt(3), c.getString(4), c.getString(5), c.getInt(6),
        c.getString(7), if (c.isNull(8)) null else c.getInt(8) == 1, c.getInt(9), c.getInt(10) == 1, c.getString(11)
    )

    /** Process starts in [from, to], of [uid] or of every uid. */
    override fun processStarts(from: Long, to: Long, uid: Int?): List<ProcessStart> =
        buildList { forEachProcessStart(from, to, uid) { add(it) } }

    /** The process starts [processStarts] returns, one row at a time. */
    override fun forEachProcessStart(from: Long, to: Long, uid: Int?, each: (ProcessStart) -> Unit) {
        readableDatabase.rawQuery(
            "SELECT t, pid, uid, process, reason, component FROM process_start WHERE t >= ? AND t <= ?" +
                (if (uid == null) "" else " AND uid = ?") + " ORDER BY t",
            listOfNotNull(from.toString(), to.toString(), uid?.toString()).toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                val start = ProcessStart(c.getLong(0), c.getInt(1), c.getInt(2), c.getString(3), c.getString(4), c.getString(5))
                if (!hidesProcessStart(start.uid, start.process, start.component)) each(start)
            }
        }
    }

    override val supportsHourSummary: Boolean get() = true

    override fun hourSummaryVersion(): String? = readableDatabase.rawQuery(
        "SELECT value FROM meta_text WHERE key = ?", arrayOf(KEY_HOUR_SUMMARY_VERSION)
    ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    override fun resetHourSummaries(version: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("hour_summary", null, null)
            db.delete("hour_summary_built", null, null)
            db.delete("hour_dirty", null, null)
            db.insertWithOnConflict("meta_text", null, ContentValues().apply {
                put("key", KEY_HOUR_SUMMARY_VERSION); put("value", version)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        hourSummaryCache.clear()
    }

    override fun hourSummaryBuiltHours(fromHour: Long, toHour: Long): Set<Long> =
        readableDatabase.rawQuery(
            "SELECT hour FROM hour_summary_built WHERE hour >= ? AND hour < ?", arrayOf(fromHour.toString(), toHour.toString())
        ).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }

    override fun hourSummaryDirtyHours(fromHour: Long, toHour: Long): Set<Long> =
        readableDatabase.rawQuery(
            "SELECT hour FROM hour_dirty WHERE hour >= ? AND hour < ?", arrayOf(fromHour.toString(), toHour.toString())
        ).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }

    override fun hoursWithRows(fromHour: Long, toHour: Long): Set<Long> {
        if (fromHour >= toHour) return emptySet()
        return hoursWithRows(readableDatabase, fromHour, toHour)
    }

    private fun hoursWithRows(db: SQLiteDatabase, fromHour: Long, toHour: Long): Set<Long> {
        val hourMs = HourSummaryRow.HOUR_MS
        val hours = HashSet<Long>()
        db.rawQuery(
            "SELECT DISTINCT t / $hourMs FROM access WHERE t >= ? AND t < ? AND source != 'history' " +
                "UNION SELECT DISTINCT t / $hourMs FROM call WHERE t >= ? AND t < ?",
            arrayOf(fromHour.toString(), toHour.toString(), fromHour.toString(), toHour.toString())
        ).use { c -> while (c.moveToNext()) hours += c.getLong(0) * hourMs }
        return hours
    }

    override fun markHoursBuiltEmpty(hours: Collection<Long>): Set<Long> {
        if (hours.isEmpty()) return emptySet()
        val database = writableDatabase
        // Re-check inside the write transaction: a row written after the caller's emptiness query
        // must not be marked built with nothing in it. The transaction holds the write lock, so
        // a later writer either waits (and marks the hour dirty after this commit) or was seen here.
        val emptied = database.transaction {
            val nonEmpty = hoursWithRows(this, hours.minOrNull()!!, hours.maxOrNull()!! + HourSummaryRow.HOUR_MS)
            val empty = hours.filter { it !in nonEmpty }
            for (chunk in empty.chunked(200)) {
                if (chunk.isEmpty()) continue
                val marks = chunk.joinToString(",") { "(?)" }
                val args = chunk.map { it as Any }.toTypedArray()
                execSQL("INSERT OR IGNORE INTO hour_summary_built (hour) VALUES $marks", args)
                val placeholders = chunk.joinToString(",") { "?" }
                delete("hour_summary", "hour IN ($placeholders)", chunk.map { it.toString() }.toTypedArray())
                delete("hour_dirty", "hour IN ($placeholders)", chunk.map { it.toString() }.toTypedArray())
            }
            empty
        }
        hourSummaryCache.invalidateAll(emptied)
        return emptied.toSet()
    }

    override fun hourSummaryRows(fromHour: Long, toHour: Long): List<HourSummaryRow> =
        hourSummaryCache.rows(fromHour, toHour, ::readHourSummaryRows)

    private fun readHourSummaryRows(fromHour: Long, toHour: Long): List<HourSummaryRow> =
        readableDatabase.rawQuery(
            """SELECT hour, uid, pkg, category, accesses, denied, background, calls, last_t, events, denied_events
                FROM hour_summary WHERE hour >= ? AND hour < ? ORDER BY hour, uid, pkg, category""",
            arrayOf(fromHour.toString(), toHour.toString())
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    HourSummaryRow(
                        c.getLong(0), c.getInt(1), c.getString(2), c.getString(3), c.getInt(4), c.getInt(5),
                        c.getInt(6), c.getInt(7), c.getLong(8), HourSummaryRow.decodeEvents(c.getString(9)),
                        HourSummaryRow.decode(c.getString(10))
                    )
                )
            }
        }

    override fun replaceHourSummary(hour: Long, rows: List<HourSummaryRow>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            replaceHourSummary(db, hour, rows)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        hourSummaryCache.invalidate(hour)
    }

    override fun rebuildHourSummary(hour: Long, compute: () -> List<HourSummaryRow>): Boolean {
        val before = hourWriteSeq(readableDatabase, hour)
        // Classify outside the write transaction so a slow compute does not hold up writers and readers,
        // and a writer landing meanwhile can run freely and move the hour's write sequence.
        val rows = compute()
        val db = writableDatabase
        var applied = false
        db.beginTransaction()
        try {
            if (hourWriteSeq(db, hour) == before) {
                replaceHourSummary(db, hour, rows)
                applied = true
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        // On a lost race the hour stays dirty (and its cache was already dropped by the write's mark).
        hourSummaryCache.invalidate(hour)
        return applied
    }

    /**
     * Sequence of the last write that dirtied [hour], or 0 when the hour is already clean.
     *
     * The sequence is not monotonic across the row's life: a rebuild or a prune deletes the row, so
     * the next write starts at 1 again. An equal value before and after compute therefore proves
     * "nothing was written" only under the callers' premise: every rebuild of an hour runs through
     * one [ReportBuilder] and its hour rebuild lock, so no second rebuild can delete the row while
     * one computes, and a prune's cutoff (day-aligned, outside the kept window) does not cross an
     * hour being rebuilt. A second rebuild entry point or a backfill writing old hours would need
     * this to become a counter that never resets.
     */
    private fun hourWriteSeq(db: SQLiteDatabase, hour: Long): Long =
        db.rawQuery("SELECT seq FROM hour_dirty WHERE hour = ?", arrayOf(hour.toString())).use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        }

    private fun replaceHourSummary(db: SQLiteDatabase, hour: Long, rows: List<HourSummaryRow>) {
        db.delete("hour_summary", "hour = ?", arrayOf(hour.toString()))
        for (r in rows) {
            db.insertWithOnConflict("hour_summary", null, ContentValues().apply {
                put("hour", r.hour); put("uid", r.uid); put("pkg", r.pkg); put("category", r.category)
                put("accesses", r.accesses); put("denied", r.denied); put("background", r.background)
                put("calls", r.calls); put("last_t", r.lastT)
                put("events", HourSummaryRow.encodeEvents(r.events)); put("denied_events", HourSummaryRow.encode(r.deniedEvents))
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
        db.insertWithOnConflict("hour_summary_built", null, ContentValues().apply { put("hour", hour) },
            SQLiteDatabase.CONFLICT_REPLACE)
        db.delete("hour_dirty", "hour = ?", arrayOf(hour.toString()))
    }

    /**
     * Whether the user's rules hide a row. A uid the monitor could not resolve names no app, so no
     * rule about an app can hide what was recorded under it.
     */
    private fun hidesRow(uid: Int, pkg: String?): Boolean = uid >= 0 && exclusions.hides(uid, pkg)

    private fun hidesProcessRow(uid: Int, process: String?): Boolean = uid >= 0 && exclusions.hidesProcess(uid, process)

    private fun hidesProcessStart(uid: Int, process: String, component: String): Boolean =
        MonitoringExclusions.hostingPackage(component)?.let { hidesRow(uid, it) } ?: hidesProcessRow(uid, process)

    /**
     * The identities behind [recordedPackages], per user. Each of the tables they are read from
     * clears them when it is written, so a search never reads a row that is not there.
     */
    private val recordedIdentities = java.util.concurrent.ConcurrentHashMap<Int, List<Pair<String, Int>>>()

    private val databaseFile: File = context.getDatabasePath(DATABASE_NAME)
    @Volatile private var checkedForNewerDatabase = false

    internal companion object {
        const val TAG = "MingjiStore"
        const val DATABASE_NAME = "mingji.db"
        const val VERSION = 22
        const val KEY_KEPT_DATABASE = "kept_database_notice"
        const val KEY_HOUR_SUMMARY_VERSION = "hour_summary_version"
        const val ACCESS_COLUMNS = "t, end_t, op, uid, pkg, attr, count, state, screen, result, proxied, source"

        /**
         * Rows that started before a window's slack and still ran into it, found through the partial
         * index access_span. Arguments: reach, before, then uid when [uid] is not null.
         */
        internal fun spanningQuery(index: String, uid: Int?): String =
            "SELECT $ACCESS_COLUMNS FROM access $index WHERE end_t >= ? AND end_t > t AND t < ?" +
                (if (uid == null) "" else " AND uid = ?") +
                // Rows of an earlier import are left out.
                " AND source != 'history' ORDER BY t"

        internal fun spanningArgs(before: Long, reach: Long, uid: Int?): Array<String> =
            listOfNotNull(reach.toString(), before.toString(), uid?.toString()).toTypedArray()

        /** Held while checking for, setting aside and opening the database: two helpers must not race. */
        private val databaseOpenLock = Any()
        /** Companions moved with the main file; the main file itself goes last. */
        private val COMPANION_SUFFIXES = listOf("-wal", "-shm", "-journal", "")
        /** How much of a phone's output or refusal a management log row keeps. */
        const val MAX_ACTION_DETAIL = 4_000
    }
}

/**
 * The database on disk was written by a newer build than this one. Raised by [MingjiStore.onDowngrade]
 * so the helper never rebuilds the tables in place (which would drop the record and the audit).
 */
internal class NewerDatabaseException(val oldVersion: Int, val newVersion: Int) :
    IllegalStateException("database at version $oldVersion, this build reads $newVersion")

/**
 * The local record cannot be opened without changing a database written by a newer build this one
 * does not understand, and that file could not be set aside either. Initialization stopped; the
 * file was left as it was.
 */
class DatabaseUnavailableException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/** A hosting component can identify a package even when it runs in a shared or custom process. */
private fun processStartKey(uid: Int, process: String, component: String): AppKey =
    AppKey(uid, MonitoringExclusions.hostingPackage(component) ?: process.substringBefore(':'))

/** What the search's lower() does: it folds the ASCII letters and leaves every other character as it is. */
private fun String.asciiLower(): String = buildString(length) {
    for (c in this@asciiLower) append(if (c in 'A'..'Z') c + 32 else c)
}

/**
 * A [MingjiStore.MonitorEvent] state: the spool is not the one the cursor was read from, so nothing
 * before the read can be told from what the record already holds.
 */
internal const val EPOCH_CHANGED = "epoch"


private fun Cursor.readOpCount() = MingjiStore.OpCount(
    getLong(0), getLong(1), getInt(2), getString(3), getString(4), getLong(5),
    getLong(6), getLong(7), getLong(8), getLong(9)
)

/** A cached count can fill a gap in the refresh when it does not overlap any newly readable slot. */
internal fun keepCachedOpCount(
    row: MingjiStore.OpCount, policy: MonitoringExclusions, since: Long, slots: List<LongRange>
): Boolean {
    if (policy.hides(row.uid, row.pkg)) return true
    if (row.to <= since) return false
    val end = maxOf(row.from, row.to - 1)
    var blocked = false
    for (slot in slots) {
        if (slot.last < row.from || slot.first > end) continue
        // The system reports one total per slot, so a partial overlap cannot be split reliably.
        if (!policy.blocks(row.uid, row.pkg, slot.first, slot.last)) return false
        blocked = true
    }
    return blocked
}
