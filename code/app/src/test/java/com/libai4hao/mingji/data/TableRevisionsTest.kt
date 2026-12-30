// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Revision counters and batch marks per thread: a batch belongs to the thread that opened it, so
 * another thread's write moves its revision at once and survives the owner's rollback, and dirty
 * hours of another thread are never swept into a batch that may be discarded.
 */
class TableRevisionsTest {
    private fun onOtherThread(block: () -> Unit) {
        val done = CountDownLatch(1)
        var error: Throwable? = null
        Thread({
            try {
                block()
            } catch (t: Throwable) {
                error = t
            } finally {
                done.countDown()
            }
        }, "revisions-test").start()
        assertTrue("other thread did not finish", done.await(5, TimeUnit.SECONDS))
        error?.let { throw it }
    }

    @Test
    fun `a batch belongs to the thread that opened it`() {
        val revisions = TableRevisions()
        assertTrue(revisions.beginBatch())
        assertTrue(revisions.inBatch())
        revisions.bumpConnections()
        revisions.bumpDaily()
        revisions.bumpData()
        revisions.bumpDns()
        // The owner's writes are held until the batch commits.
        assertEquals(0L, revisions.connectionRevision())
        assertEquals(0L, revisions.dailyRevision())
        assertEquals(0L, revisions.dataRevision())
        assertEquals(0L, revisions.dnsRevision())

        // Another thread's write is not part of the owner's batch: it moves its revision at once.
        var otherInBatch = true
        var otherData = -1L
        onOtherThread {
            otherInBatch = revisions.inBatch()
            revisions.bumpData()
            otherData = revisions.dataRevision()
        }
        assertFalse(otherInBatch)
        assertEquals(1L, otherData)
        assertEquals(1L, revisions.dataRevision())
        assertEquals(0L, revisions.connectionRevision())

        revisions.commitBatch()
        assertEquals(1L, revisions.connectionRevision())
        assertEquals(1L, revisions.dailyRevision())
        assertEquals(2L, revisions.dataRevision())
        assertEquals(1L, revisions.dnsRevision())
        assertFalse(revisions.inBatch())
    }

    @Test
    fun `a discarded batch drops its marks and a nested begin is refused`() {
        val revisions = TableRevisions()
        assertTrue(revisions.beginBatch())
        assertFalse(revisions.beginBatch())
        revisions.bumpData()
        revisions.bumpConnections()
        revisions.bumpDaily()
        revisions.bumpDns()
        revisions.discardBatch()
        assertEquals(0L, revisions.dataRevision())
        assertEquals(0L, revisions.connectionRevision())
        assertEquals(0L, revisions.dailyRevision())
        assertEquals(0L, revisions.dnsRevision())
        assertFalse(revisions.inBatch())

        // After the batch closed, a bump moves its revision at once again.
        revisions.bumpData()
        assertEquals(1L, revisions.dataRevision())
    }

    @Test
    fun `dirty hours held by one thread are not captured by another thread's batch`() {
        val batch = HourDirtyBatch()
        batch.begin()
        assertTrue(batch.isActive())
        assertTrue(batch.hold(1000L, 1000L))

        var activeElsewhere = true
        var heldElsewhere = true
        onOtherThread {
            activeElsewhere = batch.isActive()
            heldElsewhere = batch.hold(2000L, 2000L)
        }
        assertFalse(activeElsewhere)
        assertFalse(heldElsewhere)
        // The owner still holds its own hours until it commits or discards them.
        assertTrue(batch.isActive())
        assertTrue(batch.hold(3000L, 3000L))

        batch.discard()
        assertFalse(batch.isActive())
        var heldAfterDiscard = true
        onOtherThread { heldAfterDiscard = batch.hold(4000L, 4000L) }
        assertFalse(heldAfterDiscard)
    }

    @Test
    fun `another thread cannot discard the owner's held dirty hours`() {
        val batch = HourDirtyBatch()
        batch.begin()
        assertTrue(batch.hold(1000L, 1000L))

        // A late cleanup on another thread leaves the owner's batch and hours alone.
        onOtherThread { batch.discard() }
        assertTrue(batch.isActive())
        assertTrue(batch.hold(2000L, 2000L))

        batch.discard()
        assertFalse(batch.isActive())
    }
}
