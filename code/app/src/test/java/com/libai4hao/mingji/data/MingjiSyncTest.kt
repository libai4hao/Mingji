// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.IProbeService
import com.libai4hao.mingji.probe.MonitoringExclusions
import com.libai4hao.mingji.util.SpoolCrypto
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64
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
    private val rules = AccessRules(listOf(AccessRules.Category("contacts", listOf(OP), emptyList(), emptyList())))
    private lateinit var store: MingjiStore
    private lateinit var sync: MingjiSync

    @Before fun open() {
        store = MingjiStore(RuntimeEnvironment.getApplication(), policy)
        sync = MingjiSync(store, rules)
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

    @Test fun theBackgroundPullStoresEventsButLeavesTheSystemsOwnRecordsAlone() {
        var discreteReads = 0
        var countReads = 0
        val syncing = MingjiSync(store, rules, { 1_000L })
        val probe = FakeProbe(page(last = 1, events = listOf(accessEvent(1, NOW))))
        probe.discrete = { _, offset, _ -> discreteReads++; discreteStatus("ok", offset) }
        probe.counts = { countReads++; countsPage() }
        // A background pull stores the spool's events but reaches for no dumpsys, and leaves the
        // system history cursors where they were so the next foreground pull reads them.
        assertTrue(syncing.sync(probe, now = NOW, history = false))
        assertEquals(1, store.accesses(0, NOW + MINUTE).size)
        assertEquals(0, discreteReads)
        assertEquals(0, countReads)
        assertEquals(0L, store.meta("system_access_read_at"))
        assertEquals(0L, store.meta("system_counts_read_at"))
        // A quiet background pull says nothing changed and still reads no history.
        assertFalse(syncing.sync(probe, now = NOW, history = false))
        assertEquals(0, discreteReads)
        assertEquals(0, countReads)
        // The foreground pull reads the system's records as before.
        syncing.sync(probe, now = NOW, history = true)
        assertEquals(1, discreteReads)
        assertEquals(1, countReads)
        assertEquals(NOW, store.meta("system_access_read_at"))
        assertEquals(NOW, store.meta("system_counts_read_at"))
    }

    @Test fun historySyncReadsTheSystemsRecordsWithoutPullingEvents() {
        var discreteReads = 0
        var countReads = 0
        val syncing = MingjiSync(store, rules, { 1_000L })
        val probe = FakeProbe(page(last = 1, events = listOf(accessEvent(1, NOW))))
        probe.discrete = { _, offset, _ -> discreteReads++; discreteStatus("ok", offset) }
        probe.counts = { countReads++; countsPage() }
        syncing.syncHistory(probe, now = NOW)
        assertEquals(0, probe.eventReads)
        assertTrue(store.accesses(0, NOW + MINUTE).isEmpty())
        assertEquals(1, discreteReads)
        assertEquals(1, countReads)
        assertEquals(NOW, store.meta("system_access_read_at"))
        assertEquals(NOW, store.meta("system_counts_read_at"))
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

    @Test fun aGapNoteKeepsItsStretchAndOneWithoutItHasNone() {
        // Protocol 42: trace and proc gap notes carry the stretch they cover; other notes do not,
        // and a stretch that does not run forward is none.
        val events = listOf(
            JSONObject().put("seq", 1).put("t", NOW + 1_000).put("kind", "monitor").put("state", "trace")
                .put("reason", "trace read").put("until", NOW + 61_000),
            monitorEvent(2, "alive"),
            JSONObject().put("seq", 3).put("t", NOW + 2_000).put("kind", "monitor").put("state", "proc")
                .put("reason", "event log ended").put("until", NOW + 32_000),
            JSONObject().put("seq", 4).put("t", NOW + 3_000).put("kind", "monitor").put("state", "trace")
                .put("reason", "trace lost").put("until", NOW + 3_000)
        )
        assertEquals(4, sync.pullEvents(FakeProbe(page(last = 4, events = events))))
        val notes = store.monitorEvents(0, Long.MAX_VALUE)
        // Read back in time order: the heartbeat at NOW has no stretch, nor the lost-events note.
        assertEquals(listOf(null, NOW + 61_000, NOW + 32_000, null), notes.map { it.until })
        assertEquals(listOf("alive", "trace", "proc", "trace"), notes.map { it.state })
    }

    @Test fun aMonitorEventAlreadyHeldIsNotCountedAgain() {
        // The spool repeats a note the record already holds: nothing was stored this time, so
        // nothing is reported as stored.
        assertEquals(1, sync.pullEvents(FakeProbe(page(last = 1, events = listOf(monitorEvent(1, "probe_started"))))))
        assertEquals(0, sync.pullEvents(FakeProbe(page(last = 2, events = listOf(monitorEvent(2, "probe_started"))))))
        assertEquals(listOf("probe_started"), store.monitorEvents(0, Long.MAX_VALUE).map { it.state })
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

    @Test fun aMalformedEventIsReportedAndLaterEventsStillSync() {
        knownPosition(seq = 1)
        val poison = accessEvent(2)
        poison.remove("op")
        val reported = mutableListOf<String>()
        val syncing = MingjiSync(store, rules) { what, _ -> reported += what }
        val probe = FakeProbe(page(last = 3, events = listOf(poison, accessEvent(3, NOW + 1_000))))
        assertTrue(syncing.sync(probe, now = NOW))
        assertEquals(listOf("monitor event not read"), reported)
        assertEquals(3L, store.meta("event_seq"))
        assertEquals(1, store.accesses(0, Long.MAX_VALUE).size)
        assertEquals(NOW + 1_000, store.accesses(0, Long.MAX_VALUE).single().t)
        assertEquals(NOW, store.meta("system_access_read_at"))
        assertEquals(NOW, store.meta("system_counts_read_at"))
    }

    @Test fun anInvalidEventSequenceIsReportedAndLaterEventsOnThePageStillSync() {
        knownPosition(seq = 1)
        val reported = mutableListOf<String>()
        val syncing = MingjiSync(store, rules) { what, _ -> reported += what }
        // The first event repeats the cursor already read; the second one is new and must be kept.
        val probe = FakeProbe(page(last = 3, events = listOf(accessEvent(1), accessEvent(2))))
        assertEquals(2, syncing.pullEvents(probe))
        assertEquals(listOf("monitor event not read"), reported)
        assertEquals(3L, store.meta("event_seq"))
        assertEquals(1, store.accesses(0, Long.MAX_VALUE).size)
        assertEquals("1", store.monitorEvents(0, Long.MAX_VALUE).single().reason)
        assertEquals(0, syncing.pullEvents(probe))
    }

    @Test fun aPageWithPoisonEntriesStillSyncsTheValidEventsAfterThem() {
        knownPosition(seq = 1)
        val reported = mutableListOf<String>()
        val syncing = MingjiSync(store, rules) { what, _ -> reported += what }
        val events = JSONArray().put("not an object").put(accessEvent(2).apply { remove("seq") }).put(accessEvent(3, NOW + 1_000))
        val page = JSONObject().put("epoch", EPOCH).put("first", 1L).put("last", 3L).put("more", false).put("events", events).toString()
        assertEquals(2, syncing.pullEvents(FakeProbe(page)))
        assertEquals(2, reported.count { it == "monitor event not read" })
        assertEquals(3L, store.meta("event_seq"))
        assertEquals(NOW + 1_000, store.accesses(0, Long.MAX_VALUE).single().t)
    }

    @Test fun aPageWithOnlyPoisonEntriesAndMoreTrueIsReportedInsteadOfRepeatingForever() {
        knownPosition(seq = 1)
        val reported = mutableListOf<String>()
        val syncing = MingjiSync(store, rules) { what, _ -> reported += what }
        val events = JSONArray().put("not an object").put(accessEvent(2).apply { remove("seq") })
        val page = JSONObject().put("epoch", EPOCH).put("first", 1L).put("last", 3L).put("more", true).put("events", events).toString()
        assertEquals(0, syncing.pullEvents(FakeProbe(page)))
        assertTrue(reported.any { it == "monitor events not read" })
        assertEquals(1L, store.meta("event_seq"))
        assertTrue(store.accesses(0, Long.MAX_VALUE).isEmpty())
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

    @Test fun anEmptySystemRecordPageIsAWholeAnswerAndIsRecorded() {
        val probe = FakeProbe(page(last = 0, events = emptyList()))
        probe.discrete = { _, offset, _ -> discreteStatus("ok", offset) }
        assertFalse(sync.sync(probe, now = NOW))
        assertEquals(NOW, store.meta("system_access_read_at"))
        assertEquals(0L, store.meta("system_access_unsupported"))
    }

    @Test fun aWholeSystemRecordReadAdvancesTheCursorAndTheReadTime() {
        val probe = FakeProbe(page(last = 0, events = emptyList()))
        probe.discrete = { _, offset, _ ->
            if (offset == 0) JSONObject().put("status", "ok").put("events", JSONArray().put(discreteEvent(NOW - 2)))
                .put("next", 1).put("more", true).toString()
            else JSONObject().put("status", "ok").put("events", JSONArray().put(discreteEvent(NOW - 1)))
                .put("next", 2).put("more", false).toString()
        }
        assertTrue(sync.sync(probe, now = NOW))
        assertEquals(NOW - 1, store.meta("system_access_from"))
        assertEquals(NOW, store.meta("system_access_read_at"))
        assertEquals(2, store.accesses(0, NOW + MINUTE).size)
    }

    @Test fun aFailedSystemRecordReadIsNotRecordedAsASuccessAndIsRetried() {
        var clock = 1_000L
        val reported = mutableListOf<String>()
        val syncing = MingjiSync(store, rules, { clock }, { what, _ -> reported += what })
        var fail = true
        var reads = 0
        val probe = FakeProbe(page(last = 0, events = emptyList()))
        probe.discrete = { _, offset, _ ->
            reads++
            if (fail) discreteStatus("failed", offset, "AppOps history could not be read")
            else JSONObject().put("status", "ok").put("events", JSONArray().put(discreteEvent(NOW)))
                .put("next", 1).put("more", false).toString()
        }
        // The first read fails: the time cursor stays where it was and the failure is reported.
        assertFalse(syncing.sync(probe, now = NOW))
        assertEquals(0L, store.meta("system_access_read_at"))
        assertTrue(store.accesses(0, NOW + MINUTE).isEmpty())
        assertEquals(listOf("system access record not read"), reported)
        assertEquals(1, reads)
        // Inside the retry wait the read is not repeated; past it the same sync asks again.
        syncing.sync(probe, now = NOW + 5_000)
        assertEquals(1, reads)
        fail = false
        clock += 60_000
        assertTrue(syncing.sync(probe, now = NOW + 60_000))
        assertEquals(2, reads)
        assertEquals(NOW + 60_000, store.meta("system_access_read_at"))
        assertEquals("system", store.accesses(0, NOW + MINUTE).single().source)
    }

    @Test fun anIncompleteSystemRecordReadKeepsTheCursorAndTheReadTime() {
        var clock = 1_000L
        val reported = mutableListOf<String>()
        val syncing = MingjiSync(store, rules, { clock }, { what, _ -> reported += what })
        var reads = 0
        val probe = FakeProbe(page(last = 0, events = emptyList()))
        probe.discrete = { _, offset, _ ->
            reads++
            if (offset == 0) JSONObject().put("status", "ok").put("events", JSONArray().put(discreteEvent(NOW)))
                .put("next", 1).put("more", true).toString()
            else discreteStatus("incomplete", offset, "AppOps history could not be read")
        }
        // The rows of the pages already read are kept, but the snapshot is not a whole history:
        // neither the position nor the time moves, and the failure is reported.
        assertTrue(syncing.sync(probe, now = NOW))
        assertEquals(2, reads)
        assertEquals(0L, store.meta("system_access_from"))
        assertEquals(0L, store.meta("system_access_read_at"))
        assertEquals(listOf("system access record not read"), reported)
        assertEquals(1, store.accesses(0, NOW + MINUTE).size)
    }

    @Test fun aPhoneWithoutDiscreteHistoryIsNotAskedAgain() {
        var clock = 1_000L
        val reported = mutableListOf<String>()
        val syncing = MingjiSync(store, rules, { clock }, { what, _ -> reported += what })
        var reads = 0
        val probe = FakeProbe(page(last = 0, events = emptyList()))
        probe.discrete = { _, offset, _ ->
            reads++
            discreteStatus("unsupported", offset, "this phone's appops dump has no discrete history")
        }
        assertFalse(syncing.sync(probe, now = NOW))
        assertEquals(0L, store.meta("system_access_read_at"))
        assertEquals(1L, store.meta("system_access_unsupported"))
        assertEquals(listOf("system access record not supported"), reported)
        assertEquals(1, reads)
        // Even much later the unsupported phone is not asked again.
        clock += 24 * 3_600_000L
        syncing.sync(probe, now = NOW + 24 * 3_600_000L)
        assertEquals(1, reads)
        assertEquals(0L, store.meta("system_access_read_at"))
    }

    private fun discreteStatus(status: String, offset: Int, reason: String = "") = JSONObject()
        .put("status", status).put("reason", reason).put("events", JSONArray()).put("next", offset).put("more", false)
        .toString()

    private fun discreteEvent(t: Long) = JSONObject()
        .put("kind", "history").put("t", t).put("end", t).put("op", OP).put("uid", UID).put("pkg", PKG)
        .put("attr", JSONObject.NULL).put("state", "top").put("via", "s")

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

    private fun monitorEvent(seq: Long, state: String, t: Long = NOW) = JSONObject()
        .put("seq", seq).put("t", t).put("kind", "monitor").put("state", state).put("reason", "r")

    @Test fun sealedEventsAreOpenedWithTheAppsKey() {
        val pair = rsa()
        sync.decoder = SpoolDecryptor { wrapped -> SpoolCrypto.unwrap(pair.private, wrapped) }
        val sealed = sealedPage(pair, 1L to accessEvent(1))
        val probe = FakeProbe(sealed.toString())
        assertEquals(1, sync.pullEvents(probe))
        val stored = store.accesses(0, NOW + MINUTE).single()
        assertEquals(PKG, stored.pkg)
        assertEquals(OP, stored.op)
        assertEquals(1L, store.meta("event_seq"))
    }

    @Test fun sealedEventsThatDoNotOpenAreCountedAsLost() {
        val pair = rsa()
        val wrong = rsa()
        sync.decoder = SpoolDecryptor { wrapped -> SpoolCrypto.unwrap(wrong.private, wrapped) }
        val sealed = sealedPage(pair, 1L to accessEvent(1), 2L to accessEvent(2))
        val probe = FakeProbe(sealed.toString())
        assertEquals(1, sync.pullEvents(probe))
        assertTrue(store.accesses(0, NOW + MINUTE).isEmpty())
        val lost = store.monitorEvents(0, Long.MAX_VALUE).single()
        assertEquals("lost", lost.state)
        assertEquals("2", lost.reason)
        assertEquals(2L, store.meta("event_seq"))
    }

    @Test fun sealedEventsWithoutTheirWrappedKeyAreLostAndNotStored() {
        val pair = rsa()
        sync.decoder = SpoolDecryptor { wrapped -> SpoolCrypto.unwrap(pair.private, wrapped) }
        val sealed = sealedPage(pair, 1L to accessEvent(1)).put(SpoolCrypto.KEYS, JSONObject())
        val probe = FakeProbe(sealed.toString())
        assertEquals(1, sync.pullEvents(probe))
        assertTrue(store.accesses(0, NOW + MINUTE).isEmpty())
        assertEquals("1", store.monitorEvents(0, Long.MAX_VALUE).single().reason)
        assertEquals(1L, store.meta("event_seq"))
    }

    private fun rsa(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    /** A page as the monitor sends it for a segment sealed under [pair]'s public key. */
    private fun sealedPage(pair: KeyPair, vararg events: Pair<Long, JSONObject>): JSONObject {
        val aes = ByteArray(32) { 7 }
        val wrapped = Base64.getEncoder().encodeToString(SpoolCrypto.wrap(pair.public, aes))
        val envelopes = events.map { (seq, event) ->
            JSONObject().put("seq", seq).put(SpoolCrypto.SEG, "1")
                .put(SpoolCrypto.ENC, Base64.getEncoder().encodeToString(SpoolCrypto.seal(aes, seq, (event.toString() + "\n").toByteArray())))
        }
        return JSONObject().put("epoch", EPOCH).put("first", 1L).put("last", events.last().first)
            .put("more", false).put("events", JSONArray(envelopes)).put(SpoolCrypto.KEYS, JSONObject().put("1", wrapped))
    }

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
        var discrete: (Long, Int, Int) -> String = { _, offset, _ ->
            JSONObject().put("status", "ok").put("events", JSONArray()).put("next", offset).put("more", false).toString()
        }
        var eventReads = 0
        /** Thrown by every read of the spool instead of an answer. */
        var broken: Throwable? = null
        override fun readEvents(epoch: Long, afterSeq: Long, max: Int): String {
            eventReads++
            broken?.let { throw it }
            return if (pages.isEmpty()) emptyPage(epoch, afterSeq) else pages.removeAt(0)
        }

        override fun readDiscreteHistory(fromTime: Long, offset: Int, max: Int): String = discrete(fromTime, offset, max)

        override fun readHistoricalOps(sinceTime: Long, skip: Int, max: Int): String = counts(skip)

        override fun protocolVersion(): Int = 28
        override fun attach(token: android.os.IBinder) = Unit
        override fun configure(config: String) = Unit
        override fun footprint(): String = ""
        override fun capabilities(): String = "{}"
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
