// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.data.AccessRules
import com.libai4hao.mingji.data.Activity
import com.libai4hao.mingji.data.AttentionRules
import com.libai4hao.mingji.data.HourSummaryRow
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.NoticeSummary
import com.libai4hao.mingji.data.ReportBuilder
import com.libai4hao.mingji.probe.MonitoringExclusions
import kotlinx.coroutines.flow.MutableStateFlow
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
 * The summary read path keeps classified totals per hour and rebuilds them when raw rows or the
 * rules/exclusions change. Notice figures, alerts and app summaries must still match a full report,
 * including a peak whose busiest hour crosses two cached hours.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HourSummaryTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val rules by lazy { AccessRules.load(context) }
    private val attentionRules by lazy { AttentionRules.load(context) }
    private val policy = MutableStateFlow(MonitoringExclusions())
    private lateinit var store: MingjiStore
    private val appUid = 10100
    private val appPkg = "com.example.app"
    private val otherUid = 10200
    private val otherPkg = "com.example.other"
    private val h0 = HourSummaryRow.hourOf(1_700_000_000_000L)
    private val hour = HourSummaryRow.HOUR_MS
    private val from = h0 + 10 * 60_000L
    private val to = h0 + 3 * hour + 20 * 60_000L
    private val firstFull = h0 + hour
    private val lastFullEnd = h0 + 3 * hour

    @Before fun open() {
        store = MingjiStore(context, policy)
    }

    @After fun close() = store.close()

    private fun access(
        t: Long, op: String, uid: Int = appUid, pkg: String = appPkg, count: Int = 1, end: Long = t,
        state: String? = "fg", screen: Boolean? = true, result: Int = 0
    ) = MingjiStore.Access(t, end, op, uid, pkg, null, count, state, screen, result, false, "live")

    private fun seed() {
        val db = store.writableDatabase
        // Prefix: a background location read and refusals that stay out of the use count.
        store.insertAccess(db, access(h0 + 20 * 60_000L, "android:fine_location", state = "bg", screen = false))
        for (i in 0 until 3) store.insertAccess(db, access(h0 + 30 * 60_000L + i * 1_000, "android:read_clipboard", result = 1))
        // A clipboard read just before the first full hour, matched by a call just inside it.
        store.insertAccess(db, access(firstFull - 20_000L, "android:read_clipboard"))
        store.insertCall(db, MingjiStore.Call(firstFull + 5_000L, firstFull + 5_200L, appUid, 100, appPkg,
            "IClipboard", "getPrimaryClip", 1, "fg", true))
        // Six reads at the end of the first full hour and six at the start of the second: the busiest
        // 60 minutes crosses the boundary between two cached hours and raises the frequency item.
        for (i in 0 until 6) store.insertAccess(db, access(firstFull + hour - 30 * 60_000L + i * 1_000L, "android:read_clipboard"))
        for (i in 0 until 6) store.insertAccess(db, access(firstFull + hour + i * 1_000L, "android:read_clipboard"))
        // An access near the end of the second full hour absorbed into a call in the suffix.
        store.insertAccess(db, access(lastFullEnd - 20_000L, "android:read_clipboard"))
        store.insertCall(db, MingjiStore.Call(lastFullEnd + 5_000L, lastFullEnd + 5_200L, appUid, 100, appPkg,
            "IClipboard", "getPrimaryClip", 1, "fg", true))
        // Suffix: a background location read on another uid.
        store.insertAccess(db, access(lastFullEnd + 5 * 60_000L, "android:fine_location", uid = otherUid, pkg = otherPkg))
        // Network and system history stay on the raw-read path shared with the full report.
        store.insertConnection(db, MingjiStore.Connection(h0 + 35 * 60_000L, h0 + 35 * 60_000L + 1_000, appUid,
            "tcp", "93.184.216.34", 443, 1, "bg", false, 10_000, 500, 9_000))
        store.replaceOpCounts(
            listOf(MingjiStore.OpCount(from, to, otherUid, otherPkg, "android:fine_location", 3, 2, 0, 0, 0)),
            from, listOf(from..to)
        )
        store.insertUserAction(MingjiStore.UserAction(h0 + 45 * 60_000L, appUid, appPkg, "disable"))
    }

    private fun builder(rules: AccessRules = this.rules, expected: Set<Pair<String, String>> = emptySet()) = ReportBuilder(
        store, rules, excludedUid = 10999,
        ownerOf = { uid, _ -> when (uid) { appUid -> appPkg; otherUid -> otherPkg; else -> null } },
        attentionRules = attentionRules,
        expectedOf = { expected }
    )

    @Test
    fun `summary path reads cached hours and matches a full report`() {
        seed()
        val expected = setOf(appPkg to AttentionRules.BACKGROUND)
        val builder = builder(expected = expected)
        val full = builder.report(from, to)
        val summary = builder.report(from, to, summaryOnly = true)

        assertEquals(NoticeSummary.of(full, to), NoticeSummary.of(summary, to))
        assertEquals(full.attention, summary.attention)
        assertEquals(full.expected, summary.expected)
        assertEquals(full.systemSlots, summary.systemSlots)
        assertEquals(full.apps, summary.apps)
        assertEquals(full.routineKinds, summary.routineKinds)
        assertEquals(full.from, summary.from)
        assertTrue(full.apps.any { it.frequent != null && it.frequent.from < firstFull + hour && it.frequent.to >= firstFull + hour })
        assertTrue(summary.timeline.isEmpty())
        assertTrue(summary.groups.isEmpty())
        assertTrue(summary.earlier.isEmpty())
        assertEquals(setOf(firstFull, firstFull + hour), store.hourSummaryBuiltHours(firstFull, lastFullEnd))
        assertTrue(store.hourSummaryRows(firstFull, lastFullEnd).isNotEmpty())
    }

    @Test
    fun `overview summary matches full report cards and overview curve`() {
        seed()
        val id = store.startSession(from)
        store.endSession(id, to)
        val builder = builder()
        val full = builder.report(from, to)
        val summary = builder.report(from, to, summaryOnly = true, overview = true)

        assertEquals(full.apps, summary.apps)
        assertEquals(full.attention, summary.attention)
        assertEquals(full.expected, summary.expected)
        assertEquals(full.systemSlots, summary.systemSlots)
        assertEquals(full.groups, summary.groups)
        assertEquals(full.collection, summary.collection)
        assertEquals(full.earlier, summary.earlier)
        assertEquals(full.latestNetwork, summary.latestNetwork)
        val fullActivity = Activity.of(full.timeline, full.attention, full.apps, from, to, emptyList(),
            full.systemSlots, routineKinds = full.routineKinds)
        val summaryActivity = Activity.of(summary.summaryEntries, summary.attention, summary.apps, from, to,
            emptyList(), summary.systemSlots, routineKinds = summary.routineKinds)
        assertEquals(fullActivity.values, summaryActivity.values)
        assertEquals(fullActivity.background.toList(), summaryActivity.background.toList())
        assertEquals(fullActivity.hits, summaryActivity.hits)
        assertEquals(fullActivity.total, summaryActivity.total)
        assertEquals(fullActivity.backgroundTotal, summaryActivity.backgroundTotal)
        assertTrue(summary.timeline.isEmpty())
        assertTrue(summary.summaryEntries.isNotEmpty())
    }

    @Test
    fun `a late row rebuilds only its dirty hour and the next summary sees it`() {
        seed()
        val builder = builder()
        val before = builder.report(from, to, summaryOnly = true)
        val beforeAccesses = before.apps.first { it.key.uid == appUid }.accesses

        val t = firstFull + hour + 31 * 60_000L
        store.insertAccess(store.writableDatabase, access(t, "android:fine_location"))
        assertTrue(HourSummaryRow.hourOf(t) in store.hourSummaryDirtyHours(firstFull, lastFullEnd))

        val after = builder.report(from, to, summaryOnly = true)
        assertEquals(beforeAccesses + 1, after.apps.first { it.key.uid == appUid }.accesses)
        assertTrue(store.hourSummaryDirtyHours(firstFull, lastFullEnd).isEmpty())
    }

    @Test
    fun `a rule change discards cached hours and rebuilds with the new classification`() {
        seed()
        val before = builder().report(from, to, summaryOnly = true)
        val deniedBefore = before.apps.first { it.key.uid == appUid }.denied
        assertTrue(deniedBefore > 0)
        val versionBefore = store.hourSummaryVersion()

        // Clipboard refusals stop counting as refused attempts under these rules.
        val changed = AccessRules(rules.categories, rules.groups, rules.providerOperations,
            checkedOps = rules.checkedOps + "android:read_clipboard",
            activeOnlyOps = rules.activeOnlyOps, callConfirmedOps = rules.callConfirmedOps)
        val after = builder(rules = changed).report(from, to, summaryOnly = true)
        assertEquals(0, after.apps.first { it.key.uid == appUid }.denied)
        assertFalse(store.hourSummaryVersion() == versionBefore)
    }

    @Test
    fun `an exclusion change discards cached hours and hides the app`() {
        seed()
        builder().report(from, to, summaryOnly = true)
        assertTrue(store.hourSummaryRows(firstFull, lastFullEnd).isNotEmpty())

        policy.value = MonitoringExclusions(listOf(MonitoringExclusions.Rule(appPkg, appUid, 0)))
        val after = builder().report(from, to, summaryOnly = true)
        assertTrue(after.apps.none { it.key.uid == appUid })
        assertTrue(store.hourSummaryRows(firstFull, lastFullEnd).none { it.uid == appUid })
    }

    @Test
    fun `pruning drops cached hours that held removed rows`() {
        seed()
        builder().report(from, to, summaryOnly = true)
        assertTrue(store.hourSummaryBuiltHours(firstFull, lastFullEnd).contains(firstFull + hour))

        store.prune(firstFull + hour)
        assertFalse(store.hourSummaryBuiltHours(firstFull, lastFullEnd).contains(firstFull))
        assertTrue(store.hourSummaryBuiltHours(firstFull, lastFullEnd).contains(firstFull + hour))
    }
}