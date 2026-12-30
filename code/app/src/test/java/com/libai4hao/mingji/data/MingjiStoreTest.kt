// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.MonitoringExclusions
import kotlinx.coroutines.flow.MutableStateFlow
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The record kept on the phone: what one row stands for, what is read back, and what a downgrade or
 * an exclusion takes away. The database itself comes from Robolectric, not from a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MingjiStoreTest {
    private val policy = MutableStateFlow(MonitoringExclusions())
    private lateinit var store: MingjiStore

    @Before fun open() {
        store = MingjiStore(RuntimeEnvironment.getApplication(), policy)
    }

    @After fun close() = store.close()

    @Test fun openLogsTheJournalModeThePlatformChose() {
        store.writableDatabase
        val messages = org.robolectric.shadows.ShadowLog.getLogsForTag(MingjiStore.TAG).map { it.msg }
        assertTrue("expected a journal-mode log, got $messages", messages.any { it.startsWith("database journal mode: ") })
    }

    @Test fun databaseOpensInWalMode() {
        val db = store.writableDatabase
        val mode = db.rawQuery("PRAGMA journal_mode", null).use { if (it.moveToFirst()) it.getString(0).lowercase() else "" }
        assertEquals("wal", mode)
    }

    @Test fun duplicateRowsOfOneAccessAreKeptOnce() {
        val db = store.writableDatabase
        assertTrue(store.insertAccess(db, access()))
        // The same time, operation, caller, package, tag and source: one access seen twice.
        assertFalse(store.insertAccess(db, access()))
        assertEquals(1, store.accesses(NOW - MINUTE, NOW + MINUTE).size)
    }

    @Test fun importedHistoryIsLeftOutOfReports() {
        assertTrue(store.insertAccess(store.writableDatabase, access(source = "history")))
        assertTrue(store.accesses(NOW - MINUTE, NOW + MINUTE).isEmpty())
    }

    @Test fun anExcludedAppIsNotReadBack() {
        store.insertAccess(store.writableDatabase, access())
        policy.value = MonitoringExclusions(listOf(MonitoringExclusions.Rule(PKG, UID, 0)))
        assertTrue(store.accesses(NOW - MINUTE, NOW + MINUTE).isEmpty())
    }

    @Test fun aRowWhoseUidIsUnknownIsNotHiddenByARule() {
        val db = store.writableDatabase
        store.insertAccess(db, access(uid = -1, pkg = null))
        store.insertCall(db, MingjiStore.Call(NOW, NOW, -1, 1, null, "iface", "method", 1, "top", true))
        store.insertConnection(db, MingjiStore.Connection(NOW, NOW, -1, "tcp", "1.2.3.4", 443, 1, "top", true))
        store.insertProcess(db, MingjiStore.ProcessStart(NOW, 1, -1, "?", "provider", ""))
        policy.value = MonitoringExclusions(listOf(MonitoringExclusions.Rule(PKG, UID, 0)))
        // A uid the monitor could not resolve names no app, so no rule about an app can hide its rows.
        assertEquals(1, store.accesses(NOW - MINUTE, NOW + MINUTE).size)
        assertEquals(1, store.calls(NOW - MINUTE, NOW + MINUTE).size)
        assertEquals(1, store.connections(NOW - MINUTE, NOW + MINUTE).size)
        assertEquals(1, store.processStarts(NOW - MINUTE, NOW + MINUTE).size)
    }

    @Test fun closingASessionEndsTheNewestOpenRow() {
        val db = store.writableDatabase
        assertTrue(store.insertAccess(db, access(source = "active")))
        store.closeSession(db, OP, UID, PKG, null, NOW + 400)
        assertEquals(NOW + 400, store.accesses(NOW - MINUTE, NOW + MINUTE).single().end)
    }

    @Test fun aDowngradeRefusesToRebuildInPlaceAndKeepsTheRecordAndAudit() {
        val db = store.writableDatabase
        store.insertAccess(db, access())
        store.insertUserAction(MingjiStore.UserAction(NOW, UID, PKG, "disable"))
        // The helper reaches its own downgrade path (the upfront check is skipped, as when it could
        // not read the version): it must not drop the tables.
        try {
            store.onDowngrade(db, MingjiStore.VERSION + 1, MingjiStore.VERSION)
            fail("a downgrade must be refused, not rebuilt in place")
        } catch (expected: NewerDatabaseException) {
            assertEquals(MingjiStore.VERSION, db.version)
        }
        assertEquals(1, store.accesses(NOW - MINUTE, NOW + MINUTE).size)
        assertEquals(1, store.managementLog(0, NOW + 1).size)
        assertTrue(store.insertAccess(db, access(NOW + 1)))
        store.close()

        // The same refusal reached through the helper: the newer file is set aside intact and a
        // fresh database is opened in its place.
        val file = RuntimeEnvironment.getApplication().getDatabasePath("mingji.db")
        val newer = MingjiStore.VERSION + 1
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.version = newer }
        val reopened = MingjiStore(RuntimeEnvironment.getApplication(), policy)
        try {
            reopened.pretendNewerDatabaseWasChecked()
            assertTrue(reopened.accesses(NOW - MINUTE, NOW + MINUTE).isEmpty())
            assertTrue(reopened.managementLog(0, NOW + 1).isEmpty())
            assertTrue(reopened.insertAccess(reopened.writableDatabase, access(NOW + 2)))
            val kept = File(file.parentFile, "mingji.db.kept-v$newer")
            assertTrue(kept.exists())
            assertFalse(File(file.parentFile, "mingji.db.move").exists())
            SQLiteDatabase.openDatabase(kept.path, null, SQLiteDatabase.OPEN_READONLY).use { old ->
                assertEquals(newer, old.version)
                old.rawQuery("SELECT COUNT(*) FROM access", null).use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals(2, c.getInt(0))
                }
                old.rawQuery("SELECT action FROM user_action", null).use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("disable", c.getString(0))
                }
            }
        } finally {
            reopened.close()
        }
    }

    @Test fun anInterruptedMoveOfANewerDatabaseIsFinishedOnTheNextOpen() {
        val db = store.writableDatabase
        store.insertAccess(db, access())
        store.close()
        val file = RuntimeEnvironment.getApplication().getDatabasePath("mingji.db")
        val newer = MingjiStore.VERSION + 1
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.version = newer }
        // The previous process stopped after journaling the move and before moving any file.
        File(file.parentFile, "mingji.db.move").writeText("mingji.db.kept-v$newer")
        val reopened = MingjiStore(RuntimeEnvironment.getApplication(), policy)
        try {
            assertTrue(reopened.accesses(NOW - MINUTE, NOW + MINUTE).isEmpty())
            assertFalse(File(file.parentFile, "mingji.db.move").exists())
            val kept = File(file.parentFile, "mingji.db.kept-v$newer")
            assertTrue(kept.exists())
            assertEquals("mingji.db.kept-v$newer", reopened.keptDatabaseNotice())
            SQLiteDatabase.openDatabase(kept.path, null, SQLiteDatabase.OPEN_READONLY).use { old ->
                assertEquals(newer, old.version)
                old.rawQuery("SELECT COUNT(*) FROM access", null).use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals(1, c.getInt(0))
                }
            }
            // The live path holds a fresh, writable database.
            assertTrue(reopened.insertAccess(reopened.writableDatabase, access(NOW + 1)))
        } finally {
            reopened.close()
        }
    }

    @Test fun anUnreadableMoveJournalStopsInitializationAndLeavesTheRecordAlone() {
        val db = store.writableDatabase
        store.insertAccess(db, access())
        store.close()
        val file = RuntimeEnvironment.getApplication().getDatabasePath("mingji.db")
        File(file.parentFile, "mingji.db.move").writeText("../not-a-kept-name")
        val reopened = MingjiStore(RuntimeEnvironment.getApplication(), policy)
        try {
            try {
                reopened.writableDatabase
                fail("initialization must stop when the pending move cannot be read")
            } catch (expected: DatabaseUnavailableException) {
                // Reported to the caller; nothing was moved or dropped.
            }
            assertTrue(File(file.parentFile, "mingji.db.move").exists())
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { live ->
                assertEquals(MingjiStore.VERSION, live.version)
                live.rawQuery("SELECT COUNT(*) FROM access", null).use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals(1, c.getInt(0))
                }
            }
        } finally {
            reopened.close()
        }
    }

    @Test fun aDatabaseFromANewerBuildIsKeptAsideInsteadOfDropped() {
        val db = store.writableDatabase
        store.insertAccess(db, access())
        store.insertUserAction(MingjiStore.UserAction(NOW, UID, PKG, "disable"))
        store.close()
        val file = RuntimeEnvironment.getApplication().getDatabasePath("mingji.db")
        val newer = MingjiStore.VERSION + 1
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.version = newer }
        val reopened = MingjiStore(RuntimeEnvironment.getApplication(), policy)
        try {
            assertTrue(reopened.accesses(NOW - MINUTE, NOW + MINUTE).isEmpty())
            assertTrue(reopened.managementLog(0, NOW + 1).isEmpty())
            assertTrue(reopened.insertAccess(reopened.writableDatabase, access(NOW + 1)))
            val kept = File(file.parentFile, "mingji.db.kept-v$newer")
            assertTrue(kept.exists())
            // Told once that the old record is still on the phone, then dismissed for good.
            assertEquals("mingji.db.kept-v$newer", reopened.keptDatabaseNotice())
            reopened.dismissKeptDatabaseNotice()
            assertTrue(reopened.keptDatabaseNotice() == null)
            SQLiteDatabase.openDatabase(kept.path, null, SQLiteDatabase.OPEN_READONLY).use { old ->
                assertEquals(newer, old.version)
                old.rawQuery("SELECT action FROM user_action", null).use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("disable", c.getString(0))
                }
                old.rawQuery("SELECT COUNT(*) FROM access", null).use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals(1, c.getInt(0))
                }
            }
        } finally {
            reopened.close()
        }
    }

    @Test fun aKeptDatabaseNameThatAlreadyExistsIsNotOverwritten() {
        val file = RuntimeEnvironment.getApplication().getDatabasePath("mingji.db")
        val newer = MingjiStore.VERSION + 1
        file.parentFile?.mkdirs()
        store.close()
        File(file.parentFile, "mingji.db.kept-v$newer").writeText("earlier")
        val reopened = MingjiStore(RuntimeEnvironment.getApplication(), policy)
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { it.version = newer }
            // Opening the helper renames the newer file next to the one already kept.
            reopened.writableDatabase
            assertEquals("earlier", File(file.parentFile, "mingji.db.kept-v$newer").readText())
            assertTrue(File(file.parentFile, "mingji.db.kept-v$newer.2").exists())
        } finally {
            reopened.close()
        }
    }

    @Test fun actionsAndEventsReadBackTogetherInTimeOrder() {
        store.insertUserAction(MingjiStore.UserAction(NOW, UID, PKG, "disable"))
        store.insertPackageEvent(NOW + 100, UID, PKG, MingjiStore.PackageEvent.LAPSED)
        store.insertUserAction(MingjiStore.UserAction(NOW + 200, UID, PKG, "enable"))
        store.insertUserAction(MingjiStore.UserAction(NOW + 300, OTHER_UID, OTHER_PKG, "remove"))
        assertEquals(
            listOf("disable", "lapsed", "enable", "remove"),
            store.userActions(0, NOW + 1_000).map { it.action }
        )
        assertEquals(3, store.userActions(0, NOW + 1_000, PKG).size)
    }

    @Test fun aFailedUserActionWriteRaisesInsteadOfBeingSilentlyDropped() {
        val db = store.writableDatabase
        db.execSQL("CREATE UNIQUE INDEX user_action_one_per_t ON user_action (t)")
        store.insertUserAction(MingjiStore.UserAction(NOW, UID, PKG, "disable"))
        try {
            store.insertUserAction(MingjiStore.UserAction(NOW, UID, PKG, "enable"))
            fail("a failed user action insert must raise")
        } catch (expected: SQLiteConstraintException) {
            assertEquals(1, store.managementLog(0, NOW + 10).size)
        }
    }

    @Test fun aFailedPackageEventWriteRaisesInsteadOfBeingSilentlyDropped() {
        val db = store.writableDatabase
        db.execSQL("CREATE UNIQUE INDEX package_event_one_per_t ON package_event (t)")
        store.insertPackageEvent(NOW, UID, PKG, MingjiStore.PackageEvent.LAPSED)
        try {
            store.insertPackageEvent(NOW, UID, PKG, MingjiStore.PackageEvent.REFROZEN)
            fail("a failed package event insert must raise")
        } catch (expected: SQLiteConstraintException) {
            assertEquals(1, store.userActions(0, NOW + 10).size)
        }
    }

    @Test fun managementLogKeepsEveryAttemptWhileActionsOnlyListWhatTookEffect() {
        store.insertUserAction(MingjiStore.UserAction(NOW, UID, PKG, "remove",
            ok = true, result = "DONE", identity = "shell", scope = "user", detail = "Success",
            requested = "removeSystem", keepData = false, resetUpdates = true))
        store.insertUserAction(MingjiStore.UserAction(NOW + 1, UID, PKG, "removeSystem",
            ok = false, result = "VENDOR_BLOCKED", identity = "shell", scope = "phone",
            detail = "OplusForbidUninstallAppManager: Cannot uninstall customize protect app $PKG",
            requested = "removeSystem", keepData = false, resetUpdates = true))
        store.insertUserAction(MingjiStore.UserAction(NOW + 2, UID, PKG, "uninstall",
            ok = false, result = "NO_MONITOR", identity = null, scope = "user", detail = null,
            requested = "uninstall", keepData = true, resetUpdates = false))
        assertEquals(listOf("remove"), store.userActions(0, NOW + 10).map { it.action })
        val log = store.managementLog(0, NOW + 10)
        assertEquals(listOf("remove", "removeSystem", "uninstall"), log.map { it.action })
        assertEquals(listOf("removeSystem", "removeSystem", "uninstall"), log.map { it.requested })
        assertEquals(listOf(true, false, false), log.map { it.ok })
        assertEquals("VENDOR_BLOCKED", log[1].result)
        assertEquals("shell", log[1].identity)
        assertEquals("phone", log[1].scope)
        assertTrue(log[1].detail!!.startsWith("OplusForbidUninstallAppManager"))
        assertEquals(false, log[0].keepData)
        assertEquals(true, log[0].resetUpdates)
        assertEquals(null, log[2].identity)
        assertEquals(3, store.managementLog(0, NOW + 10, pkg = PKG, uid = UID).size)
        assertEquals(listOf("remove"), store.userActions(0, NOW + 10, PKG).map { it.action })
    }

    @Test fun managementLogPagesNewestFirstWithoutGaps() {
        for (i in 0 until 5) store.insertUserAction(MingjiStore.UserAction(NOW + i, UID, PKG, "a$i"))
        val first = store.managementLogPage(2, 0)
        val second = store.managementLogPage(2, 2)
        val last = store.managementLogPage(2, 4)
        assertEquals(listOf("a4", "a3"), first.map { it.action })
        assertEquals(listOf("a2", "a1"), second.map { it.action })
        assertEquals(listOf("a0"), last.map { it.action })
        assertTrue(store.managementLogPage(2, 6).isEmpty())
        assertEquals(
            store.managementLog(0, NOW + 10).map { it.action }.reversed(),
            (first + second + last).map { it.action }
        )
    }

    @Test fun anOlderActionWithoutAuditFieldsStillReadsAsTakenEffect() {
        store.insertUserAction(MingjiStore.UserAction(NOW, UID, PKG, "disable"))
        val row = store.managementLog(0, NOW + 1).single()
        assertTrue(row.ok)
        assertEquals(null, row.result)
        assertEquals(null, row.identity)
        assertEquals(null, row.scope)
        assertEquals(null, row.detail)
        assertEquals(null, row.requested)
        assertEquals(null, row.keepData)
        assertEquals(null, row.resetUpdates)
        assertEquals(listOf("disable"), store.userActions(0, NOW + 1).map { it.action })
    }

    @Test fun anAutomaticRefreezeStaysOutOfTheTimelineAndInTheAudit() {
        store.insertUserAction(MingjiStore.UserAction(NOW, UID, PKG, "enable"))
        store.insertUserAction(MingjiStore.UserAction(NOW + 100, UID, PKG, "disable",
            ok = true, result = "DISABLED", identity = "shell", scope = "user", detail = "Success",
            requested = "disable", keepData = false, resetUpdates = false, auto = true))
        store.insertUserAction(MingjiStore.UserAction(NOW + 200, UID, PKG, "disable",
            ok = false, result = "NOT_APPLIED", identity = "shell", auto = true))
        // The timeline only shows what the user asked for.
        assertEquals(listOf("enable"), store.userActions(0, NOW + 1_000).map { it.action })
        // The audit keeps every attempt, and says which ones the app made on its own.
        val log = store.managementLog(0, NOW + 1_000)
        assertEquals(listOf(false, true, true), log.map { it.auto })
        assertEquals(listOf("enable", "disable", "disable"), log.map { it.action })
        assertEquals(listOf(null, "DISABLED", "NOT_APPLIED"), log.map { it.result })
        assertEquals("Success", log[1].detail)
        assertTrue(log[1].ok)
        assertFalse(log[2].ok)
        // Paged reads carry the same flag.
        assertEquals(listOf(false, true, true), store.managementLogPage(10, 0).map { it.auto }.reversed())
    }

    @Test fun theNewestUnconfirmedUnfreezeIsFoundPerPackage() {
        assertNull(store.latestUnconfirmedUnfreeze(PKG))
        store.insertUserAction(MingjiStore.UserAction(NOW, UID, PKG, "disable", result = "DISABLED"))
        store.insertUserAction(MingjiStore.UserAction(NOW + 10, UID, PKG, "enable",
            ok = false, result = "UNVERIFIED", auto = false))
        store.insertUserAction(MingjiStore.UserAction(NOW + 20, UID, PKG, "enable",
            ok = false, result = "NOT_APPLIED"))
        // A later confirmed result — the user froze it again — does not hide the uncertain attempt.
        store.insertUserAction(MingjiStore.UserAction(NOW + 30, UID, PKG, "disable", result = "DISABLED"))
        store.insertUserAction(MingjiStore.UserAction(NOW + 40, OTHER_UID, OTHER_PKG, "enable",
            ok = false, result = "UNVERIFIED"))
        assertEquals(NOW + 10, store.latestUnconfirmedUnfreeze(PKG))
        assertEquals(NOW + 40, store.latestUnconfirmedUnfreeze(OTHER_PKG))
        assertEquals(null, store.latestUnconfirmedUnfreeze("com.example.other"))
    }

    @Test fun recordsOlderThanTheWindowArePruned() {
        val db = store.writableDatabase
        store.insertAccess(db, access(NOW - 40 * DAY))
        store.insertAccess(db, access(NOW))
        store.prune(NOW - 30 * DAY)
        assertEquals(listOf(NOW), store.accesses(0, NOW + MINUTE).map { it.t })
    }

    @Test fun pruningKeepsWhatTheUserDidToApps() {
        store.insertUserAction(MingjiStore.UserAction(NOW - 40 * DAY, UID, PKG, "disable"))
        store.insertUserAction(MingjiStore.UserAction(NOW, UID, PKG, "enable"))
        store.prune(NOW - 30 * DAY)
        assertEquals(listOf("disable", "enable"), store.userActions(0, NOW + 1).map { it.action })
    }

    @Test fun pruningDropsSessionsThatEndedBeforeTheWindowButNotTheOpenOne() {
        val old = store.startSession(NOW - 40 * DAY)
        store.endSession(old, NOW - 40 * DAY + MINUTE)
        store.startSession(NOW)
        store.prune(NOW - 30 * DAY)
        assertEquals(listOf(NOW), store.sessions().map { it.start })
    }

    @Test fun aSlotTheAllowlistHidesSurvivesTheNextRefresh() {
        assertTrue(store.replaceOpCounts(listOf(count(PKG), count(OTHER_PKG)), since = 0, slots = emptyList()))
        policy.value = MonitoringExclusions(listOf(MonitoringExclusions.Rule(PKG, UID, 0)))
        // The next refresh cannot read the hidden package again, so its cached slot has to stay;
        // the other package's slot is replaced by what the refresh read, which is nothing.
        assertTrue(store.replaceOpCounts(emptyList(), since = NOW + 1, slots = emptyList()))
        assertEquals(listOf(PKG), storedOpPackages())
    }

    @Test fun aRefreshThatChangesNothingSaysSo() {
        policy.value = MonitoringExclusions(listOf(MonitoringExclusions.Rule(PKG, UID, 0)))
        assertTrue(store.replaceOpCounts(listOf(count(PKG)), since = 0, slots = emptyList()))
        // The one hidden slot stays as it was, so nothing on screen has to be redrawn.
        assertFalse(store.replaceOpCounts(emptyList(), since = NOW + 1, slots = emptyList()))
        assertEquals(listOf(PKG), storedOpPackages())
    }

    @Test fun aLookupIsWrittenAndReadBack() {
        store.insertLookups(listOf(lookup()))
        val row = store.lookups(NOW - MINUTE, NOW + MINUTE).single()
        assertEquals("example.com", row.domain)
        assertEquals(UID, row.uid)
        assertEquals(2, row.count)
        assertEquals(0, row.rcode)
        assertEquals(listOf("93.184.216.34", "2606:2800::1"), row.answers)
    }

    @Test fun aLookupOfAnExcludedAppIsNotWritten() {
        policy.value = MonitoringExclusions(listOf(MonitoringExclusions.Rule(PKG, UID, 0)))
        store.insertLookups(listOf(lookup()))
        assertTrue(store.lookups(0).isEmpty())
    }

    @Test fun lookupsOfOneAppCanBeReadBackOnTheirOwn() {
        store.insertLookups(listOf(lookup(), lookup(uid = OTHER_UID, domain = "example.net")))
        assertEquals(listOf("example.net"), store.lookups(0, uid = OTHER_UID).map { it.domain })
    }

    private fun lookup(t: Long = NOW, uid: Int = UID, domain: String = "example.com") = MingjiStore.Lookup(
        t = t, end = t + 500, uid = uid, domain = domain, type = 1,
        answers = listOf("93.184.216.34", "2606:2800::1"), rcode = 0, count = 2
    )

    @Test fun lookupsAreReadIncrementallyByRowidAndOnlyPositiveAnswers() {
        store.insertLookups(listOf(
            lookup(t = NOW, domain = "a.example"),
            MingjiStore.Lookup(NOW + 10, NOW + 20, UID, "missing.example", 1, listOf("93.184.216.34"), 3, 1),
            lookup(t = NOW + 30, domain = "b.example")
        ))
        val seen = ArrayList<String>()
        val first = store.forEachLookupAfter(0, 0) { seen += it.domain }
        assertEquals(listOf("a.example", "b.example"), seen)
        // Nothing above the cursor: the cursor stays where it is.
        assertEquals(first, store.forEachLookupAfter(first, 0) { seen += it.domain })
        assertEquals(listOf("a.example", "b.example"), seen)

        // A trailing negative answer moves the cursor past itself without naming anything, so it is
        // not scanned again by every later incremental read.
        store.insertLookups(listOf(MingjiStore.Lookup(NOW + 50, NOW + 60, UID, "nx.example", 1,
            listOf("93.184.216.34"), 3, 1)))
        val afterNegative = store.forEachLookupAfter(first, 0) { seen += it.domain }
        assertTrue(afterNegative > first)
        assertEquals(listOf("a.example", "b.example"), seen)
        assertEquals(afterNegative, store.forEachLookupAfter(afterNegative, 0) { seen += it.domain })
        assertEquals(listOf("a.example", "b.example"), seen)

        // A later append is returned by the next read; the time bound only drops earlier rows.
        store.insertLookups(listOf(lookup(t = NOW + 40, domain = "c.example")))
        val appended = ArrayList<String>()
        assertTrue(store.forEachLookupAfter(first, 0) { appended += it.domain } > first)
        assertEquals(listOf("c.example"), appended)
        assertEquals(listOf("b.example", "c.example"),
            buildList { store.forEachLookupAfter(0, NOW + 25) { add(it.domain) } })
    }

    @Test fun pruningMovesOnlyTheRevisionsOfTablesItRemovedRowsFrom() {
        val db = store.writableDatabase
        val later = NOW + 10 * DAY
        store.insertLookups(listOf(lookup(t = NOW, domain = "old.example"), lookup(t = later, domain = "kept.example")))
        store.insertAccess(db, access(t = later))
        store.insertConnection(db, MingjiStore.Connection(later, later, UID, "tcp", "93.184.216.34", 443, 1, "fg", true))
        val data = store.dataRevision()
        val connections = store.connectionsRevision()
        val dns = store.dnsRevision()

        // Nothing lies before the epoch: no deletion, no revision moves.
        store.prune(0)
        assertEquals(data, store.dataRevision())
        assertEquals(connections, store.connectionsRevision())
        assertEquals(dns, store.dnsRevision())

        // Only the lookup at NOW lies before this cutoff: its table's revision moves with the data one.
        store.prune(NOW + MINUTE)
        assertEquals(data + 1, store.dataRevision())
        assertEquals(connections, store.connectionsRevision())
        assertEquals(dns + 1, store.dnsRevision())
        assertEquals(listOf("kept.example"), store.lookups(0).map { it.domain })

        // Dropping the remaining rows moves each table's revision once more.
        store.prune(later + MINUTE)
        assertEquals(data + 2, store.dataRevision())
        assertEquals(connections + 1, store.connectionsRevision())
        assertEquals(dns + 2, store.dnsRevision())
    }

    @Test fun pruningOnlyHourSummaryRowsStillMovesTheDataRevision() {
        val db = store.writableDatabase
        val hour = HourSummaryRow.hourOf(NOW)
        db.execSQL(
            "INSERT INTO hour_summary (hour, uid, pkg, category, accesses, denied, background, calls, last_t, events, denied_events) " +
                "VALUES (?, ?, '', '', 0, 0, 0, 0, 0, '', '')",
            arrayOf(hour.toString(), UID.toString())
        )
        val data = store.dataRevision()
        val connections = store.connectionsRevision()
        val dns = store.dnsRevision()
        // No raw row, marker or session lies before the cutoff: only the cached summary row is dropped.
        store.prune(hour + HourSummaryRow.HOUR_MS)
        assertEquals(data + 1, store.dataRevision())
        assertEquals(connections, store.connectionsRevision())
        assertEquals(dns, store.dnsRevision())
        assertEquals(0, db.rawQuery("SELECT COUNT(*) FROM hour_summary", null).use { if (it.moveToFirst()) it.getInt(0) else -1 })
    }

    @Test fun dailyTotalsAddAllowedDeniedAndBackgroundPerLocalDay() {
        val rules = AccessRules(listOf(AccessRules.Category("contacts", listOf(OP), emptyList(), emptyList())))
        val other = MingjiStore(RuntimeEnvironment.getApplication(), policy, rules)
        try {
            val db = other.writableDatabase
            assertTrue(other.insertAccess(db, access(t = NOW)))
            assertTrue(other.insertAccess(db, access(t = NOW + 1_000).copy(count = 2, state = "bg", screen = false)))
            assertTrue(other.insertAccess(db, access(t = NOW + 2_000).copy(count = 4, result = 1)))
            // The same access seen twice is stored once and counted once.
            assertFalse(other.insertAccess(db, access(t = NOW + 2_000).copy(count = 4, result = 1)))
            val later = NOW + 26 * 3_600_000L
            assertTrue(other.insertAccess(db, access(t = later).copy(count = 1)))
            val day1 = DailyAgg.dayOf(NOW)
            val day2 = DailyAgg.dayOf(later)
            val rows = other.dailyCounts(day1, day2)
            assertEquals(listOf(day1, day2), rows.map { it.day })
            assertEquals(3L, rows[0].count)
            assertEquals(4L, rows[0].denied)
            assertEquals(2L, rows[0].background)
            assertEquals(1L, rows[1].count)
            assertEquals(0L, rows[1].denied)
            assertEquals(0L, rows[1].background)
            policy.value = MonitoringExclusions(listOf(MonitoringExclusions.Rule(PKG, UID, 0)))
            assertTrue(other.dailyCounts(day1, day2).isEmpty())
            policy.value = MonitoringExclusions()
            // The 30-day detail prune leaves the daily totals; their own prune keeps only the requested days.
            other.prune(later + 1)
            assertEquals(2, other.dailyCounts(day1, day2).size)
            other.pruneDaily(day2)
            assertEquals(listOf(day2), other.dailyCounts(day1, day2).map { it.day })
        } finally {
            other.close()
        }
    }

    @Test fun dailyTotalsAreBackfilledWhenTheTableIsAdded() {
        val rules = AccessRules(listOf(AccessRules.Category("contacts", listOf(OP), emptyList(), emptyList())))
        val other = MingjiStore(RuntimeEnvironment.getApplication(), policy, rules)
        try {
            val db = other.writableDatabase
            assertTrue(other.insertAccess(db, access(t = NOW)))
            assertTrue(other.insertAccess(db, access(t = NOW + 1_000).copy(count = 2, result = 1)))
            db.execSQL("DROP TABLE daily_agg")
            other.onUpgrade(db, 15, 16)
            val row = other.dailyCounts(DailyAgg.dayOf(NOW), DailyAgg.dayOf(NOW)).single()
            assertEquals(1L, row.count)
            assertEquals(2L, row.denied)
        } finally {
            other.close()
        }
    }

    @Test fun systemHistoryRowsCountApartFromWhatMonitoringSaw() {
        val rules = AccessRules(listOf(AccessRules.Category("contacts", listOf(OP), emptyList(), emptyList())))
        val other = MingjiStore(RuntimeEnvironment.getApplication(), policy, rules)
        try {
            val db = other.writableDatabase
            // One access the monitor saw in the background and the system's own history reported again.
            assertTrue(other.insertAccess(db, access(t = NOW).copy(state = "bg", screen = false)))
            assertTrue(other.insertAccess(db, access(t = NOW + 500, source = "system")))
            // An access only the system's history holds, from a time monitoring did not cover.
            assertTrue(other.insertAccess(db, access(t = NOW + 1_000, source = "system").copy(count = 3, state = "bg", screen = null)))
            val row = other.dailyCounts(DailyAgg.dayOf(NOW), DailyAgg.dayOf(NOW)).single()
            assertEquals(5L, row.count)
            assertEquals(4L, row.background)
            assertEquals(4L, row.systemCount)
            assertEquals(3L, row.systemBackground)
            assertEquals(1L, row.monitoredCount)
            assertEquals(1L, row.monitoredBackground)
            val total = DailyAgg.summarize(listOf(row)).single()
            assertEquals(5L, total.count)
            assertEquals(4L, total.systemCount)
            assertEquals(1L, total.monitoredCount)
        } finally {
            other.close()
        }
    }

    @Test fun aV16TotalsTableGetsTheSystemColumnsBackfilled() {
        val rules = AccessRules(listOf(AccessRules.Category("contacts", listOf(OP), emptyList(), emptyList())))
        val other = MingjiStore(RuntimeEnvironment.getApplication(), policy, rules)
        try {
            val db = other.writableDatabase
            assertTrue(other.insertAccess(db, access(t = NOW)))
            assertTrue(other.insertAccess(db, access(t = NOW + 1_000, source = "system").copy(state = "bg", screen = null)))
            val day = DailyAgg.dayOf(NOW)
            // The v16 table held both kinds of row in one count, and there was no coverage table.
            db.execSQL("DROP TABLE daily_agg")
            db.execSQL("DROP TABLE day_coverage")
            db.execSQL(
                "CREATE TABLE daily_agg (day TEXT NOT NULL, uid INTEGER NOT NULL, pkg TEXT NOT NULL, category TEXT NOT NULL, " +
                    "count INTEGER NOT NULL, denied INTEGER NOT NULL, background INTEGER NOT NULL, last_t INTEGER NOT NULL, " +
                    "PRIMARY KEY (day, uid, pkg, category))"
            )
            db.execSQL("INSERT INTO daily_agg VALUES (?, ?, ?, ?, 2, 0, 1, ?)", arrayOf<Any>(day, UID, PKG, "contacts", NOW + 1_000))
            other.onUpgrade(db, 16, 17)
            val row = other.dailyCounts(day, day).single()
            assertEquals(2L, row.count)
            assertEquals(1L, row.systemCount)
            assertEquals(1L, row.systemBackground)
            assertEquals(1L, row.monitoredCount)
            assertEquals(1L, row.background)
            assertTrue(other.dayCoverage(day, day).isEmpty())
            // Writing keeps working on the upgraded table.
            assertTrue(other.insertAccess(db, access(t = NOW + 2_000)))
            assertEquals(3L, other.dailyCounts(day, day).single().count)
            assertEquals(2L, other.dailyCounts(day, day).single().monitoredCount)
        } finally {
            other.close()
        }
    }

    @Test fun aV17RecordGetsGapStretchesAndCoverageLengthKeepingItsRows() {
        val other = MingjiStore(RuntimeEnvironment.getApplication(), policy)
        try {
            val db = other.writableDatabase
            val day = DailyAgg.dayOf(NOW)
            // Put both tables back to their v17 shape: no until_t on a monitor note, no calls_gap_ms on a day.
            db.execSQL("DROP TABLE monitor_event")
            db.execSQL("CREATE TABLE monitor_event (t INTEGER NOT NULL, state TEXT NOT NULL, reason TEXT, UNIQUE (t, state))")
            db.execSQL("INSERT INTO monitor_event VALUES (?, 'trace', 'trace start')", arrayOf<Any>(NOW))
            db.execSQL("DROP TABLE day_coverage")
            db.execSQL(
                "CREATE TABLE day_coverage (day TEXT NOT NULL PRIMARY KEY, covered_ms INTEGER NOT NULL, calls_ms INTEGER NOT NULL, " +
                    "bytes_ms INTEGER NOT NULL, trace_gaps INTEGER NOT NULL, proc_gaps INTEGER NOT NULL, lost_events INTEGER NOT NULL, " +
                    "computed_at INTEGER NOT NULL)"
            )
            db.execSQL("INSERT INTO day_coverage VALUES (?, 3600000, 1200000, 600000, 1, 2, 3, ?)", arrayOf<Any>(day, NOW))

            other.onUpgrade(db, 17, 20)

            // The old note reads back as a break without a stretch; the old day as no broken time.
            assertEquals(MingjiStore.MonitorEvent(NOW, "trace", "trace start", null), other.monitorEvents(NOW - 1, NOW + 1).single())
            assertEquals(DayCoverage.Row(day, 3_600_000, 1_200_000, 600_000, 0, 1, 2, 3, NOW, ruleVersion = 1), other.dayCoverage(day, day).single())
            // Writing keeps working with both new columns.
            assertTrue(other.insertMonitorEvent(db, MingjiStore.MonitorEvent(NOW + 10, "trace", "trace read", NOW + 90)) != -1L)
            assertEquals(NOW + 90, other.monitorEvents(NOW + 10, NOW + 10).single().until)
            assertEquals(NOW + 90, other.lastMonitorEvent("trace", NOW + 10)?.until)
            assertEquals(listOf(NOW + 90), buildList { other.forEachMonitorEvent(NOW + 10, NOW + 10) { add(it.until) } })
            other.saveDayCoverage(listOf(DayCoverage.Row(day, 3_600_000, 1_200_000, 600_000, 250_000, 1, 2, 3, NOW + 100)),
                frozenThrough = "")
            assertEquals(250_000L, other.dayCoverage(day, day).single().callsGapMs)
            assertEquals(DayCoverage.RULE_VERSION, other.dayCoverage(day, day).single().ruleVersion)
        } finally {
            other.close()
        }
    }

    @Test fun aFreshOrOlderRecordBackfillsTheSystemPartWithTheTable() {
        val rules = AccessRules(listOf(AccessRules.Category("contacts", listOf(OP), emptyList(), emptyList())))
        val other = MingjiStore(RuntimeEnvironment.getApplication(), policy, rules)
        try {
            val db = other.writableDatabase
            assertTrue(other.insertAccess(db, access(t = NOW)))
            assertTrue(other.insertAccess(db, access(t = NOW + 1_000, source = "system")))
            // A v15 record: the totals table is created at the v16 step with the new columns already in it.
            db.execSQL("DROP TABLE daily_agg")
            db.execSQL("DROP TABLE day_coverage")
            other.onUpgrade(db, 15, 17)
            val row = other.dailyCounts(DailyAgg.dayOf(NOW), DailyAgg.dayOf(NOW)).single()
            assertEquals(2L, row.count)
            assertEquals(1L, row.systemCount)
            assertEquals(1L, row.monitoredCount)
            assertTrue(other.dayCoverage(DailyAgg.dayOf(NOW), DailyAgg.dayOf(NOW)).isEmpty())
        } finally {
            other.close()
        }
    }

    @Test fun coverageRowsOutliveTheDetailPruneAndFollowTheirOwnBoundary() {
        val rules = AccessRules(listOf(AccessRules.Category("contacts", listOf(OP), emptyList(), emptyList())))
        val other = MingjiStore(RuntimeEnvironment.getApplication(), policy, rules)
        try {
            val db = other.writableDatabase
            assertTrue(other.insertAccess(db, access(t = NOW)))
            val earlier = DailyAgg.dayOf(NOW - 2 * DAY)
            val later = DailyAgg.dayOf(NOW)
            other.saveDayCoverage(listOf(
                DayCoverage.Row(earlier, 3_600_000, 1_800_000, 0, 0, 0, 0, 0, NOW),
                DayCoverage.Row(later, 60_000, 60_000, 60_000, 30_000, 1, 2, 3, NOW)
            ), frozenThrough = earlier)
            other.prune(NOW + 1)
            assertEquals(listOf(earlier, later), other.dayCoverage(earlier, later).map { it.day })
            assertEquals(DayCoverage.Row(later, 60_000, 60_000, 60_000, 30_000, 1, 2, 3, NOW), other.dayCoverage(later, later).single())
            assertEquals(setOf(earlier, later), other.dayCoverageDays(later))
            other.pruneDaily(later)
            assertEquals(listOf(later), other.dayCoverage(earlier, later).map { it.day })
            assertEquals(setOf(later), other.dayCoverageDays(later))
        } finally {
            other.close()
        }
    }

    @Test fun aFrozenCoverageDayIsNeverRewrittenAndAMissingOneIsOnlyAdded() {
        val rules = AccessRules(listOf(AccessRules.Category("contacts", listOf(OP), emptyList(), emptyList())))
        val other = MingjiStore(RuntimeEnvironment.getApplication(), policy, rules)
        try {
            val day1 = DailyAgg.dayOf(NOW - 2 * DAY)
            val day2 = DailyAgg.dayOf(NOW)
            val day0 = DailyAgg.dayOf(NOW - 3 * DAY)
            fun covered(day: String, ms: Long) = DayCoverage.Row(day, ms, 0, 0, 0, 0, 0, 0, NOW)
            other.saveDayCoverage(listOf(covered(day1, 100)), frozenThrough = day1)
            // The next pass reads a smaller value for the frozen day and a value for today: only today changes.
            other.saveDayCoverage(listOf(covered(day1, 50), covered(day2, 70)), frozenThrough = day1)
            assertEquals(100L, other.dayCoverage(day1, day1).single().coveredMs)
            assertEquals(70L, other.dayCoverage(day2, day2).single().coveredMs)
            // Moving the boundary forward: while today is past it, today is rewritten again; once the boundary
            // reaches today it is frozen at its last value, and an older frozen day without a row is added
            // once and then left alone as well.
            other.saveDayCoverage(listOf(covered(day2, 80)), frozenThrough = day1)
            assertEquals(80L, other.dayCoverage(day2, day2).single().coveredMs)
            other.saveDayCoverage(listOf(covered(day2, 20)), frozenThrough = day2)
            assertEquals(80L, other.dayCoverage(day2, day2).single().coveredMs)
            other.saveDayCoverage(listOf(covered(day0, 90)), frozenThrough = day2)
            other.saveDayCoverage(listOf(covered(day0, 10)), frozenThrough = day2)
            assertEquals(90L, other.dayCoverage(day0, day0).single().coveredMs)
        } finally {
            other.close()
        }
    }

    @Test fun theDailyRevisionMovesForEarlierDaysOnly() {
        val rules = AccessRules(listOf(AccessRules.Category("contacts", listOf(OP), emptyList(), emptyList())))
        val other = MingjiStore(RuntimeEnvironment.getApplication(), policy, rules)
        try {
            val db = other.writableDatabase
            val today = System.currentTimeMillis()
            val start = other.dailyRevision()
            // A running window's own day is never in a trend of whole days before it.
            assertTrue(other.insertAccess(db, access(t = today)))
            assertEquals(start, other.dailyRevision())
            // A late record counted into an earlier day, a prune: the cached trend must read again.
            assertTrue(other.insertAccess(db, access(t = today - 2 * DailyAgg.DAY_MS)))
            assertEquals(start + 1, other.dailyRevision())
            other.pruneDaily(DailyAgg.dayOf(today))
            assertEquals(start + 2, other.dailyRevision())
        } finally {
            other.close()
        }
    }

    private fun access(t: Long = NOW, source: String = "live", uid: Int = UID, pkg: String? = PKG) = MingjiStore.Access(
        t = t, end = t, op = OP, uid = uid, pkg = pkg, attr = null, count = 1,
        state = "top", screen = true, result = 0, proxied = false, source = source
    )

    @Test fun expectationsAndUpdateSnapshotsAreKeptOutsideTheWindow() {
        store.setExpectation(PKG, "background", true, NOW)
        store.setExpectation(PKG, "background", true, NOW + 1)
        store.setExpectation(OTHER_PKG, "frequent", true, NOW + 2)
        assertEquals(listOf(MingjiStore.Expectation(PKG, "background", NOW), MingjiStore.Expectation(OTHER_PKG, "frequent", NOW + 2)),
            store.expectations())
        store.setExpectation(PKG, "background", false, NOW + 3)
        assertEquals(listOf(OTHER_PKG), store.expectations().map { it.pkg })

        val baseline = MingjiStore.UpdateBaseline(PKG, 12, NOW, listOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO"), NOW)
        store.saveUpdateBaseline(baseline)
        store.saveUpdateBaseline(baseline.copy(versionCode = 13, updatedAt = NOW + DAY))
        assertEquals(13L, store.updateBaselines().single().versionCode)
        val note = MingjiStore.UpdateNote(PKG, 12, 13, NOW + DAY, listOf("android.permission.CAMERA"), NOW + DAY)
        store.insertUpdateNote(note)
        assertEquals(listOf("android.permission.CAMERA"), store.updateNotes(PKG).single().addedPermissions)
        assertEquals(null, store.updateNotes(PKG).single().fromVersion?.takeIf { it == 0L })
    }

    private fun count(pkg: String) = MingjiStore.OpCount(
        from = NOW, to = NOW + 1_000, uid = UID, pkg = pkg, op = OP,
        fg = 3, bg = 1, fgRejected = 0, bgRejected = 0, durationMs = 5
    )

    private fun storedOpPackages(): List<String> =
        store.readableDatabase.rawQuery("SELECT pkg FROM op_history", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }

    private companion object {
        const val UID = 10123
        const val OTHER_UID = 10124
        const val PKG = "com.example.chat"
        const val OTHER_PKG = "com.example.notes"
        const val OP = "read_contacts"
        const val NOW = 1_700_000_000_000L
        const val MINUTE = 60_000L
        const val DAY = 24 * 60 * MINUTE
    }
}
