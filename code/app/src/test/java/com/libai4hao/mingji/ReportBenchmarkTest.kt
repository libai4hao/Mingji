// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.data.AccessRules
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.AttentionRules
import com.libai4hao.mingji.data.HourSummaryRow
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.NetworkUsage
import com.libai4hao.mingji.data.Overlap
import com.libai4hao.mingji.data.ReportBuilder
import com.libai4hao.mingji.probe.MonitoringExclusions
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.random.Random

/**
 * A 30-day synthetic workload for measuring report build time and allocation, and for choosing how
 * most missing hours should be rebuilt. Opt-in (set MINGJI_BENCH=1) because it seeds tens of
 * thousands of rows and waits for the background hour builder; normal test runs skip it.
 *
 * Data: 20 apps, 30 local days of whole hours, activity in hours 7..22 (the other 240 hours stay
 * empty), 5 apps per active hour with 10 permission reads each and a few traced calls, refused
 * reads, background reads, connections and system counts. Writes the numbers to
 * build/benchmark-results.txt.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReportBenchmarkTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val rules by lazy { AccessRules.load(context) }
    private val attentionRules by lazy { AttentionRules.load(context) }
    private val policy = MutableStateFlow(MonitoringExclusions())
    private val hour = HourSummaryRow.HOUR_MS
    private val apps = 20
    private val uidOf = { i: Int -> 10_100 + i }
    private val pkgOf = { i: Int -> "com.example.app$i" }
    private val ops = listOf("android:fine_location", "android:read_clipboard", "android:read_contacts", "android:camera")
    private val lines = ArrayList<String>()

    private fun allocated(): Long = runCatching {
        val bean = java.lang.management.ManagementFactory.getThreadMXBean()
        val method = Class.forName("com.sun.management.ThreadMXBean").getMethod("getCurrentThreadAllocatedBytes")
        method.invoke(bean) as Long
    }.getOrDefault(-1L)

    private fun <T> measure(label: String, block: () -> T): T {
        val before = allocated()
        val start = System.nanoTime()
        val result = block()
        val elapsed = (System.nanoTime() - start) / 1e6
        val used = (allocated() - before) / (1024.0 * 1024.0)
        lines += "%-36s %9.1f ms %10.1f MB".format(label, elapsed, used)
        return result
    }

    @Test
    fun thirtyDaySyntheticBenchmark() {
        assumeTrue(System.getenv("MINGJI_BENCH") == "1")
        val store = MingjiStore(context, policy, rules)
        try {
            val day0 = HourSummaryRow.hourOf(1_700_000_000_000L)
            val from = day0 + 10 * 60_000L
            val to = day0 + 30 * 24 * hour + 20 * 60_000L
            seed(store, day0)
            val dayEnd = day0 + 30 * 24 * hour
            lines += "synthetic 30d: accesses=${store.accesses(day0, dayEnd, null).size} " +
                "calls=${store.calls(day0, dayEnd, null).size} " +
                "connections=${store.connections(day0, dayEnd, null).size} " +
                "lookups=${store.lookups(day0, dayEnd, null).size} " +
                "hours=${store.hourSummaryBuiltHours(day0, dayEnd).size}"

            val traffic = { _: Long, _: Long ->
                (0 until apps).associate { uidOf(it) to NetworkUsage.Traffic(100_000L + it * 1_000L, 40_000L, 10_000L) }
            }
            val builder = ReportBuilder(
                store, rules, excludedUid = 10_999,
                ownerOf = { uid, _ -> (uid - 10_100).takeIf { it in 0 until apps }?.let(pkgOf) },
                traffic = traffic,
                attentionRules = attentionRules
            )

            val full = measure("full report 30d (cold)") { builder.report(from, to) }
            assertEquals(full.apps.size >= apps, true)

            val firstFull = HourSummaryRow.hourOf(from) + hour
            val lastFullEnd = HourSummaryRow.hourOf(to)
            val nonEmpty = measure("hoursWithRows 30d query") { store.hoursWithRows(firstFull, lastFullEnd).size }
            lines += "whole hours=${(lastFullEnd - firstFull) / hour}, non-empty=$nonEmpty"
            val streamEnd = day0 + 30 * 24 * hour
            val accessCount = measure("forEachAccess 30d stream") {
                var n = 0
                store.forEachAccess(day0, streamEnd, null) { n++ }
                n
            }
            val callCount = measure("forEachCall 30d stream") {
                var n = 0
                store.forEachCall(day0, streamEnd, null) { n++ }
                n
            }
            val connectionCount = measure("forEachConnection 30d stream") {
                var n = 0
                store.forEachConnection(day0, streamEnd) { n++ }
                n
            }
            val lookupCount = measure("forEachLookup 30d stream") {
                var n = 0
                store.forEachLookup(day0, streamEnd, null) { n++ }
                n
            }
            lines += "streamed rows: accesses=$accessCount calls=$callCount connections=$connectionCount lookups=$lookupCount"

            val coldStarted = System.nanoTime()
            val firstSummary = measure("summary report 30d (cold start)") {
                builder.report(from, to, summaryOnly = true)
            }
            // The notice-only summary skips lookup labels, so its destinations count raw addresses;
            // every other app field matches the full report.
            assertEquals(full.apps.map { it.copy(destinations = 0) }, firstSummary.apps.map { it.copy(destinations = 0) })
            assertEquals(com.libai4hao.mingji.data.NoticeSummary.of(full, to), com.libai4hao.mingji.data.NoticeSummary.of(firstSummary, to))

            val deadline = System.currentTimeMillis() + 180_000
            while (store.hourSummaryBuiltHours(firstFull, lastFullEnd).size < (lastFullEnd - firstFull) / hour &&
                System.currentTimeMillis() < deadline) Thread.sleep(25)
            val coldTotal = (System.nanoTime() - coldStarted) / 1e6
            lines += "%-36s %9.1f ms (incl. first report + background)".format("cold full hour cache 30d", coldTotal)
            assertEquals(((lastFullEnd - firstFull) / hour).toInt(), store.hourSummaryBuiltHours(firstFull, lastFullEnd).size)

            val warm = measure("summary report 30d (warm cache)") { builder.report(from, to, summaryOnly = true) }
            assertEquals(full.apps.map { it.copy(destinations = 0) }, warm.apps.map { it.copy(destinations = 0) })
            val overview = measure("summary overview 30d (warm cache)") {
                builder.report(from, to, summaryOnly = true, overview = true)
            }
            assertEquals(full.groups, overview.groups)
            assertEquals(full.apps, overview.apps)

            overlapBenchmark(day0)
            File("build").mkdirs()
            File("build/benchmark-results.txt").writeText(lines.joinToString("\n") + "\n")
        } finally {
            store.close()
        }
    }

    private fun seed(store: MingjiStore, day0: Long) {
        val random = Random(20261229)
        val db = store.writableDatabase
        val opCounts = ArrayList<MingjiStore.OpCount>()
        val lookups = ArrayList<MingjiStore.Lookup>()
        store.writeBatch(db) {
            for (day in 0 until 30) {
                for (hourOfDay in 7 until 23) {
                    val hourStart = day0 + day * 24 * hour + hourOfDay * hour
                    for (k in 0 until 5) {
                        val app = (day * 24 + hourOfDay) * 5 + k
                        val index = app % apps
                        val uid = uidOf(index)
                        val pkg = pkgOf(index)
                        val op = ops[app % ops.size]
                        var lastT = hourStart
                        for (r in 0 until 10) {
                            val t = hourStart + random.nextLong(0, hour)
                            lastT = t
                            val background = random.nextInt(5) == 0
                            val denied = random.nextInt(12) == 0
                            store.insertAccess(db, MingjiStore.Access(
                                t, t + random.nextLong(0, 2_000), op, uid, pkg, null, 1,
                                if (background) "bg" else "fg", !background, if (denied) 1 else 0, false, "live"
                            ))
                        }
                        // Two traced calls beside the reads: the overlap step absorbs each into one of them.
                        store.insertCall(db, MingjiStore.Call(lastT, lastT + 200, uid, 2_000 + index, pkg,
                            "IClipboard", "getPrimaryClip", 1, "fg", true))
                        store.insertCall(db, MingjiStore.Call(lastT, lastT + 300, uid, 2_000 + index, pkg,
                            "ILocationManager", "getCurrentLocation", 1, "fg", true))
                    }
                    // Six connections an hour to the address pool the lookups answer for; some sent in
                    // the background so the attention item is raised.
                    for (c in 0 until 6) {
                        val index = ((day * 24 + hourOfDay) * 2 + c) % apps
                        val t = hourStart + random.nextLong(0, hour)
                        val address = "93.184.216.${(day + hourOfDay + c) % 8}"
                        store.insertConnection(db, MingjiStore.Connection(
                            t, t + random.nextLong(200, 20_000), uidOf(index), "tcp", address, 443, 1,
                            "bg", false, 8_000L + random.nextLong(0, 10_000), 2_000L, 6_000L
                        ))
                    }
                    // Domain lookups: every app resolves four names an hour, about one in ten not found.
                    for (lookupIndex in 0 until apps * 4) {
                        val index = lookupIndex / 4
                        val d = lookupIndex % 4
                        val t = hourStart + random.nextLong(0, hour)
                        val negative = random.nextInt(10) == 0
                        val domain = if (negative) "nx$d.example.com" else "svc${(index * 3 + d) % 40}.example.com"
                        val address = "93.184.216.${(index + d) % 8}"
                        lookups += MingjiStore.Lookup(t, t + random.nextLong(10, 200), uidOf(index), domain, 1,
                            if (negative) emptyList() else listOf(address), if (negative) 3 else 0, 1 + random.nextInt(3))
                    }
                    if (hourOfDay % 8 == 7) {
                        for (a in 0 until 2) {
                            opCounts += MingjiStore.OpCount(
                                hourStart, hourStart + 8 * hour, uidOf(a), pkgOf(a), "android:read_clipboard",
                                12L + day, 3L, 0L, 0L, 0L
                            )
                            opCounts += MingjiStore.OpCount(
                                hourStart, hourStart + 8 * hour, uidOf(a), pkgOf(a), "android:fine_location",
                                4L, 1L, 0L, 0L, 0L
                            )
                        }
                    }
                }
            }
        }
        store.insertLookups(lookups)
        store.replaceOpCounts(opCounts, day0, listOf(day0..(day0 + 30 * 24 * hour)))
    }

    /**
     * The connection cache's worst case: 100,000 connections over 30 days, and the cost of one
     * report after a single new connection landed (the live-refresh case that discards the cache).
     * Writes the numbers to build/benchmark-connections.txt.
     */
    @Test
    fun hundredThousandConnectionsBenchmark() {
        assumeTrue(System.getenv("MINGJI_BENCH") == "1")
        val store = MingjiStore(context, policy, rules)
        try {
            val day0 = HourSummaryRow.hourOf(1_700_000_000_000L)
            val span = 30 * 24 * hour
            val from = day0 + 10 * 60_000L
            val to = day0 + span
            val random = Random(20261230)
            val db = store.writableDatabase
            // 20 apps, 200 destinations, two ports each: buckets of a few hundred rows to merge.
            store.writeBatch(db) {
                for (i in 0 until 100_000) {
                    val t = day0 + random.nextLong(0, span)
                    store.insertConnection(db, MingjiStore.Connection(
                        t, t + random.nextLong(200, 20_000), uidOf(i % apps), "tcp",
                        "198.51.100.${i % 200}", if (i % 4 == 0) 443 else 80, 1 + i % 3,
                        if (i % 5 == 0) "bg" else "fg", i % 5 != 0,
                        1_000L + random.nextLong(0, 50_000), 500L, 100L
                    ))
                }
            }
            val builder = ReportBuilder(
                store, rules, excludedUid = 10_999,
                ownerOf = { uid, _ -> (uid - 10_100).takeIf { it in 0 until apps }?.let(pkgOf) }
            )
            val rows = measure("connections 30d list 100k") { store.connections(day0, day0 + span, null) }
            measure("forEachConnection 100k 1day") { var n = 0; store.forEachConnection(day0, day0 + 24 * hour, null) { n++ }; n }
            measure("forEachConnection 100k 7day") { var n = 0; store.forEachConnection(day0, day0 + 7 * 24 * hour, null) { n++ }; n }
            // Robolectric's SQLite cursor pays per cell read (stepping over 100k single-column rows takes
            // milliseconds, reading all twelve columns takes seconds), so absolute read costs here are an
            // artefact of the harness; compare the report lines below with each other, not with device numbers.
            measure("NetCorrelation.conversations 100k") { com.libai4hao.mingji.data.NetCorrelation.conversations(rows) }
            val cold = measure("full report 30d 100k conn (cold)") { builder.report(from, to) }
            lines += "100k connections: apps=${cold.apps.size} destinations=${cold.apps.sumOf { it.destinations }}"
            // Same window, no new connection: the merged connections are reused; what remains is labeling and assembly.
            measure("full report 30d 100k conn (cache hit)") { builder.report(from, to) }
            // One new connection bumps the revision: the merge cache is discarded and rebuilt in full.
            store.insertConnection(db, MingjiStore.Connection(to - 5_000, to - 1_000, uidOf(0), "tcp",
                "198.51.100.1", 443, 1, "fg", true, 1_000L, 500L, 100L))
            measure("full report 30d 100k conn (after 1 new)") { builder.report(from, to) }
            File("build").mkdirs()
            File("build/benchmark-connections.txt").writeText(lines.joinToString("\n") + "\n")
        } finally {
            store.close()
        }
    }

    private fun overlapBenchmark(day0: Long) {
        val random = Random(20261230)
        val uid = 10_105
        val pkg = "com.example.app5"
        val span = 30 * 24 * hour
        val accesses = List(8_000) {
            val t = day0 + random.nextLong(0, span)
            MingjiStore.Access(t, t + random.nextLong(0, 3_000), "android:read_clipboard", uid, pkg, null, 2,
                "fg", true, 0, false, "live") to "clipboard_read"
        }.sortedBy { it.first.t }
        val calls = List(8_000) {
            val t = day0 + random.nextLong(0, span)
            MingjiStore.Call(t, t + random.nextLong(0, 7_000), uid, 1, pkg, "IClipboard", "getPrimaryClip", 1,
                "fg", true) to "clipboard_read"
        }
        val ownerOf = { _: MingjiStore.Call -> pkg }
        val reference = oldAbsorb(accesses, calls, ownerOf)
        val now = Overlap.absorb(accesses, calls, ownerOf)
        assertEquals(reference.first, now.calls)
        assertEquals(reference.second, now.absorbed)
        measure("overlap old 8000x8000") { oldAbsorb(accesses, calls, ownerOf) }
        measure("overlap indexed 8000x8000") { Overlap.absorb(accesses, calls, ownerOf) }
    }

    /** The original row-by-row absorption, kept only as the benchmark's reference. */
    private fun oldAbsorb(
        accesses: List<Pair<MingjiStore.Access, String>>,
        calls: List<Pair<MingjiStore.Call, String>>,
        ownerOf: (MingjiStore.Call) -> String?
    ): Pair<List<Pair<MingjiStore.Call, String>>, Map<MingjiStore.Access, List<MingjiStore.Call>>> {
        val room = HashMap<MingjiStore.Access, Int>()
        accesses.forEach { (a, _) -> room[a] = a.count }
        val byKey = accesses.filter { it.first.pkg != null }.groupBy({ (a, c) -> AppKey(a.uid, a.pkg) to c }, { it.first })
        val absorbed = LinkedHashMap<MingjiStore.Access, MutableList<MingjiStore.Call>>()
        val left = ArrayList<Pair<MingjiStore.Call, String>>()
        for ((call, category) in calls.sortedBy { it.first.t }) {
            var remaining = call.count
            val key = AppKey(call.uid, ownerOf(call))
            for (a in byKey[key to category].orEmpty()) {
                if (remaining == 0) break
                if (call.t > maxOf(a.t, a.end) + Overlap.SLACK_MS || call.end < a.t - Overlap.SLACK_MS) continue
                val take = minOf(remaining, room.getValue(a))
                if (take == 0) continue
                room[a] = room.getValue(a) - take
                remaining -= take
                absorbed.getOrPut(a) { ArrayList() } += call.copy(count = take)
            }
            if (remaining > 0) left += (if (remaining == call.count) call else call.copy(count = remaining)) to category
        }
        return left to absorbed
    }
}