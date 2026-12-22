// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import com.libai4hao.mingji.data.MingjiStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * What the recorder does when the store will not take a batch: what was observed is written on a
 * later try rather than lost, and a store that keeps failing is not asked on every flush.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DomainRecorderTest {
    private val written = ArrayList<List<MingjiStore.Lookup>>()
    private var attempts = 0
    private var refusal: Throwable? = null

    private fun recorder() = DomainRecorder { batch ->
        attempts++
        refusal?.let { throw it }
        written += batch
    }

    private fun DomainRecorder.ask(name: String, uid: Int = 10_000, at: Long = NOW, rcode: Int = 0) =
        add(at, uid, name, 1, listOf("93.184.216.34"), rcode)

    @Test fun whatWasWrittenIsNotWrittenTwice() {
        val recorder = recorder()
        recorder.ask("example.com")
        recorder.flush()
        recorder.flush()
        assertEquals(1, written.size)
        assertEquals(listOf("example.com"), written.single().map { it.domain })
    }

    @Test fun aBatchTheStoreRefusedIsWrittenOnTheNextTry() {
        val recorder = recorder()
        refusal = IllegalStateException("disk full")
        recorder.ask("example.com")
        recorder.flush(now = 0)
        assertTrue(written.isEmpty())

        refusal = null
        recorder.flush(now = RETRY)
        assertEquals(listOf("example.com"), written.single().map { it.domain })
    }

    @Test fun whatCameInMeanwhileIsMergedWithTheRefusedBatch() {
        val recorder = recorder()
        refusal = IllegalStateException("database is locked")
        recorder.ask("example.com", uid = 10_001, at = NOW)
        recorder.flush(now = 0)

        // The same name asked twice more before the store recovers: one row, three lookups.
        recorder.ask("example.com", uid = 10_001, at = NOW + 1_000)
        recorder.ask("example.com", uid = 10_001, at = NOW + 2_000)
        refusal = null
        recorder.flush(now = RETRY)

        val row = written.single().single { it.domain == "example.com" }
        assertEquals(3, row.count)
        assertEquals(NOW, row.t)
        assertEquals(NOW + 2_000, row.end)
    }

    @Test fun aRefusedBatchIsKeptWholeWithWhatElseIsWaiting() {
        val recorder = recorder()
        refusal = IllegalStateException("no space left on device")
        recorder.ask("example.com")
        recorder.ask("example.net")
        recorder.flush(now = 0)

        refusal = null
        recorder.flush(now = RETRY)
        assertEquals(setOf("example.com", "example.net"), written.single().map { it.domain }.toSet())
    }

    @Test fun aStoreThatKeepsFailingIsNotAskedOnEveryFlush() {
        val recorder = recorder()
        refusal = IllegalStateException("read-only database")
        recorder.ask("example.com")
        recorder.flush(now = 0)
        val afterFirst = attempts

        recorder.flush(now = 1_000)
        recorder.flush(now = 2_000)
        assertEquals("a failure is not retried at once", afterFirst, attempts)

        recorder.flush(now = RETRY)
        assertEquals("the wait ends on its own", afterFirst + 1, attempts)
    }

    @Test fun theLastFlushWaitsForNoRetry() {
        val recorder = recorder()
        refusal = IllegalStateException("disk full")
        recorder.ask("example.com")
        recorder.flush(now = 0)
        val afterFirst = attempts

        recorder.flush(now = 1, force = true)
        assertEquals(afterFirst + 1, attempts)
    }

    @Test fun aQueueFullKeepsTheNewestNames() {
        val recorder = recorder()
        val newest = "newest.example"
        repeat(DomainRecorder.MAX_PENDING + 10) { recorder.ask("name$it.example") }
        recorder.ask(newest)
        recorder.flush()

        val stored = written.single().map { it.domain }
        assertEquals(DomainRecorder.MAX_PENDING, stored.size)
        assertTrue("the most recent name is kept", newest in stored)
    }

    @Test fun reverseLookupsAndEmptyNamesAreNotRecorded() {
        val recorder = recorder()
        recorder.ask("")
        recorder.ask("1.0.0.10.in-addr.arpa")
        recorder.flush()
        assertEquals(0, attempts)
    }

    @Test fun repeatsWithinOneFlushAreOneRowWithACount() {
        val recorder = recorder()
        recorder.ask("example.com", at = NOW)
        recorder.ask("example.com", at = NOW + 500)
        recorder.flush()
        val row = written.single().single()
        assertEquals(2, row.count)
        assertEquals(NOW, row.t)
        assertEquals(NOW + 500, row.end)
    }

    @Test fun theLaterAnswerDecidesTheRcodeOfAMergedRow() {
        val recorder = recorder()
        refusal = IllegalStateException("database is locked")
        recorder.ask("example.com", at = NOW, rcode = 3)
        recorder.flush(now = 0)

        recorder.ask("example.com", at = NOW + 1_000, rcode = 0)
        refusal = null
        recorder.flush(now = RETRY)

        val row = written.single().single()
        assertEquals(0, row.rcode)
        assertEquals(2, row.count)
    }

    @Test fun aRefusedBatchCannotPushTheQueuePastItsLimit() {
        val written = ArrayList<List<MingjiStore.Lookup>>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var call = 0
        val recorder = DomainRecorder { batch ->
            call++
            if (call == 1) {
                entered.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                throw IllegalStateException("disk full")
            }
            written += batch
        }
        repeat(DomainRecorder.MAX_PENDING) { recorder.ask("old$it.example", at = NOW) }
        val flushing = Thread { recorder.flush(NOW) }.apply { start() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))

        // The store is stuck writing the old batch while new names fill the queue again.
        repeat(DomainRecorder.MAX_PENDING) { recorder.ask("new$it.example", at = NOW + 1_000) }
        release.countDown()
        flushing.join(5_000)
        assertTrue("flush thread finished", !flushing.isAlive)
        assertEquals(DomainRecorder.DropCounters(fromNewLookups = 0L, fromRefusedBatches = DomainRecorder.MAX_PENDING.toLong()), recorder.dropCounters())

        recorder.flush(RETRY + NOW)
        val stored = written.single()
        assertEquals(DomainRecorder.MAX_PENDING, stored.size)
        assertTrue("only the newer observations stay", stored.all { it.domain.startsWith("new") })
    }

    @Test fun repeatedFailuresDoNotGrowTheQueue() {
        val written = ArrayList<List<MingjiStore.Lookup>>()
        var round = 0
        lateinit var recorder: DomainRecorder
        recorder = DomainRecorder { batch ->
            if (round < 3) {
                // Each refused write has a full queue of fresh names arrive while it is in flight.
                repeat(DomainRecorder.MAX_PENDING) { recorder.ask("round$round-new$it.example", at = NOW + (round + 1) * 1_000L) }
                round++
                throw IllegalStateException("disk full")
            }
            written += batch
        }
        repeat(DomainRecorder.MAX_PENDING) { recorder.ask("seed$it.example", at = NOW) }

        recorder.flush(NOW)
        recorder.flush(NOW + 10_000)
        recorder.flush(NOW + 30_000)
        recorder.flush(NOW + 100_000)

        val stored = written.single()
        assertEquals(DomainRecorder.MAX_PENDING, stored.size)
        assertTrue("the last round's names are what stays", stored.all { it.domain.startsWith("round2-new") })
        val counters = recorder.counters()
        assertEquals(3L * DomainRecorder.MAX_PENDING, counters.droppedFromRequeue)
        assertEquals(3L, counters.writeFailures)
    }

    @Test fun aRequeuedNameMergesBeforeCapacityIsChecked() {
        val written = ArrayList<List<MingjiStore.Lookup>>()
        var first = true
        lateinit var recorder: DomainRecorder
        recorder = DomainRecorder { batch ->
            if (first) {
                first = false
                // The same name is observed again while its old batch is in flight, and the queue fills.
                recorder.add(NOW + 1_000, 10_000, "example.com", 1, listOf("198.51.100.2"), 0)
                recorder.add(NOW + 2_000, 10_000, "example.com", 1, listOf("198.51.100.3"), 0)
                repeat(DomainRecorder.MAX_PENDING) { recorder.ask("filler$it.example", at = NOW + 1_500) }
                throw IllegalStateException("disk full")
            }
            written += batch
        }
        recorder.add(NOW, 10_000, "example.com", 1, listOf("198.51.100.1"), 3)
        recorder.flush(NOW)
        recorder.flush(NOW + 10_000)

        val rows = written.single()
        assertEquals(DomainRecorder.MAX_PENDING, rows.size)
        val row = rows.single { it.domain == "example.com" }
        assertEquals(NOW, row.t)
        assertEquals(NOW + 2_000, row.end)
        assertEquals(3, row.count)
        assertEquals(0, row.rcode)
        assertEquals(listOf("198.51.100.1", "198.51.100.2", "198.51.100.3"), row.answers)
        val counters = recorder.counters()
        assertEquals("the filler evicted by the new observation", 1L, counters.droppedOnAdd)
        assertEquals("the merged name cost no requeue drop", 0L, counters.droppedFromRequeue)
    }

    @Test fun theOldestObservationIsEvictedNotTheOldestKey() {
        val recorder = recorder()
        recorder.ask("hot.example", at = NOW)
        repeat(DomainRecorder.MAX_PENDING - 1) { recorder.ask("cold$it.example", at = NOW + 1_000) }
        // Still the first key inserted, but its latest observation is newer than every cold name.
        recorder.ask("hot.example", at = NOW + 2_000)
        recorder.ask("newest.example", at = NOW + 3_000)
        recorder.flush()

        val stored = written.single().map { it.domain }.toSet()
        assertEquals(DomainRecorder.MAX_PENDING, stored.size)
        assertTrue("the recently observed hot name stays", "hot.example" in stored)
        assertTrue("the newest name stays", "newest.example" in stored)
        assertTrue("the earliest observation is the one evicted", "cold0.example" !in stored)
    }

    @Test fun dropsAreCountedSeparatelyForNewLookupsAndRefusedBatches() {
        val written = ArrayList<List<MingjiStore.Lookup>>()
        var fail = true
        lateinit var recorder: DomainRecorder
        recorder = DomainRecorder { batch ->
            if (fail) {
                fail = false
                repeat(DomainRecorder.MAX_PENDING) { recorder.ask("new$it.example", at = NOW + 1_000) }
                throw IllegalStateException("disk full")
            }
            written += batch
        }
        repeat(DomainRecorder.MAX_PENDING + 10) { recorder.ask("old$it.example", at = NOW) }
        recorder.flush(NOW)
        assertEquals(DomainRecorder.DropCounters(10L, DomainRecorder.MAX_PENDING.toLong()), recorder.dropCounters())
        val cumulative = recorder.counters()
        assertEquals(10L, cumulative.droppedOnAdd)
        assertEquals(DomainRecorder.MAX_PENDING.toLong(), cumulative.droppedFromRequeue)
        assertEquals(1L, cumulative.writeFailures)

        recorder.flush(NOW + 10_000)
        assertEquals("a successful flush clears the window counters", 0L, recorder.dropCounters().total)
        assertEquals("the cumulative counters stay", cumulative, recorder.counters())
    }

    @Test fun concurrentAddsDuringBlockedWriteKeepTheInvariant() {
        val written = ArrayList<List<MingjiStore.Lookup>>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var call = 0
        val recorder = DomainRecorder { batch ->
            call++
            if (call == 1) {
                entered.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                throw IllegalStateException("disk full")
            }
            written += batch
        }
        repeat(DomainRecorder.MAX_PENDING) { recorder.ask("seed$it.example", at = NOW) }
        val flushing = Thread { recorder.flush(NOW) }.apply { start() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))

        val workers = Executors.newFixedThreadPool(4)
        try {
            repeat(4) { worker ->
                workers.execute { repeat(1_500) { recorder.ask("concurrent-$worker-$it.example", at = NOW + 1_000) } }
            }
        } finally {
            workers.shutdown()
            assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS))
        }
        release.countDown()
        flushing.join(5_000)
        assertTrue("flush thread finished", !flushing.isAlive)

        recorder.flush(NOW + 10_000)
        val stored = written.single()
        assertEquals(DomainRecorder.MAX_PENDING, stored.size)
        assertTrue(stored.all { it.domain.startsWith("concurrent-") })
        val counters = recorder.counters()
        assertEquals((6_000 - DomainRecorder.MAX_PENDING).toLong(), counters.droppedOnAdd)
        assertEquals(DomainRecorder.MAX_PENDING.toLong(), counters.droppedFromRequeue)
        assertEquals(1L, counters.writeFailures)
    }

    @Test fun aRefusedBatchNewerThanTheQueueReplacesTheOldestObservations() {
        val written = ArrayList<List<MingjiStore.Lookup>>()
        var fail = true
        lateinit var recorder: DomainRecorder
        recorder = DomainRecorder { batch ->
            if (fail) {
                fail = false
                // The queue fills with older observations while the newer batch is being refused.
                repeat(DomainRecorder.MAX_PENDING) { recorder.ask("held$it.example", at = NOW) }
                throw IllegalStateException("disk full")
            }
            written += batch
        }
        repeat(DomainRecorder.MAX_PENDING) { recorder.ask("batch$it.example", at = NOW + 10_000) }
        recorder.flush(NOW)

        val counters = recorder.counters()
        assertEquals("no new observation was dropped on add", 0L, counters.droppedOnAdd)
        assertEquals("the requeue pushed out the older held rows", DomainRecorder.MAX_PENDING.toLong(), counters.droppedFromRequeue)

        recorder.flush(NOW + 10_000)
        val stored = written.single()
        assertEquals(DomainRecorder.MAX_PENDING, stored.size)
        assertTrue("the newer refused batch survives", stored.all { it.domain.startsWith("batch") })
    }

    @Test fun aMixedRequeueOnAFullQueueKeepsTheNewestAndCountsEveryDropAsRequeue() {
        val written = ArrayList<List<MingjiStore.Lookup>>()
        var fail = true
        lateinit var recorder: DomainRecorder
        recorder = DomainRecorder { batch ->
            if (fail) {
                fail = false
                repeat(DomainRecorder.MAX_PENDING) { recorder.ask("held$it.example", at = NOW + 1_000) }
                throw IllegalStateException("disk full")
            }
            written += batch
        }
        repeat(DomainRecorder.MAX_PENDING) { recorder.ask("batch$it.example", at = NOW + if (it < 2_048) 0 else 2_000) }
        recorder.flush(NOW)

        recorder.flush(NOW + 10_000)
        val stored = written.single()
        assertEquals(DomainRecorder.MAX_PENDING, stored.size)
        val names = stored.map { it.domain }.toSet()
        // The older half of the batch and the oldest half of the held rows make room for the newer half.
        assertTrue((2_048 until DomainRecorder.MAX_PENDING).all { "batch$it.example" in names })
        assertTrue((0 until 2_048).none { "batch$it.example" in names })
        assertTrue((2_048 until DomainRecorder.MAX_PENDING).all { "held$it.example" in names })
        assertTrue((0 until 2_048).none { "held$it.example" in names })
        val counters = recorder.counters()
        assertEquals(0L, counters.droppedOnAdd)
        assertEquals(DomainRecorder.MAX_PENDING.toLong(), counters.droppedFromRequeue)
    }

    private companion object {
        const val NOW = 1_000_000L
        /** Past the first wait after a failure, which is one flush long. */
        const val RETRY = 60_000L
    }
}
