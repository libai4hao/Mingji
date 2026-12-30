// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import java.util.concurrent.atomic.AtomicLong

/**
 * Revision counters of the tables reports read, and the bookkeeping for [MingjiStore.writeBatch].
 *
 * A batch belongs to the thread that opened it: a write from another thread is never part of it and
 * moves the counter at once, so a batch that rolls back cannot swallow another thread's change.
 * The owner's writes only set a flag; [commitBatch] moves the counters after the transaction ends,
 * so a reader that sees a new revision also sees the new rows.
 */
internal class TableRevisions {
    private class Batch {
        var connections = false
        var daily = false
        var data = false
        var dns = false
    }

    private val connection = AtomicLong(0)
    private val daily = AtomicLong(0)
    private val data = AtomicLong(0)
    private val dns = AtomicLong(0)
    private val batch = ThreadLocal<Batch>()

    fun connectionRevision(): Long = connection.get()
    fun dailyRevision(): Long = daily.get()
    fun dataRevision(): Long = data.get()
    fun dnsRevision(): Long = dns.get()

    /** Whether the calling thread has a batch open; another thread's batch does not count. */
    fun inBatch(): Boolean = batch.get() != null

    /** Opens a batch for the calling thread; false, changing nothing, when this thread already has one open. */
    fun beginBatch(): Boolean {
        if (batch.get() != null) return false
        batch.set(Batch())
        return true
    }

    /** Moves the counters the owner's writes marked; called after the batch's transaction committed. */
    fun commitBatch() {
        val b = batch.get() ?: return
        batch.remove()
        if (b.connections) connection.incrementAndGet()
        if (b.daily) daily.incrementAndGet()
        if (b.data) data.incrementAndGet()
        if (b.dns) dns.incrementAndGet()
    }

    /** Drops the owner's marks without moving any counter (the batch failed and rolled back). */
    fun discardBatch() {
        batch.remove()
    }

    fun bumpConnections() {
        val b = batch.get()
        if (b != null) b.connections = true else connection.incrementAndGet()
    }

    fun bumpDaily() {
        val b = batch.get()
        if (b != null) b.daily = true else daily.incrementAndGet()
    }

    fun bumpData() {
        val b = batch.get()
        if (b != null) b.data = true else data.incrementAndGet()
    }

    fun bumpDns() {
        val b = batch.get()
        if (b != null) b.dns = true else dns.incrementAndGet()
    }
}
