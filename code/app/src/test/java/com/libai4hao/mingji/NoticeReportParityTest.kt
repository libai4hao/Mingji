// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.data.AccessRules
import com.libai4hao.mingji.data.AttentionRules
import com.libai4hao.mingji.data.MingjiStorage
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.NoticeSummary
import com.libai4hao.mingji.data.ObservationQuality
import com.libai4hao.mingji.data.Report
import com.libai4hao.mingji.data.ReportBuilder
import com.libai4hao.mingji.data.TimelineItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A summary-only report is built for the persistent notification: it leaves out the category totals,
 * groups, trend, user actions and segment merging, and keeps the records as they were read. What
 * the notification shows — its two figures and the raised items — must come out exactly as a full
 * report answers them, and the fixture is arranged so that both have something to say.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoticeReportParityTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val rules by lazy { AccessRules.load(context) }
    private val attentionRules by lazy { AttentionRules.load(context) }
    private val appUid = 10100
    private val appPkg = "com.example.app"
    private val otherUid = 10200
    private val otherPkg = "com.example.other"
    private val from = 1_700_000_000_000L
    private val to = from + 10 * 60_000L

    private fun access(
        t: Long, op: String, uid: Int = appUid, pkg: String = appPkg, count: Int = 1, end: Long = t,
        state: String? = "bg", screen: Boolean? = false, result: Int = 0
    ) = MingjiStore.Access(t, end, op, uid, pkg, null, count, state, screen, result, false, "live")

    private fun connection(
        t: Long, sent: Long, sentUnattended: Long, state: String?, screen: Boolean?, addr: String = "93.184.216.34",
        port: Int = 443
    ) = MingjiStore.Connection(t, t + 1_000, appUid, "tcp", addr, port, 1, state, screen, sent, 500, sentUnattended)

    private fun fixture(): FakeMingjiStorage {
        val store = FakeMingjiStorage()
        // Three background location reads in a row: merged into one segment in a full report.
        for (i in 0 until 3) store.accessRows += access(from + 10_000 + i * 800, "android:fine_location")
        // One foreground read, kept as it is.
        store.accessRows += access(from + 20_000, "android:fine_location", count = 2, state = "fg", screen = true)
        // A recorded clipboard read with a traced call of the same kind beside it, and enough reads in
        // one hour to raise the frequency item (the clipboard threshold is ten an hour).
        store.accessRows += access(from + 30_000, "android:read_clipboard", state = "fg", screen = true)
        for (i in 1..10) store.accessRows += access(from + 30_000 + i * 1_000, "android:read_clipboard", state = "fg", screen = true)
        store.callRows += MingjiStore.Call(
            from + 31_000, from + 31_100, appUid, 100, appPkg, "IClipboard", "getPrimaryClip", 1, "fg", true
        )
        // Eleven refusals of the same kind: raises the refused-frequency item, never counts as use.
        for (i in 0 until 11) {
            store.accessRows += access(from + 60_000 + i * 1_000, "android:read_clipboard", result = 1)
        }
        // Two conversations with one destination, the first of them sending a lot in the background.
        store.connectionRows += connection(from + 40_000, sent = 10_000, sentUnattended = 9_000, state = "bg", screen = false)
        store.connectionRows += connection(from + 45_000, sent = 1_000, sentUnattended = 0, state = "fg", screen = true)
        store.lookupRows += MingjiStore.Lookup(from + 39_000, from + 39_500, appUid, "example.com", 1, listOf("93.184.216.34"), 0, 1)
        // A failed lookup whose answer must not name anything.
        store.lookupRows += MingjiStore.Lookup(from + 39_000, from + 39_500, appUid, "failed.example", 1, listOf("198.51.100.7"), 2, 1)
        // Another app known only from the system's counts: its background count feeds a system slot.
        store.replaceOpCounts(
            listOf(MingjiStore.OpCount(from, to, otherUid, otherPkg, "android:fine_location", 3, 2, 0, 0, 0)), from, listOf(from..to)
        )
        store.userActionRows += MingjiStore.UserAction(from + 50_000, appUid, appPkg, "disable")
        return store
    }

    private class CountingStore(private val real: MingjiStorage) : MingjiStorage by real {
        var lookups = 0
        override fun forEachLookup(from: Long, to: Long, uid: Int?, each: (MingjiStore.Lookup) -> Unit) {
            lookups++
            real.forEachLookup(from, to, uid, each)
        }
    }

    private fun builder(store: MingjiStorage, expected: Set<Pair<String, String>>) = ReportBuilder(
        store, rules, excludedUid = 10999,
        ownerOf = { uid, _ -> when (uid) { appUid -> appPkg; otherUid -> otherPkg; else -> null } },
        attentionRules = attentionRules,
        expectedOf = { expected }
    )

    @Test
    fun `summary only report answers the notice as a full report does`() {
        val store = fixture()
        val expected = setOf(appPkg to AttentionRules.BACKGROUND)
        val builder = builder(store, expected)
        val full = builder.report(from, to)
        val summary = builder.report(from, to, summaryOnly = true)

        // The fixture reaches every branch the notice reads.
        assertTrue(full.attention.map { it.id }.containsAll(
            listOf(AttentionRules.SENT_IN_BACKGROUND, AttentionRules.BACKGROUND, AttentionRules.FREQUENT, AttentionRules.FREQUENT_DENIED)
        ))
        assertTrue(full.expected.isNotEmpty())
        assertTrue(full.systemSlots.isNotEmpty())
        assertTrue(full.timeline.any { it.item is TimelineItem.Segment })
        assertTrue(full.timeline.any { it.item is TimelineItem.ActionItem })
        assertTrue(NoticeSummary.of(full, to).accesses > 0)
        assertTrue(NoticeSummary.of(full, to).background > 0)

        // And the two reports answer the notification the same way.
        assertEquals(NoticeSummary.of(full, to), NoticeSummary.of(summary, to))
        assertEquals(full.attention, summary.attention)
        assertEquals(full.expected, summary.expected)
        assertEquals(full.systemSlots, summary.systemSlots)
        // A notice-only report skips DNS, so destinations count raw addresses; every other app field matches.
        assertEquals(full.apps.map { it.copy(destinations = 0) }, summary.apps.map { it.copy(destinations = 0) })
        assertEquals(full.routineKinds, summary.routineKinds)
        assertEquals(full.from, summary.from)

        // While the parts only a full report keeps are left out.
        assertFalse(summary.timeline.any { it.item is TimelineItem.Segment })
        assertFalse(summary.timeline.any { it.item is TimelineItem.ActionItem })
        assertTrue(summary.groups.isEmpty())
        assertTrue(summary.earlier.isEmpty())
        assertEquals(ObservationQuality.NONE, summary.collection)
    }

    @Test
    fun `a marked item leaves the raised list in both reports`() {
        val store = fixture()
        val builder = builder(store, setOf(appPkg to AttentionRules.SENT_IN_BACKGROUND))
        val full: Report = builder.report(from, to)
        val summary = builder.report(from, to, summaryOnly = true)

        assertTrue(full.expected.any { it.id == AttentionRules.SENT_IN_BACKGROUND })
        assertTrue(full.attention.none { it.id == AttentionRules.SENT_IN_BACKGROUND })
        assertEquals(full.attention, summary.attention)
        assertEquals(full.expected, summary.expected)
        assertEquals(NoticeSummary.of(full, to), NoticeSummary.of(summary, to))
    }

    @Test
    fun `a notice only summary skips DNS lookups and keeps the notice figures`() {
        val fixture = fixture()
        // A second address for the same domain: with names the app has one destination, without names two.
        fixture.connectionRows += connection(
            from + 46_000, sent = 500, sentUnattended = 0, state = "fg", screen = true, addr = "198.51.100.7"
        )
        fixture.lookupRows += MingjiStore.Lookup(
            from + 39_000, from + 39_500, appUid, "example.com", 1, listOf("198.51.100.7"), 0, 1
        )
        val store = CountingStore(fixture)
        val expected = setOf(appPkg to AttentionRules.BACKGROUND)
        val builder = builder(store, expected)

        val full = builder.report(from, to)
        val readsAfterFull = store.lookups
        assertTrue(readsAfterFull > 0)
        val summary = builder.report(from, to, summaryOnly = true)

        assertEquals(readsAfterFull, store.lookups)
        assertEquals(NoticeSummary.of(full, to), NoticeSummary.of(summary, to))
        assertEquals(full.attention, summary.attention)
        assertEquals(full.expected, summary.expected)
        assertEquals(full.systemSlots, summary.systemSlots)
        assertEquals(full.apps.map { it.copy(destinations = 0) }, summary.apps.map { it.copy(destinations = 0) })
        assertEquals(1, full.apps.single { it.key.uid == appUid }.destinations)
        assertEquals(2, summary.apps.single { it.key.uid == appUid }.destinations)
    }
}