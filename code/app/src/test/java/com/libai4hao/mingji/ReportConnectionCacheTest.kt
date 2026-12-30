// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.data.AccessRules
import com.libai4hao.mingji.data.MingjiStorage
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.ReportBuilder
import com.libai4hao.mingji.probe.MonitoringExclusions
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A report rebuild reuses the merged conversations of a window while the store's connection
 * revision is unchanged; a new connection (a new revision) or a cleared builder cache reads them
 * again, a live window whose end moves forward reuses a cache that already covered the newest
 * connection, and a store that cannot name a revision is read every time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReportConnectionCacheTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val rules by lazy { AccessRules.load(context) }
    private val appUid = 10100
    private val appPkg = "com.example.app"
    private val from = 1_700_000_000_000L
    private val to = from + 10 * 60_000L

    private fun connection(t: Long, addr: String = "93.184.216.34") =
        MingjiStore.Connection(t, t + 1_000, appUid, "tcp", addr, 443, 1, "fg", true, 1_000, 500, 0)

    private class CountingStorage(private val real: FakeMingjiStorage, var revision: Long) : MingjiStorage by real {
        var reads = 0
        override fun connectionsRevision(): Long = revision
        override fun forEachConnection(from: Long, to: Long, uid: Int?, each: (MingjiStore.Connection) -> Unit) {
            reads++
            real.forEachConnection(from, to, uid, each)
        }
    }

    private fun builder(store: MingjiStorage) = ReportBuilder(
        store, rules, excludedUid = 10999,
        ownerOf = { uid, _ -> if (uid == appUid) appPkg else null }
    )

    @Test
    fun `merged conversations are reused until the connection revision or cache changes`() {
        val fake = FakeMingjiStorage()
        // Two connections far enough apart not to merge into one conversation.
        fake.connectionRows += connection(from + 10_000)
        fake.connectionRows += connection(from + 200_000, "203.0.113.9")
        val store = CountingStorage(fake, revision = 1L)
        val builder = builder(store)

        val first = builder.report(from, to)
        val second = builder.report(from, to)
        assertEquals(1, store.reads)
        assertEquals(first.apps, second.apps)
        assertEquals(2, first.apps.single().destinations)

        fake.connectionRows += connection(from + 300_000, "198.51.100.7")
        store.revision = 2L
        val third = builder.report(from, to)
        assertEquals(2, store.reads)
        assertEquals(3, third.apps.single().destinations)

        builder.clearGroupCache()
        builder.report(from, to)
        assertEquals(3, store.reads)
    }

    @Test
    fun `a live window moving its end forward reuses the merge while the revision is unchanged`() {
        val fake = FakeMingjiStorage()
        fake.connectionRows += connection(from + 10_000)
        fake.connectionRows += connection(from + 200_000, "203.0.113.9")
        val store = CountingStorage(fake, revision = 1L)
        val builder = builder(store)

        val first = builder.report(from, to)
        // The same start with a later end, up to and past the newest stored connection: same rows.
        val second = builder.report(from, to + 5 * 60_000L)
        val third = builder.report(from, to + 60 * 60_000L)
        assertEquals(1, store.reads)
        assertEquals(first.apps, second.apps)
        assertEquals(first.apps, third.apps)
        assertEquals(2, third.apps.single().destinations)

        // A new connection bumps the revision, so the extended window reads again.
        fake.connectionRows += connection(from + 300_000, "198.51.100.7")
        store.revision = 2L
        val fourth = builder.report(from, to + 60 * 60_000L)
        assertEquals(2, store.reads)
        assertEquals(3, fourth.apps.single().destinations)

        // A window ending before the newest stored connection cannot reuse its shorter snapshot.
        val shortEnd = from + 100_000L
        builder.report(from, shortEnd)
        builder.report(from, shortEnd + 60_000L)
        assertEquals(4, store.reads)
    }

    @Test
    fun `a store without a connection revision is read on every report`() {
        val fake = FakeMingjiStorage()
        fake.connectionRows += connection(from + 10_000)
        val store = CountingStorage(fake, revision = Long.MIN_VALUE)
        val builder = builder(store)
        builder.report(from, to)
        builder.report(from, to)
        assertEquals(2, store.reads)
    }

    @Test
    fun `the store bumps its connection revision on insert and prune`() {
        val store = MingjiStore(context, MutableStateFlow(MonitoringExclusions()))
        try {
            val db = store.writableDatabase
            val start = store.connectionsRevision()
            val t = 1_700_000_100_000L
            store.insertConnection(db, connection(t))
            val inserted = store.connectionsRevision()
            assertTrue(inserted != start)
            store.prune(t + 1)
            assertTrue(store.connectionsRevision() != inserted)
            assertTrue(store.connections(from, to).isEmpty())

            // A write batch moves the revision only once it commits; a rolled-back page moves it not at all.
            val beforeBatch = store.connectionsRevision()
            val failed = runCatching {
                store.writeBatch(db) {
                    store.insertConnection(db, connection(t + 2_000))
                    error("roll back")
                }
            }.isFailure
            assertTrue(failed)
            assertTrue(store.connectionsRevision() == beforeBatch)
            store.writeBatch(db) {
                store.insertConnection(db, connection(t + 2_000))
                assertTrue(store.connectionsRevision() == beforeBatch)
            }
            assertTrue(store.connectionsRevision() != beforeBatch)
        } finally {
            store.close()
        }
    }
}