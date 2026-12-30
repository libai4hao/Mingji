// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.data.AccessRules
import com.libai4hao.mingji.data.DomainNames
import com.libai4hao.mingji.data.MingjiStorage
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.Report
import com.libai4hao.mingji.data.ReportBuilder
import com.libai4hao.mingji.data.TimelineItem
import com.libai4hao.mingji.probe.MonitoringExclusions
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A report reuses the domain names it built for a window while the store's DNS revision and the
 * window start stay put; lookups appended meanwhile are read incrementally from the last rowid,
 * while a prune that dropped lookups, another window start or a cleared builder cache reads the
 * window again. A store that cannot name a DNS revision is read in full every time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReportNamesCacheTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val rules by lazy { AccessRules.load(context) }
    private val appUid = 10100
    private val appPkg = "com.example.app"
    private val from = 1_700_000_000_000L
    private val to = from + 10 * 60_000L

    private fun connection(t: Long, addr: String = "93.184.216.34") =
        MingjiStore.Connection(t, t + 1_000, appUid, "tcp", addr, 443, 1, "fg", true, 1_000, 500, 0)

    private fun lookup(t: Long, domain: String, addr: String = "93.184.216.34", rcode: Int = 0) =
        MingjiStore.Lookup(t, t + 100, appUid, domain, 1, listOf(addr), rcode, 1)

    /** Counts how the builder asked the store for lookups; [revision] pins what the store answers. */
    private class CountingDns(private val real: MingjiStore, private val revision: Long? = null) : MingjiStorage by real {
        val incremental = CopyOnWriteArrayList<Long>()
        val full = CopyOnWriteArrayList<String>()
        override fun dnsRevision(): Long = revision ?: real.dnsRevision()
        override fun forEachLookup(from: Long, to: Long, uid: Int?, each: (MingjiStore.Lookup) -> Unit) {
            full += "$from..$to"
            real.forEachLookup(from, to, uid, each)
        }
        override fun forEachLookupAfter(afterRowId: Long, from: Long, each: (MingjiStore.Lookup) -> Unit): Long? {
            incremental += afterRowId
            return real.forEachLookupAfter(afterRowId, from, each)
        }
    }

    /** A store whose DNS revision and read completion the test scripts around a delegated read. */
    private class ScriptedDns(
        private val real: MingjiStore,
        private val revision: () -> Long,
        private val afterRead: (read: Int) -> Unit
    ) : MingjiStorage by real {
        val incremental = CopyOnWriteArrayList<Long>()
        override fun dnsRevision(): Long = revision()
        override fun forEachLookupAfter(afterRowId: Long, from: Long, each: (MingjiStore.Lookup) -> Unit): Long? {
            incremental += afterRowId
            val last = real.forEachLookupAfter(afterRowId, from, each)
            afterRead(incremental.size)
            return last
        }
    }

    private fun builder(store: MingjiStorage) = ReportBuilder(
        store, rules, excludedUid = 10999,
        ownerOf = { uid, _ -> if (uid == appUid) appPkg else null }
    )

    private fun labels(report: Report): List<String> =
        report.summaryEntries.mapNotNull { it.item as? TimelineItem.NetItem }.map { it.label }

    @Test
    fun `names are reused and extended by new lookups without a full read`() {
        val real = MingjiStore(context, MutableStateFlow(MonitoringExclusions()))
        try {
            val db = real.writableDatabase
            real.insertConnection(db, connection(from + 60_000))
            real.insertLookups(listOf(lookup(from + 30_000, "first.example")))
            val counting = CountingDns(real)
            val b = builder(counting)

            val first = b.report(from, to, summaryOnly = true, overview = true)
            assertEquals(listOf("first.example"), labels(first))
            assertEquals(listOf(0L), counting.incremental.toList())

            // Nothing new: the cursor read finds no row and the built index is served again.
            val second = b.report(from, to, summaryOnly = true, overview = true)
            assertEquals(listOf("first.example"), labels(second))
            assertEquals(listOf(0L, 1L), counting.incremental.toList())
            assertTrue(counting.full.isEmpty())

            // A new lookup is picked up from the cursor on, without reading the window again.
            real.insertLookups(listOf(lookup(from + 500_000, "second.example", addr = "203.0.113.9")))
            real.insertConnection(db, connection(from + 520_000, "203.0.113.9"))
            val third = b.report(from, to, summaryOnly = true, overview = true)
            assertEquals(listOf("first.example", "second.example"), labels(third))
            assertEquals(listOf(0L, 1L, 1L), counting.incremental.toList())
            assertTrue(counting.full.isEmpty())
        } finally {
            real.close()
        }
    }

    @Test
    fun `a negative answer never names a connection`() {
        val real = MingjiStore(context, MutableStateFlow(MonitoringExclusions()))
        try {
            val db = real.writableDatabase
            real.insertConnection(db, connection(from + 60_000))
            real.insertLookups(listOf(lookup(from + 30_000, "nx.example", rcode = 3)))
            val counting = CountingDns(real)
            val report = builder(counting).report(from, to, summaryOnly = true, overview = true)
            assertEquals(listOf("93.184.216.34"), labels(report))
            assertTrue(counting.full.isEmpty())
        } finally {
            real.close()
        }
    }

    @Test
    fun `a prune that dropped lookups reads the window again from its start`() {
        val real = MingjiStore(context, MutableStateFlow(MonitoringExclusions()))
        try {
            val db = real.writableDatabase
            real.insertConnection(db, connection(from + 90_000))
            real.insertConnection(db, connection(from + 300_000, "203.0.113.9"))
            real.insertLookups(listOf(
                lookup(from + 30_000, "old.example"),
                lookup(from + 240_000, "kept.example", addr = "203.0.113.9")
            ))
            val counting = CountingDns(real)
            val b = builder(counting)
            assertEquals(listOf("old.example", "kept.example"),
                labels(b.report(from, to, summaryOnly = true, overview = true)))

            // The cutoff drops the first lookup (and the first connection): a full DNS revision.
            real.prune(from + 120_000)
            val after = b.report(from, to, summaryOnly = true, overview = true)
            assertEquals(listOf("kept.example"), labels(after))
            assertEquals(listOf(0L, 0L), counting.incremental.toList())
            assertTrue(counting.full.isEmpty())
        } finally {
            real.close()
        }
    }

    @Test
    fun `another window start or a cleared cache reads the lookups again`() {
        val real = MingjiStore(context, MutableStateFlow(MonitoringExclusions()))
        try {
            val db = real.writableDatabase
            real.insertConnection(db, connection(from + 60_000))
            real.insertLookups(listOf(lookup(from + 30_000, "first.example")))
            val counting = CountingDns(real)
            val b = builder(counting)
            b.report(from, to, summaryOnly = true, overview = true)

            // The same window start with a later end reuses the cached collector and its cursor.
            b.report(from, to + 60_000, summaryOnly = true, overview = true)
            assertEquals(listOf(0L, 1L), counting.incremental.toList())

            // Another window start builds its own entry from the beginning.
            val earlier = from - 24 * 60 * 60_000L
            b.report(earlier, earlier + 10 * 60_000L, summaryOnly = true, overview = true)
            assertEquals(0L, counting.incremental.last())

            // A cleared builder cache (exclusions changed and the like) forgets the window as well.
            counting.incremental.clear()
            b.clearGroupCache()
            b.report(from, to, summaryOnly = true, overview = true)
            assertEquals(listOf(0L), counting.incremental.toList())
            assertTrue(counting.full.isEmpty())
        } finally {
            real.close()
        }
    }

    @Test
    fun `a store without a DNS revision is read in full every report`() {
        val real = MingjiStore(context, MutableStateFlow(MonitoringExclusions()))
        try {
            val db = real.writableDatabase
            real.insertConnection(db, connection(from + 60_000))
            real.insertLookups(listOf(lookup(from + 30_000, "first.example")))
            val counting = CountingDns(real, revision = Long.MIN_VALUE)
            val b = builder(counting)
            assertEquals(listOf("first.example"), labels(b.report(from, to, summaryOnly = true, overview = true)))
            assertEquals(listOf("first.example"), labels(b.report(from, to, summaryOnly = true, overview = true)))
            assertEquals(2, counting.full.size)
            assertEquals("${from - DomainNames.LOOKBACK_MS}..$to", counting.full.first())
            assertTrue(counting.incremental.isEmpty())
        } finally {
            real.close()
        }
    }

    @Test
    fun `a DNS revision that moves while reading starts the read over on the new revision`() {
        val real = MingjiStore(context, MutableStateFlow(MonitoringExclusions()))
        try {
            val db = real.writableDatabase
            real.insertConnection(db, connection(from + 60_000))
            real.insertLookups(listOf(lookup(from + 30_000, "first.example")))
            var revision = 1L
            // The first read returns rows while a prune commits another revision behind it.
            val scripted = ScriptedDns(real, revision = { revision }, afterRead = { read -> if (read == 1) revision = 2L })
            val b = builder(scripted)
            assertEquals(listOf("first.example"), labels(b.report(from, to, summaryOnly = true, overview = true)))
            // The raced read is discarded and read again from the start under revision 2.
            assertEquals(listOf(0L, 0L), scripted.incremental.toList())

            // The entry stored under revision 2 is reused incrementally afterwards.
            assertEquals(listOf("first.example"), labels(b.report(from, to, summaryOnly = true, overview = true)))
            assertEquals(3, scripted.incremental.size)
            assertTrue(scripted.incremental.last() > 0L)
        } finally {
            real.close()
        }
    }

    @Test
    fun `a cache clear while reading leaves that read out of the cache`() {
        val real = MingjiStore(context, MutableStateFlow(MonitoringExclusions()))
        try {
            val db = real.writableDatabase
            real.insertConnection(db, connection(from + 60_000))
            real.insertLookups(listOf(lookup(from + 30_000, "first.example")))
            lateinit var b: ReportBuilder
            var cleared = false
            val scripted = ScriptedDns(real, revision = { real.dnsRevision() }, afterRead = { _ ->
                if (!cleared) {
                    cleared = true
                    b.clearGroupCache()
                }
            })
            b = builder(scripted)
            assertEquals(listOf("first.example"), labels(b.report(from, to, summaryOnly = true, overview = true)))

            // Exclusions changed while the first read was running: the next report reads from the start.
            real.insertLookups(listOf(lookup(from + 500_000, "second.example", addr = "203.0.113.9")))
            real.insertConnection(db, connection(from + 520_000, "203.0.113.9"))
            assertEquals(listOf("first.example", "second.example"),
                labels(b.report(from, to, summaryOnly = true, overview = true)))
            assertEquals(listOf(0L, 0L), scripted.incremental.toList())
        } finally {
            real.close()
        }
    }
}
