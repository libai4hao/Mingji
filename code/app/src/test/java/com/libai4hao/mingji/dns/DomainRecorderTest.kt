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

    private companion object {
        const val NOW = 1_000_000L
        /** Past the first wait after a failure, which is one flush long. */
        const val RETRY = 60_000L
    }
}
