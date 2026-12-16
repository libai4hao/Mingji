// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.IProbeService
import com.libai4hao.mingji.probe.MonitoringExclusions
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Copying the monitor's spool into the store: a page of events is stored and its cursor moves, and
 * events the monitor no longer holds after a position read from the same spool are recorded as lost
 * rather than vanishing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MingjiSyncTest {
    private val policy = MutableStateFlow(MonitoringExclusions())
    private lateinit var store: MingjiStore
    private lateinit var sync: MingjiSync

    @Before fun open() {
        store = MingjiStore(RuntimeEnvironment.getApplication(), policy)
        sync = MingjiSync(store, AccessRules(listOf(AccessRules.Category("contacts", listOf(OP), emptyList(), emptyList()))))
    }

    @After fun close() = store.close()

    @Test fun aPageOfEventsIsStoredAndTheCursorFollows() {
        val probe = FakeProbe(page(last = 2, events = listOf(accessEvent(1), accessEvent(2, NOW + 1_000))))
        assertEquals(2, sync.pullEvents(probe))
        assertEquals(2L, store.meta("event_seq"))
        assertEquals(EPOCH, store.meta("event_epoch"))
        assertEquals(2, store.accesses(NOW - MINUTE, NOW + MINUTE).size)
        assertTrue(store.monitorEvents(0, Long.MAX_VALUE).isEmpty())
    }

    @Test fun aGapAfterAPositionReadFromTheSameSpoolIsRecordedAsLost() {
        // This record read up to 2, and the same spool now holds 5 onward: 3 and 4 were dropped.
        knownPosition(seq = 2)
        val probe = FakeProbe(page(last = 5, events = listOf(accessEvent(5))))
        // The access, and the marker that says events are missing.
        assertEquals(2, sync.pullEvents(probe))
        val lost = store.monitorEvents(0, Long.MAX_VALUE).single()
        assertEquals("lost", lost.state)
        assertEquals("2", lost.reason)
        assertEquals(NOW, lost.t)
        assertEquals(5L, store.meta("event_seq"))
    }

    @Test fun eventsPastTheEndOfTheLastPageAreCountedAndTheCursorMoves() {
        knownPosition(seq = 1)
        val probe = FakeProbe(page(last = 4, events = listOf(accessEvent(2))))
        assertEquals(2, sync.pullEvents(probe))
        assertEquals("2", store.monitorEvents(0, Long.MAX_VALUE).single().reason)
        assertEquals(4L, store.meta("event_seq"))
    }

    @Test fun eventsBeforeAnUnknownPositionAreNotCalledLost() {
        // The app's data was cleared while the spool kept going: the events before the first one read
        // may be the ones the record that is gone already held.
        val probe = FakeProbe(page(last = 60, events = listOf(accessEvent(50))))
        assertEquals(1, sync.pullEvents(probe))
        assertTrue(store.monitorEvents(0, Long.MAX_VALUE).isEmpty())
        assertEquals(60L, store.meta("event_seq"))
    }

    @Test fun aSpoolOfAnotherEpochIsNotedAndNothingIsCalledLost() {
        // The events-epoch file went missing and the spool answered under another epoch: what comes
        // before this read cannot be told from what this record already holds.
        knownPosition(epoch = EPOCH, seq = 40)
        val probe = FakeProbe(page(epoch = EPOCH + 1, last = 45, events = listOf(accessEvent(45))))
        assertEquals(2, sync.pullEvents(probe))
        val note = store.monitorEvents(0, Long.MAX_VALUE).single()
        assertEquals(EPOCH_CHANGED, note.state)
        assertEquals("changed", note.reason)
        assertEquals(EPOCH + 1, store.meta("event_epoch"))
        assertEquals(45L, store.meta("event_seq"))
    }

    @Test fun aPageTooLargeForTheBinderIsAFailedReadNotData() {
        knownPosition(seq = 1)
        val probe = FakeProbe(page(last = 2, events = listOf(accessEvent(2))))
        probe.broken = android.os.TransactionTooLargeException()
        assertEquals(0, sync.pullEvents(probe))
        assertEquals(1L, store.meta("event_seq"))
        assertTrue(store.accesses(NOW - MINUTE, NOW + MINUTE).isEmpty())
        // The page is still there for the next sync, which reads it from the cursor that did not move.
        probe.broken = null
        assertEquals(1, sync.pullEvents(probe))
        assertEquals(2L, store.meta("event_seq"))
    }

    @Test fun aMonitorThatDiedMidReadIsAFailedReadNotData() {
        knownPosition(seq = 1)
        val probe = FakeProbe(page(last = 2, events = listOf(accessEvent(2))))
        probe.broken = android.os.RemoteException("monitor went away")
        var reported: String? = null
        val reporting = MingjiSync(store, AccessRules(listOf(AccessRules.Category("contacts", listOf(OP), emptyList(), emptyList())))) { what, _ ->
            reported = what
        }
        assertEquals(0, reporting.pullEvents(probe))
        assertEquals("monitor events not read", reported)
        assertEquals(1L, store.meta("event_seq"))
        assertTrue(store.accesses(NOW - MINUTE, NOW + MINUTE).isEmpty())
    }

    @Test fun anEventWhoseUidIsUnknownIsKeptEvenWhenRulesExist() {
        policy.value = MonitoringExclusions(listOf(MonitoringExclusions.Rule(PKG, UID, 0)))
        // A caller the monitor could not resolve names no app, so no rule about one can hide it.
        val probe = FakeProbe(page(last = 2, events = listOf(accessEvent(1, uid = -1, pkg = null), callEvent(2, uid = -1))))
        assertEquals(2, sync.pullEvents(probe))
        assertEquals(-1, store.accesses(NOW - MINUTE, NOW + MINUTE).single().uid)
        assertEquals(1, store.calls(NOW - MINUTE, NOW + MINUTE).size)
    }

    @Test fun anExcludedAppIsNotCopied() {
        policy.value = MonitoringExclusions(listOf(MonitoringExclusions.Rule(PKG, UID, 0)))
        val probe = FakeProbe(page(last = 1, events = listOf(accessEvent(1))))
        assertEquals(0, sync.pullEvents(probe))
        assertTrue(store.accesses(NOW - MINUTE, NOW + MINUTE).isEmpty())
        // The cursor still moves: the event was read and left out on purpose, not missed.
        assertEquals(1L, store.meta("event_seq"))
    }

    @Test fun syncReportsChangeAndReadsTheSystemRecordOnce() {
        val probe = FakeProbe(page(last = 1, events = listOf(accessEvent(1))))
        assertTrue(sync.sync(probe, now = NOW))
        assertEquals(NOW, store.meta("system_access_read_at"))
        assertEquals(NOW, store.meta("system_counts_read_at"))
    }

    @Test fun aCountTheSystemNoLongerKeepsIsDropped() {
        store.replaceOpCounts(listOf(count(PKG)), since = 0, slots = emptyList())
        // A read that reaches the end with nothing says the window holds no counts any more.
        assertTrue(sync.sync(FakeProbe(page(last = 0, events = emptyList())), now = NOW))
        assertTrue(storedOpPackages().isEmpty())
    }

    @Test fun aFailedCountReadKeepsWhatIsStored() {
        store.replaceOpCounts(listOf(count(PKG)), since = 0, slots = emptyList())
        val probe = FakeProbe(page(last = 0, events = emptyList()))
        probe.counts = { throw IllegalStateException("appops dump failed") }
        assertFalse(sync.sync(probe, now = NOW))
        assertEquals(listOf(PKG), storedOpPackages())
        // The read did not happen, so the next sync may try again rather than wait out the interval.
        assertEquals(0L, store.meta("system_counts_read_at"))
    }

    @Test fun aReadCountReplacesWhatWasStoredBefore() {
        val probe = FakeProbe(page(last = 0, events = emptyList()))
        probe.counts = { countsPage(listOf(slot())) }
        assertTrue(sync.sync(probe, now = NOW))
        assertEquals(listOf(PKG), storedOpPackages())
        assertEquals(3L, store.opCounts(0, NOW + MINUTE).single().fg)
    }

    @Test fun aFullPageIsFollowedByThePageThatEndsTheRead() {
        val probe = FakeProbe(page(last = 0, events = emptyList()))
        // Eight slots fill a page; what ends the read is the next page saying that it is the last.
        probe.counts = { skip ->
            if (skip == 0) countsPage(List(8) { i -> slot().put("from", NOW - HOUR * (i + 1)).put("to", NOW - HOUR * i) }, more = true)
            else countsPage()
        }
        assertTrue(sync.sync(probe, now = NOW))
        assertEquals(8, storedOpPackages().size)
        assertEquals(NOW, store.meta("system_counts_read_at"))
    }

    @Test fun aPageWithoutAnEndMarkIsNotReadAsTheLast() {
        store.replaceOpCounts(listOf(count(PKG)), since = 0, slots = emptyList())
        val probe = FakeProbe(page(last = 0, events = emptyList()))
        // A bare array says nothing about whether more follow.
        probe.counts = { JSONArray().put(slot()).toString() }
        assertFalse(sync.sync(probe, now = NOW))
        assertEquals(listOf(PKG), storedOpPackages())
        assertEquals(0L, store.meta("system_counts_read_at"))
    }

    @Test fun anEmptyPageThatSaysMoreFollowFailsTheRead() {
        store.replaceOpCounts(listOf(count(PKG)), since = 0, slots = emptyList())
        val probe = FakeProbe(page(last = 0, events = emptyList()))
        probe.counts = { countsPage(more = true) }
        assertFalse(sync.sync(probe, now = NOW))
        assertEquals(listOf(PKG), storedOpPackages())
    }

    private fun count(pkg: String) = MingjiStore.OpCount(
        from = NOW - HOUR, to = NOW, uid = UID, pkg = pkg, op = OP,
        fg = 1, bg = 0, fgRejected = 0, bgRejected = 0, durationMs = 5
    )

    private fun slot() = JSONObject()
        .put("from", NOW - HOUR).put("to", NOW)
        .put("ops", JSONArray().put(JSONObject()
            .put("op", OP).put("uid", UID).put("pkg", PKG)
            .put("fg", 3).put("bg", 0).put("fgRejected", 0).put("bgRejected", 0).put("durationMs", 5)))

    private fun countsPage(slots: List<JSONObject> = emptyList(), more: Boolean = false) =
        JSONObject().put("slots", JSONArray(slots)).put("more", more).toString()

    private fun storedOpPackages(): List<String> =
        store.readableDatabase.rawQuery("SELECT pkg FROM op_history", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }

    private fun accessEvent(seq: Long, t: Long = NOW, uid: Int = UID, pkg: String? = PKG) = JSONObject()
        .put("seq", seq).put("t", t).put("kind", "access").put("op", OP).put("uid", uid).put("pkg", pkg ?: JSONObject.NULL)
        .put("count", 1).put("state", "top").put("screen", true).put("result", 0).put("flags", 0)

    private fun callEvent(seq: Long, t: Long = NOW, uid: Int = UID, process: String? = PKG) = JSONObject()
        .put("seq", seq).put("t", t).put("kind", "call").put("uid", uid).put("pid", 1).put("process", process ?: JSONObject.NULL)
        .put("iface", "IClipboardService").put("method", "getPrimaryClip").put("count", 1).put("state", "top")
        .put("screen", true).put("thread", "main")

    private fun page(last: Long, events: List<JSONObject>, more: Boolean = false, epoch: Long = EPOCH) = JSONObject()
        .put("epoch", epoch).put("first", 1L).put("last", last).put("more", more)
        .put("events", JSONArray(events)).toString()

    /** Puts the store where a previous read of the spool that answers with [epoch] left it. */
    private fun knownPosition(epoch: Long = EPOCH, seq: Long = 2L) {
        val db = store.writableDatabase
        store.setMeta(db, "event_epoch", epoch)
        store.setMeta(db, "event_seq", seq)
    }

    /** The monitor, answering with pages in the order they are handed over and nothing else. */
    private class FakeProbe(vararg pages: String) : IProbeService.Stub() {
        private val pages = pages.toMutableList()
        var counts: (Int) -> String = { "{\"slots\":[],\"more\":false}" }
        /** Thrown by every read of the spool instead of an answer. */
        var broken: Throwable? = null
        override fun readEvents(epoch: Long, afterSeq: Long, max: Int): String {
            broken?.let { throw it }
            return if (pages.isEmpty()) emptyPage(epoch, afterSeq) else pages.removeAt(0)
        }

        override fun readDiscreteHistory(fromTime: Long, offset: Int, max: Int): String =
            JSONObject().put("events", JSONArray()).put("next", 0).put("more", false).toString()

        override fun readHistoricalOps(sinceTime: Long, skip: Int, max: Int): String = counts(skip)

        override fun protocolVersion(): Int = 28
        override fun attach(token: android.os.IBinder) = Unit
        override fun configure(config: String) = Unit
        override fun footprint(): String = ""
        override fun diagnostics(): String = "{}"
        override fun finishRecording(): Boolean = false
        override fun shutdown() = Unit
        override fun managePackage(
            action: String, packageName: String, backupIdentity: String, keepData: Boolean, resetUpdates: Boolean
        ): String = "{}"
        override fun packageApks(packageName: String, uid: Int): String = "{}"
        override fun openPackageApk(packageName: String, uid: Int, index: Int, token: String): android.os.ParcelFileDescriptor =
            throw UnsupportedOperationException("no APK to open in this test")
        override fun listPackages(): String = "[]"
        override fun locationProviders(): String = "[]"
        override fun appAccess(packageName: String, uid: Int, action: String, permission: String, expert: Boolean): String = "{}"
        override fun packagePermissions(packages: String, permissions: String): String = "{}"
        override fun ownedNetworkRules(): String = "[]"
        override fun ownedChanges(): String = "[]"
        override fun specialAccess(): String = "{}"
        override fun packageState(packageName: String, checkRunning: Boolean): String = "{}"
    }

    private companion object {
        const val UID = 10123
        const val PKG = "com.example.chat"
        const val OP = "read_contacts"
        const val EPOCH = 1L
        const val NOW = 1_700_000_000_000L
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE

        /** The page a well-behaved monitor answers with once it has nothing left. */
        fun emptyPage(epoch: Long, after: Long): String =
            JSONObject().put("epoch", epoch).put("first", 1L).put("last", after).put("more", false)
                .put("events", JSONArray()).toString()
    }
}
