// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.data.AccessRules
import com.libai4hao.mingji.data.Activity
import com.libai4hao.mingji.data.AttentionRules
import com.libai4hao.mingji.data.HourSummaryEvent
import com.libai4hao.mingji.data.HourSummaryRow
import com.libai4hao.mingji.data.MingjiStorage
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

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

    private fun builder(
        rules: AccessRules = this.rules,
        expected: Set<Pair<String, String>> = emptySet(),
        storage: MingjiStorage = store,
        onFailure: (Long, Throwable) -> Unit = { _, _ -> }
    ) = ReportBuilder(
        storage, rules, excludedUid = 10999,
        ownerOf = { uid, _ -> when (uid) { appUid -> appPkg; otherUid -> otherPkg; else -> null } },
        attentionRules = attentionRules,
        expectedOf = { expected },
        onHourBuildFailure = onFailure
    )

    private class Counting(private val real: MingjiStorage) : MingjiStorage by real {
        val rebuilt = CopyOnWriteArrayList<Long>()
        val emptied = CopyOnWriteArrayList<Long>()
        override fun rebuildHourSummary(hour: Long, compute: () -> List<HourSummaryRow>): Boolean {
            rebuilt += hour
            return real.rebuildHourSummary(hour, compute)
        }
        override fun markHoursBuiltEmpty(hours: Collection<Long>): Set<Long> {
            emptied += hours
            return real.markHoursBuiltEmpty(hours)
        }
    }

    /** Simulates a failing hour rebuild while keeping the real store for every other operation. */
    private class Failing(private val real: MingjiStorage, private val broken: Long) : MingjiStorage by real {
        val attempts = CopyOnWriteArrayList<Long>()
        override fun rebuildHourSummary(hour: Long, compute: () -> List<HourSummaryRow>): Boolean {
            attempts += hour
            if (hour == broken) throw IllegalStateException("injected hour failure")
            return real.rebuildHourSummary(hour, compute)
        }
    }

    /** Holds the background hour builder inside its rebuild until the test opens the gate. */
    private class Gated(private val real: MingjiStorage, private val gate: CountDownLatch) : MingjiStorage by real {
        override fun rebuildHourSummary(hour: Long, compute: () -> List<HourSummaryRow>): Boolean {
            if (Thread.currentThread().name == "mingji-hour-summary") gate.await(5, TimeUnit.SECONDS)
            return real.rebuildHourSummary(hour, compute)
        }
    }

    /** Writes a row after the caller found an hour empty, before the store marks it built. */
    private class LateWriter(private val real: MingjiStorage, private val write: () -> Unit) : MingjiStorage by real {
        private var done = false
        override fun markHoursBuiltEmpty(hours: Collection<Long>): Set<Long> {
            if (!done) {
                done = true
                write()
            }
            return real.markHoursBuiltEmpty(hours)
        }
    }

    /** Counts the store reads a single hour rebuild makes while it computes its rows. */
    private class CountingReads(private val real: MingjiStorage) : MingjiStorage by real {
        private var counting = false
        val reads = CopyOnWriteArrayList<String>()
        override fun rebuildHourSummary(hour: Long, compute: () -> List<HourSummaryRow>): Boolean {
            val was = counting
            counting = true
            try {
                return real.rebuildHourSummary(hour, compute)
            } finally {
                counting = was
            }
        }
        override fun uids(from: Long, to: Long): List<Int> {
            if (counting) reads += "uids"
            return real.uids(from, to)
        }
        override fun forEachAccess(from: Long, to: Long, uid: Int?, each: (MingjiStore.Access) -> Unit) {
            if (counting) reads += "access"
            real.forEachAccess(from, to, uid, each)
        }
        override fun forEachAccessSpanningBefore(before: Long, reach: Long, uid: Int?, each: (MingjiStore.Access) -> Unit) {
            if (counting) reads += "spanning"
            real.forEachAccessSpanningBefore(before, reach, uid, each)
        }
        override fun forEachCall(from: Long, to: Long, uid: Int?, each: (MingjiStore.Call) -> Unit) {
            if (counting) reads += "call"
            real.forEachCall(from, to, uid, each)
        }
    }

    @Test
    fun `a single hour build reads its rows once for every app`() {
        val db = store.writableDatabase
        // Twelve apps in one hour: reading one uid at a time would issue four queries for each.
        for (i in 0 until 12) {
            val uid = 10100 + i
            val pkg = "com.example.app$i"
            val t = firstFull + 10 * 60_000L + i * 1_000L
            store.insertAccess(db, access(t, "android:fine_location", uid = uid, pkg = pkg))
            store.insertCall(db, MingjiStore.Call(t + 200, t + 400, uid, 100 + i, pkg,
                "ILocationManager", "getCurrentLocation", 1, "fg", true))
        }
        val counting = CountingReads(store)
        val b = builder(storage = counting)
        val summary = b.report(firstFull, firstFull + hour, summaryOnly = true)
        assertEquals(listOf("spanning", "access", "call", "uids"), counting.reads.toList())

        val full = b.report(firstFull, firstFull + hour)
        assertEquals(full.apps, summary.apps)
        assertEquals(NoticeSummary.of(full, firstFull + hour), NoticeSummary.of(summary, firstFull + hour))
    }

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
        // Notice-only summaries skip DNS names, so destinations may count raw addresses; every other app field matches.
        assertEquals(full.apps.map { it.copy(destinations = 0) }, summary.apps.map { it.copy(destinations = 0) })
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

    @Test
    fun `a prune that removed nothing leaves the revisions and the decoded hours alone`() {
        seed()
        builder().report(from, to, summaryOnly = true)
        val rows = store.hourSummaryRows(firstFull, lastFullEnd)
        assertTrue(rows.isNotEmpty())
        val data = store.dataRevision()
        val connections = store.connectionsRevision()
        val dns = store.dnsRevision()

        // The hourly prune runs even when the day-aligned cutoff moved nothing.
        store.prune(0L)
        assertEquals(data, store.dataRevision())
        assertEquals(connections, store.connectionsRevision())
        assertEquals(dns, store.dnsRevision())
        // The decoded hours are still cached: deleting the stored rows behind the store's back
        // still reads the same rows back.
        store.writableDatabase.execSQL(
            "DELETE FROM hour_summary WHERE hour >= ? AND hour < ?", arrayOf(firstFull, lastFullEnd)
        )
        assertEquals(rows, store.hourSummaryRows(firstFull, lastFullEnd))
    }

    @Test
    fun `a prune that dropped only old summaries still drops the decoded hours`() {
        seed()
        builder().report(from, to, summaryOnly = true)
        val rows = store.hourSummaryRows(firstFull, lastFullEnd)
        assertTrue(rows.isNotEmpty())
        // Cut inside the last built hour: its raw rows stay, its summary and markers go.
        val cutoff = lastFullEnd - 30 * 60_000L
        store.prune(cutoff)
        // The cached decoded hour is gone, so the rows that were dropped from the table cannot
        // come back from the cache; what the table still holds is read again.
        assertTrue(store.hourSummaryRows(lastFullEnd - hour, lastFullEnd).none { it.hour == lastFullEnd - hour })
        assertTrue(store.hourSummaryBuiltHours(lastFullEnd - hour, lastFullEnd).isEmpty())
    }

    @Test
    fun `a row just after the hour boundary rebuilds the hour before it`() {
        seed()
        val builder = builder()
        val boundary = firstFull + hour
        // Two location calls in the last seconds of the first full hour have no record to stand on
        // while the hour is built, so the cached first hour drops them.
        val calls = listOf(
            MingjiStore.Call(boundary - 10_000L, boundary - 9_800L, appUid, 100, appPkg,
                "ILocationManager", "getCurrentLocation", 1, "fg", true),
            // This one is still running as the hour ends, so a read just after absorbs it.
            MingjiStore.Call(boundary - 2_000L, boundary + 1_000L, appUid, 100, appPkg,
                "ILocationManager", "getCurrentLocation", 1, "fg", true)
        )
        for (call in calls) store.insertCall(store.writableDatabase, call)
        val before = builder.report(from, to, summaryOnly = true)
        val callsBefore = before.apps.first { it.key.uid == appUid }.calls
        assertTrue(store.hourSummaryDirtyHours(firstFull, lastFullEnd).isEmpty())

        // A location read 5 s into the next hour supports one of them: the hour before must rebuild.
        store.insertAccess(store.writableDatabase, access(boundary + 5_000L, "android:fine_location"))
        val dirty = store.hourSummaryDirtyHours(firstFull, lastFullEnd)
        assertTrue("the hour before the boundary is dirty", firstFull in dirty)
        assertTrue(HourSummaryRow.hourOf(boundary + 5_000L) in dirty)

        val summary = builder.report(from, to, summaryOnly = true)
        val full = builder.report(from, to)
        assertEquals(full.apps, summary.apps)
        assertEquals(NoticeSummary.of(full, to), NoticeSummary.of(summary, to))
        assertEquals(callsBefore + 1, summary.apps.first { it.key.uid == appUid }.calls)
        assertTrue(store.hourSummaryDirtyHours(firstFull, lastFullEnd).isEmpty())
    }

    @Test
    fun `a session spanning two hours supports calls in the later hour after it closes`() {
        seed()
        val builder = builder()
        val secondHour = firstFull + hour
        val start = firstFull + 30 * 60_000L
        store.insertAccess(store.writableDatabase,
            access(start, "android:fine_location").copy(source = "active"))
        for (i in 0 until 2) {
            val t = secondHour + 10 * 60_000L + i * 2 * 60_000L
            store.insertCall(store.writableDatabase, MingjiStore.Call(t, t + 200L, appUid, 100, appPkg,
                "ILocationManager", "getCurrentLocation", 1, "fg", true))
        }

        // Cached while the session is open: its end is still its start, so the second hour drops the calls.
        val before = builder.report(from, to, summaryOnly = true)
        val callsBefore = before.apps.first { it.key.uid == appUid }.calls
        store.closeSession(store.writableDatabase, "android:fine_location", appUid, appPkg, null, secondHour + 30 * 60_000L)

        val dirty = store.hourSummaryDirtyHours(firstFull, lastFullEnd)
        assertTrue("the session's first hour is dirty", firstFull in dirty)
        assertTrue("the session's second hour is dirty", secondHour in dirty)
        val summary = builder.report(from, to, summaryOnly = true)
        val full = builder.report(from, to)
        assertEquals(full.apps, summary.apps)
        assertEquals(NoticeSummary.of(full, to), NoticeSummary.of(summary, to))
        assertEquals(callsBefore + 1, summary.apps.first { it.key.uid == appUid }.calls)
        assertTrue(store.hourSummaryDirtyHours(firstFull, lastFullEnd).isEmpty())
    }

    @Test
    fun `a session that began before the window still supports calls inside it`() {
        seed()
        val builder = builder()
        val start = from - 5 * 60_000L
        val baseline = builder.report(from, to).apps.first { it.key.uid == appUid }.calls
        store.insertAccess(store.writableDatabase,
            access(start, "android:fine_location").copy(source = "active"))
        store.closeSession(store.writableDatabase, "android:fine_location", appUid, appPkg, null, firstFull + 30 * 60_000L)
        for (i in 0 until 2) {
            val t = firstFull + 10 * 60_000L + i * 2 * 60_000L
            store.insertCall(store.writableDatabase, MingjiStore.Call(t, t + 200L, appUid, 100, appPkg,
                "ILocationManager", "getCurrentLocation", 1, "fg", true))
        }

        val summary = builder.report(from, to, summaryOnly = true)
        val full = builder.report(from, to)
        assertEquals(full.apps, summary.apps)
        assertEquals(NoticeSummary.of(full, to), NoticeSummary.of(summary, to))
        assertEquals(baseline + 1, summary.apps.first { it.key.uid == appUid }.calls)
    }

    @Test
    fun `a write during an hour rebuild keeps the hour dirty`() {
        seed()
        val builder = builder()
        builder.report(from, to, summaryOnly = true)
        assertTrue(store.hourSummaryDirtyHours(firstFull, lastFullEnd).isEmpty())

        val started = CountDownLatch(1)
        val written = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val writer = Thread {
            try {
                started.await(2, TimeUnit.SECONDS)
                store.insertAccess(store.writableDatabase,
                    access(firstFull + 31 * 60_000L, "android:fine_location"))
                written.countDown()
            } catch (e: Throwable) {
                failure.set(e)
            }
        }
        writer.start()
        val applied = try {
            store.rebuildHourSummary(firstFull) {
                started.countDown()
                // The writer runs while this hour is being worked out, without waiting for its transaction.
                assertTrue("writer was blocked by compute", written.await(2, TimeUnit.SECONDS))
                emptyList()
            }
        } finally {
            writer.join(5_000)
        }
        assertFalse("writer still running", writer.isAlive)
        assertEquals("writer failed", null, failure.get())
        assertFalse("stale compute was not written", applied)

        assertTrue("the write's hour stays dirty", firstFull in store.hourSummaryDirtyHours(firstFull, lastFullEnd))
        assertTrue("old cached rows were not replaced by the stale compute", store.hourSummaryRows(firstFull, firstFull + hour).isNotEmpty())
        val summary = builder.report(from, to, summaryOnly = true)
        val full = builder.report(from, to)
        assertEquals(full.apps, summary.apps)
        assertTrue(store.hourSummaryDirtyHours(firstFull, lastFullEnd).isEmpty())
    }

    @Test
    fun `a compute that writes over an already dirty hour is discarded`() {
        seed()
        val builder = builder()
        builder.report(from, to, summaryOnly = true)
        assertTrue(store.hourSummaryDirtyHours(firstFull, lastFullEnd).isEmpty())

        store.insertAccess(store.writableDatabase, access(firstFull + 10 * 60_000L, "android:fine_location"))
        assertTrue(firstFull in store.hourSummaryDirtyHours(firstFull, lastFullEnd))
        val cachedBefore = store.hourSummaryRows(firstFull, firstFull + hour)
        assertTrue(cachedBefore.isNotEmpty())

        val applied = store.rebuildHourSummary(firstFull) {
            store.insertAccess(store.writableDatabase, access(firstFull + 20 * 60_000L, "android:fine_location"))
            emptyList()
        }
        assertFalse(applied)
        assertTrue(firstFull in store.hourSummaryDirtyHours(firstFull, lastFullEnd))
        assertEquals(cachedBefore, store.hourSummaryRows(firstFull, firstFull + hour))

        val summary = builder.report(from, to, summaryOnly = true)
        val full = builder.report(from, to)
        assertEquals(full.apps, summary.apps)
        assertTrue(store.hourSummaryDirtyHours(firstFull, lastFullEnd).isEmpty())
    }

    @Test
    fun `a duplicate call leaves the cached hours clean`() {
        seed()
        val builder = builder()
        builder.report(from, to, summaryOnly = true)
        assertTrue(store.hourSummaryDirtyHours(firstFull, lastFullEnd).isEmpty())

        val call = MingjiStore.Call(firstFull + 5_000L, firstFull + 5_200L, appUid, 100, appPkg,
            "IClipboard", "getPrimaryClip", 1, "fg", true)
        store.insertCall(store.writableDatabase, call)
        assertTrue(store.hourSummaryDirtyHours(firstFull, lastFullEnd).isEmpty())
    }

    @Test
    fun `uids leaves out callers seen only before the window`() {
        val db = store.writableDatabase
        store.insertAccess(db, access(h0 - 2 * hour, "android:fine_location", uid = otherUid, pkg = otherPkg))
        store.insertAccess(db, access(firstFull + 60_000L, "android:fine_location"))
        assertEquals(listOf(appUid), store.uids(firstFull, firstFull + hour))
    }

    @Test
    fun `the spanning lookback is planned on the partial index`() {
        for (uid in listOf(appUid, null)) {
            val sql = "EXPLAIN QUERY PLAN " + MingjiStore.spanningQuery("INDEXED BY access_span", uid)
            val plan = buildList {
                store.readableDatabase.rawQuery(sql, MingjiStore.spanningArgs(0L, 1L, uid)).use { c ->
                    while (c.moveToNext()) add(c.getString(c.columnCount - 1))
                }
            }
            assertTrue("uid=$uid plan=$plan", plan.any { it.contains("access_span") })
        }
    }

    @Test
    fun `upgrading from 20 adds the spanning access index and keeps old rows`() {
        val db = store.writableDatabase
        store.insertAccess(db, access(h0 + 60_000L, "android:fine_location"))
        store.insertAccess(db, access(h0 + 120_000L, "android:fine_location").copy(source = "active"))
        store.closeSession(db, "android:fine_location", appUid, appPkg, null, h0 + 2 * hour)
        db.execSQL("DROP INDEX IF EXISTS access_span")
        fun hasIndex(): Boolean = db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = 'access_span'", null
        ).use { it.moveToFirst() }
        assertFalse(hasIndex())

        store.onUpgrade(db, 20, 21)
        assertTrue(hasIndex())
        assertEquals(2, store.accesses(h0, h0 + 2 * hour, appUid).size)
        val spanning = buildList {
            store.forEachAccessSpanningBefore(h0 + 2 * hour, h0, appUid) { add(it) }
        }
        assertEquals(1, spanning.size)
        assertEquals(h0 + 120_000L, spanning.single().t)
        assertEquals(h0 + 2 * hour, spanning.single().end)
    }

    @Test
    fun `upgrading from 21 adds the hour write sequence and keeps dirty hours`() {
        val db = store.writableDatabase
        db.execSQL("DROP TABLE hour_dirty")
        db.execSQL("CREATE TABLE hour_dirty (hour INTEGER PRIMARY KEY)")
        db.execSQL("INSERT INTO hour_dirty (hour) VALUES (?)", arrayOf(firstFull.toString()))

        store.onUpgrade(db, 21, 22)
        db.rawQuery("SELECT hour, seq FROM hour_dirty", null).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(firstFull, c.getLong(0))
            assertEquals(0L, c.getLong(1))
        }
        store.insertAccess(db, access(firstFull + 10 * 60_000L, "android:fine_location"))
        store.hourSummaryRows(firstFull, firstFull + hour)
        assertEquals(setOf(firstFull), store.hourSummaryDirtyHours(firstFull, firstFull + hour))
        store.rebuildHourSummary(firstFull) { emptyList() }
        assertTrue(store.hourSummaryDirtyHours(firstFull, firstFull + hour).isEmpty())
    }

    @Test
    fun `hour event codes keep their values and skip malformed parts`() {
        val events = listOf(
            HourSummaryEvent(1_700_000_123_456L, 2, background = true),
            HourSummaryEvent(1_700_000_124_000L, 1, call = true),
            HourSummaryEvent(1_700_000_125_000L, 5, background = true, call = true)
        )
        assertEquals(events, HourSummaryRow.decodeEvents(HourSummaryRow.encodeEvents(events)))
        assertEquals(events, HourSummaryRow.decodeEvents(
            "${events[0].t}:2:1;bad;${events[1].t}:1:2;${events[2].t}:5:3"
        ))
        // Extra fields after the flags and empty segments are tolerated as before.
        assertEquals(listOf(HourSummaryEvent(10, 4, call = true)), HourSummaryRow.decodeEvents(";10:4:2:extra;;"))
        val pairs = listOf(10L to 2, 20L to 3)
        assertEquals(pairs, HourSummaryRow.decode(HourSummaryRow.encode(pairs)))
        assertEquals(pairs, HourSummaryRow.decode("10:2;bad;20:3"))
        assertEquals(emptyList<HourSummaryEvent>(), HourSummaryRow.decodeEvents(""))
        assertEquals(emptyList<Pair<Long, Int>>(), HourSummaryRow.decode(""))
    }

    @Test
    fun `a write batch holds dirty hours until it flushes once`() {
        val db = store.writableDatabase
        val t = firstFull - 5_000L
        val end = firstFull + 5_000L
        store.writeBatch(db) {
            assertTrue(store.insertAccess(db, access(t, "android:fine_location", end = end)))
            assertFalse(store.insertAccess(db, access(t, "android:fine_location", end = end)))
            assertTrue(store.hourSummaryDirtyHours(h0, firstFull + hour).isEmpty())
        }
        assertEquals(setOf(h0, firstFull), store.hourSummaryDirtyHours(h0, firstFull + hour))
    }

    @Test
    fun `a nested write batch is refused without disturbing the outer batch`() {
        val db = store.writableDatabase
        val t = firstFull - 5_000L
        val end = firstFull + 5_000L
        val nested = runCatching {
            store.writeBatch(db) {
                assertTrue(store.insertAccess(db, access(t, "android:fine_location", end = end)))
                val refused = runCatching {
                    store.writeBatch(db) {
                        store.insertAccess(db, access(firstFull + 30 * 60_000L, "android:fine_location"))
                    }
                }
                assertTrue(refused.isFailure)
                // The outer batch is still open and holds its dirty hours.
                assertTrue(store.hourSummaryDirtyHours(h0, firstFull + hour).isEmpty())
            }
        }
        assertTrue(nested.isSuccess)
        assertEquals(setOf(h0, firstFull), store.hourSummaryDirtyHours(h0, firstFull + hour))
        assertTrue(store.accesses(firstFull + 30 * 60_000L, firstFull + 31 * 60_000L, appUid).isEmpty())
    }

    @Test
    fun `a failed write batch drops its rows and dirty hours`() {
        val db = store.writableDatabase
        val t = firstFull - 5_000L
        val end = firstFull + 5_000L
        val failed = runCatching {
            store.writeBatch(db) {
                assertTrue(store.insertAccess(db, access(t, "android:fine_location", end = end)))
                throw IllegalStateException("stop before commit")
            }
        }.isFailure
        assertTrue(failed)
        assertTrue(store.hourSummaryDirtyHours(h0, firstFull + hour).isEmpty())
        assertTrue(store.accesses(h0, h0 + hour, appUid).isEmpty())
        assertTrue(store.accesses(firstFull, firstFull + hour, appUid).isEmpty())
    }

    @Test
    fun `a write batch moves revisions only after commit`() {
        val db = store.writableDatabase
        val data = store.dataRevision()
        val connections = store.connectionsRevision()
        val t = firstFull + 10 * 60_000L
        store.writeBatch(db) {
            assertTrue(store.insertAccess(db, access(t, "android:read_clipboard")))
            store.insertConnection(db, MingjiStore.Connection(t, t + 1_000L, appUid, "tcp", "93.184.216.34", 443,
                1, "fg", true, 100, 50, 0))
            assertEquals(data, store.dataRevision())
            assertEquals(connections, store.connectionsRevision())
        }
        assertEquals(data + 1, store.dataRevision())
        assertEquals(connections + 1, store.connectionsRevision())
    }

    @Test
    fun `a failed write batch leaves revisions unchanged`() {
        val db = store.writableDatabase
        val data = store.dataRevision()
        val connections = store.connectionsRevision()
        val failed = runCatching {
            store.writeBatch(db) {
                store.insertAccess(db, access(firstFull + 10 * 60_000L, "android:read_clipboard"))
                store.insertConnection(db, MingjiStore.Connection(firstFull + 10 * 60_000L, firstFull + 10 * 60_000L + 1_000L,
                    appUid, "tcp", "93.184.216.34", 443, 1, "fg", true, 100, 50, 0))
                throw IllegalStateException("stop before commit")
            }
        }.isFailure
        assertTrue(failed)
        assertEquals(data, store.dataRevision())
        assertEquals(connections, store.connectionsRevision())
    }

    @Test
    fun `concurrent writes keep every data revision increment`() {
        val before = store.dataRevision()
        val workers = 4
        val perWorker = 20
        val start = CountDownLatch(1)
        val done = CountDownLatch(workers)
        val failures = AtomicInteger()
        val pool = Executors.newFixedThreadPool(workers)
        repeat(workers) { worker ->
            pool.execute {
                try {
                    start.await(5, TimeUnit.SECONDS)
                    for (item in 0 until perWorker) {
                        store.setExpectation("com.example.worker$worker", "item$item", true, 1_000L + item)
                    }
                } catch (_: Throwable) {
                    failures.incrementAndGet()
                } finally {
                    done.countDown()
                }
            }
        }
        start.countDown()
        assertTrue(done.await(30, TimeUnit.SECONDS))
        pool.shutdownNow()
        assertEquals(0, failures.get())
        assertEquals(before + workers * perWorker, store.dataRevision())
    }

    @Test
    fun `a failing sync hour rebuild falls back to raw records and backs off`() {
        val db = store.writableDatabase
        val broken = h0 + hour
        store.insertAccess(db, access(broken + 10 * 60_000L, "android:read_clipboard"))
        val storage = Failing(store, broken)
        val failures = CopyOnWriteArrayList<Long>()
        val windowFrom = h0 + 10 * 60_000L
        val windowTo = h0 + 3 * hour + 20 * 60_000L
        val b = builder(storage = storage, onFailure = { h, _ -> failures += h })
        val full = b.report(windowFrom, windowTo)
        val summary = b.report(windowFrom, windowTo, summaryOnly = true)
        assertEquals(full.apps, summary.apps)
        assertEquals(NoticeSummary.of(full, windowTo), NoticeSummary.of(summary, windowTo))
        assertEquals(listOf(broken), storage.attempts)
        assertEquals(listOf(broken), failures)

        // Inside the cooldown the hour is not retried and the summary still comes from raw rows.
        val again = b.report(windowFrom, windowTo, summaryOnly = true)
        assertEquals(full.apps, again.apps)
        assertEquals(NoticeSummary.of(full, windowTo), NoticeSummary.of(again, windowTo))
        assertEquals(listOf(broken), storage.attempts)
        assertEquals(listOf(broken), failures)
        assertFalse(store.hourSummaryBuiltHours(broken, broken + hour).contains(broken))
    }

    @Test
    fun `a failing newest hour lets older hours build in the background`() {
        val db = store.writableDatabase
        for (i in 1..6) store.insertAccess(db, access(h0 + i * hour + 10 * 60_000L, "android:fine_location"))
        val broken = h0 + 6 * hour
        val storage = Failing(store, broken)
        val failures = CopyOnWriteArrayList<Long>()
        val windowFrom = h0 + 10 * 60_000L
        val windowTo = h0 + 7 * hour + 20 * 60_000L
        val b = builder(storage = storage, onFailure = { h, _ -> failures += h })
        val full = b.report(windowFrom, windowTo)
        val summary = b.report(windowFrom, windowTo, summaryOnly = true)
        assertEquals(full.apps, summary.apps)
        assertEquals(NoticeSummary.of(full, windowTo), NoticeSummary.of(summary, windowTo))
        assertEquals(listOf(broken), failures)
        assertEquals(1, storage.attempts.count { it == broken })

        val firstHour = h0 + hour
        val deadline = System.currentTimeMillis() + 15_000
        while (store.hourSummaryBuiltHours(firstHour, broken).size < 5 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertEquals(5, store.hourSummaryBuiltHours(firstHour, broken).size)
        assertFalse(store.hourSummaryBuiltHours(broken, broken + hour).contains(broken))
        val next = b.report(windowFrom, windowTo, summaryOnly = true)
        assertEquals(full.apps, next.apps)
        assertEquals(1, storage.attempts.count { it == broken })
        assertEquals(1, failures.size)
    }

    @Test
    fun `decoded rows of clean hours are cached until the hour changes`() {
        seed()
        val builder = builder()
        builder.report(from, to, summaryOnly = true)
        val db = store.writableDatabase
        val first = store.hourSummaryRows(firstFull, firstFull + hour)
        assertTrue(first.isNotEmpty())

        // Bypassing the store's writes proves the second read came from the decoded cache.
        db.execSQL("DELETE FROM hour_summary WHERE hour = ?", arrayOf(firstFull))
        assertEquals(first, store.hourSummaryRows(firstFull, firstFull + hour))

        // Replacing the hour drops its cached rows.
        store.replaceHourSummary(firstFull, emptyList())
        assertTrue(store.hourSummaryRows(firstFull, firstFull + hour).isEmpty())

        // A write that marks the next hour dirty drops that hour from the cache too.
        val secondStart = firstFull + hour
        val second = store.hourSummaryRows(secondStart, secondStart + hour)
        assertTrue(second.isNotEmpty())
        db.execSQL("DELETE FROM hour_summary WHERE hour = ?", arrayOf(secondStart))
        assertTrue(store.insertAccess(db, access(secondStart + 10 * 60_000L, "android:fine_location")))
        assertTrue(store.hourSummaryRows(secondStart, secondStart + hour).isEmpty())

        // A rebuilt hour is cached afresh, and a reset clears every cached hour.
        builder.report(from, to, summaryOnly = true)
        val rebuilt = store.hourSummaryRows(secondStart, secondStart + hour)
        assertTrue(rebuilt.isNotEmpty())
        db.execSQL("DELETE FROM hour_summary WHERE hour = ?", arrayOf(secondStart))
        assertEquals(rebuilt, store.hourSummaryRows(secondStart, secondStart + hour))
        store.resetHourSummaries("test-reset")
        assertTrue(store.hourSummaryRows(secondStart, secondStart + hour).isEmpty())

        // A prune after a rebuild clears the cache as well.
        builder.report(from, to, summaryOnly = true)
        val rebuiltAgain = store.hourSummaryRows(secondStart, secondStart + hour)
        assertTrue(rebuiltAgain.isNotEmpty())
        db.execSQL("DELETE FROM hour_summary WHERE hour = ?", arrayOf(secondStart))
        assertEquals(rebuiltAgain, store.hourSummaryRows(secondStart, secondStart + hour))
        store.prune(secondStart + hour)
        assertTrue(store.hourSummaryRows(secondStart, secondStart + hour).isEmpty())
    }

    @Test
    fun `empty hours are marked built in one query instead of being classified`() {
        val lone = h0 + 3 * hour + 10 * 60_000L
        store.insertAccess(store.writableDatabase, access(lone, "android:fine_location"))
        val windowFrom = h0 + 10 * 60_000L
        val windowTo = h0 + 5 * hour + 20 * 60_000L
        val counting = Counting(store)
        val b = builder(storage = counting)
        val full = b.report(windowFrom, windowTo)
        val summary = b.report(windowFrom, windowTo, summaryOnly = true)
        assertEquals(full.apps, summary.apps)
        assertEquals(NoticeSummary.of(full, windowTo), NoticeSummary.of(summary, windowTo))

        val first = h0 + hour
        val end = h0 + 5 * hour
        assertEquals(setOf(h0 + 3 * hour), counting.rebuilt.toSet())
        assertEquals(setOf(h0 + hour, h0 + 2 * hour, h0 + 4 * hour), counting.emptied.toSet())
        assertEquals(setOf(first, first + hour, first + 2 * hour, first + 3 * hour),
            store.hourSummaryBuiltHours(first, end))
        assertEquals(setOf(h0 + 3 * hour), store.hourSummaryRows(first, end).map { it.hour }.toSet())
    }

    @Test
    fun `a long rebuild runs in the background and unbuilt hours fall back to raw records`() {
        val db = store.writableDatabase
        for (i in 1..7) store.insertAccess(db, access(h0 + i * hour + 10 * 60_000L, "android:fine_location"))
        val windowFrom = h0 + 10 * 60_000L
        val windowTo = h0 + 8 * hour + 20 * 60_000L
        val gate = CountDownLatch(1)
        val b = builder(storage = Gated(store, gate))
        val full = b.report(windowFrom, windowTo)
        // The background worker is held; the report must still be exact from raw records.
        val first = b.report(windowFrom, windowTo, summaryOnly = true)
        assertEquals(full.apps, first.apps)
        assertEquals(NoticeSummary.of(full, windowTo), NoticeSummary.of(first, windowTo))

        gate.countDown()
        val firstHour = h0 + hour
        val end = h0 + 8 * hour
        val deadline = System.currentTimeMillis() + 15_000
        while (store.hourSummaryBuiltHours(firstHour, end).size < 7 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertEquals(7, store.hourSummaryBuiltHours(firstHour, end).size)
        assertTrue(store.hourSummaryDirtyHours(firstHour, end).isEmpty())
        val second = b.report(windowFrom, windowTo, summaryOnly = true)
        assertEquals(full.apps, second.apps)
        assertEquals(NoticeSummary.of(full, windowTo), NoticeSummary.of(second, windowTo))
    }

    @Test
    fun `raw fallback over a long unbuilt block is classified day by day and stays exact`() {
        val db = store.writableDatabase
        for (i in 1..25) store.insertAccess(db, access(h0 + i * hour + 10 * 60_000L, "android:fine_location"))
        // A call just past the 24-hour chunk boundary absorbs an access just before it.
        store.insertAccess(db, access(h0 + 25 * hour - 20_000L, "android:read_clipboard"))
        store.insertCall(db, MingjiStore.Call(h0 + 25 * hour + 5_000L, h0 + 25 * hour + 5_200L, appUid, 100, appPkg,
            "IClipboard", "getPrimaryClip", 1, "fg", true))
        val windowFrom = h0 + 10 * 60_000L
        val windowTo = h0 + 26 * hour + 20 * 60_000L
        val gate = CountDownLatch(1)
        val b = builder(storage = Gated(store, gate))
        val full = b.report(windowFrom, windowTo)
        val first = b.report(windowFrom, windowTo, summaryOnly = true)
        assertEquals(full.apps, first.apps)
        assertEquals(NoticeSummary.of(full, windowTo), NoticeSummary.of(first, windowTo))

        gate.countDown()
        val firstHour = h0 + hour
        val end = h0 + 26 * hour
        val deadline = System.currentTimeMillis() + 15_000
        while (store.hourSummaryBuiltHours(firstHour, end).size < 25 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertEquals(25, store.hourSummaryBuiltHours(firstHour, end).size)
        val second = b.report(windowFrom, windowTo, summaryOnly = true)
        assertEquals(full.apps, second.apps)
        assertEquals(NoticeSummary.of(full, windowTo), NoticeSummary.of(second, windowTo))
    }

    @Test
    fun `a row written while empty hours are marked is not lost from the summary`() {
        val existing = h0 + 3 * hour + 10 * 60_000L
        store.insertAccess(store.writableDatabase, access(existing, "android:fine_location"))
        val raceHour = h0 + 2 * hour + 60_000L
        val late = LateWriter(store) {
            store.insertAccess(store.writableDatabase, access(raceHour, "android:read_clipboard"))
        }
        val windowFrom = h0 + 10 * 60_000L
        val windowTo = h0 + 5 * hour + 20 * 60_000L
        val b = builder(storage = late)
        val summary = b.report(windowFrom, windowTo, summaryOnly = true)
        val full = b.report(windowFrom, windowTo)
        assertEquals(full.apps, summary.apps)
        assertEquals(NoticeSummary.of(full, windowTo), NoticeSummary.of(summary, windowTo))
        assertTrue(store.hourSummaryBuiltHours(h0 + hour, h0 + 5 * hour).contains(h0 + 2 * hour))
        assertEquals(setOf(h0 + 2 * hour, h0 + 3 * hour),
            store.hourSummaryRows(h0 + hour, h0 + 5 * hour).map { it.hour }.toSet())
    }

    @Test
    fun `decoded hour cache keeps the most recent hours within its event budget`() {
        val first = h0 + 10 * hour
        fun rows(hourStart: Long): List<HourSummaryRow> = listOf(
            HourSummaryRow(hourStart, appUid, appPkg, "location", accesses = 10, denied = 0, background = 0, calls = 0,
                lastT = hourStart + 10_000, events = (0 until 10).map { HourSummaryEvent(hourStart + it * 1_000L, 1) },
                deniedEvents = emptyList())
        )
        for (i in 0 until 3) store.replaceHourSummary(first + i * hour, rows(first + i * hour))
        store.hourSummaryCacheBudget = 25
        assertEquals(3, store.hourSummaryRows(first, first + 3 * hour).size)

        // Delete the stored rows behind the store's back: what still reads back came from the cache.
        store.writableDatabase.execSQL(
            "DELETE FROM hour_summary WHERE hour >= ? AND hour < ?", arrayOf(first, first + 3 * hour)
        )
        assertTrue(store.hourSummaryRows(first, first + hour).isEmpty())
        assertEquals(rows(first + hour), store.hourSummaryRows(first + hour, first + 2 * hour))
        assertEquals(rows(first + 2 * hour), store.hourSummaryRows(first + 2 * hour, first + 3 * hour))
    }

    @Test
    fun `decoded hour cache drops hours outside the requested range before the hours just read`() {
        fun rows(hourStart: Long): List<HourSummaryRow> = listOf(
            HourSummaryRow(hourStart, appUid, appPkg, "location", accesses = 10, denied = 0, background = 0, calls = 0,
                lastT = hourStart + 10_000, events = (0 until 10).map { HourSummaryEvent(hourStart + it * 1_000L, 1) },
                deniedEvents = emptyList())
        )
        val oldHour = h0 + hour
        val recent = h0 + 5 * hour
        for (i in 0 until 3) store.replaceHourSummary(recent + i * hour, rows(recent + i * hour))
        store.replaceHourSummary(oldHour, rows(oldHour))
        // Each hour weighs 11 (one row plus ten events); the budget holds two.
        store.hourSummaryCacheBudget = 22
        assertEquals(rows(recent + hour), store.hourSummaryRows(recent + hour, recent + 2 * hour))
        assertEquals(rows(recent + 2 * hour), store.hourSummaryRows(recent + 2 * hour, recent + 3 * hour))

        // Reading an older hour evicts a recent hour outside the request, not the hour just read.
        assertEquals(rows(oldHour), store.hourSummaryRows(oldHour, oldHour + hour))
        store.writableDatabase.execSQL("DELETE FROM hour_summary WHERE hour = ?", arrayOf(oldHour))
        assertEquals(rows(oldHour), store.hourSummaryRows(oldHour, oldHour + hour))
    }
}