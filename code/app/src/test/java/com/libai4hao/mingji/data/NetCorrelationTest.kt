// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** A contact the monitor keeps seeing as spans is one conversation, with its sockets and bytes. */
class NetCorrelationTest {
    private fun span(t: Long, end: Long, addr: String = ADDRESS, port: Int = 443, sent: Long? = 100) =
        MingjiStore.Connection(t, end, UID, "tcp", addr, port, 1, "bg", true, sent, 10)

    @Test fun aSpanSeenInTheNextPollContinuesTheContact() {
        val merged = NetCorrelation.conversations(listOf(span(0, 60_000), span(60_000, 120_000))).single()
        assertEquals(0L, merged.t)
        assertEquals(120_000L, merged.end)
        assertEquals(2, merged.count)
        assertEquals(200L, merged.sent)
    }

    @Test fun aGapLongerThanAPollStartsAnother() {
        val gap = NetCorrelation.CONTINUATION_MS + 1
        assertEquals(2, NetCorrelation.conversations(listOf(span(0, 60_000), span(60_000 + gap, 200_000))).size)
    }

    @Test fun anotherPortIsAnotherContact() {
        assertEquals(2, NetCorrelation.conversations(listOf(span(0, 60_000), span(60_000, 120_000, port = 8443))).size)
    }

    @Test fun anotherAddressIsAnotherContact() {
        assertEquals(2, NetCorrelation.conversations(listOf(span(0, 60_000), span(60_000, 120_000, addr = "203.0.113.9"))).size)
    }

    @Test fun bytesCountOnlyWhereTheyWereMeasured() {
        val merged = NetCorrelation.conversations(listOf(span(0, 60_000, sent = null), span(60_000, 120_000))).single()
        assertEquals(100L, merged.sent)
        assertEquals(20L, merged.received)
    }

    private companion object {
        const val UID = 10_123
        const val ADDRESS = "198.51.100.7"
    }
}
