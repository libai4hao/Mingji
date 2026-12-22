// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Test

/** Lost ftrace events read from the Perfetto stats packets of a trace. */
class FtraceStatsTest {
    @Test fun aTraceWhoseCpuStatsReportNoLossCountsNone() {
        assertEquals(0L, FtraceStats.lostEvents(trace(cpuStats(cpu = 0, overrun = 0, dropped = 0))))
    }

    @Test fun overrunsAndDroppedEventsOnEveryCpuAreAddedUp() {
        val stats = stats(cpuStats(cpu = 0, overrun = 3, dropped = 1) + cpuStats(cpu = 1, overrun = 0, dropped = 2))
        assertEquals(6L, FtraceStats.lostEvents(trace(stats)))
    }

    @Test fun aCommitOverrunCountsAsLostToo() {
        assertEquals(4L, FtraceStats.lostEvents(trace(stats(cpuStats(cpu = 2, overrun = 1, commitOverrun = 3)))))
    }

    @Test fun otherPacketsAndFieldsDoNotChangeTheCount() {
        val unrelated = message(8, byteArrayOf(1, 2, 3))
        assertEquals(5L, FtraceStats.lostEvents(trace(unrelated + stats(cpuStats(cpu = 3, overrun = 5)))))
    }

    private fun stats(cpuStats: ByteArray) = message(34, cpuStats)

    private fun cpuStats(cpu: Long, overrun: Long = 0, commitOverrun: Long = 0, dropped: Long = 0): ByteArray =
        message(2, listOf(
            vint(1, cpu), vint(3, overrun), vint(4, commitOverrun), vint(8, dropped)
        ).fold(ByteArray(0)) { acc, bytes -> acc + bytes })

    private fun trace(body: ByteArray) = message(1, body)

    private fun vint(field: Int, value: Long) = varint(((field shl 3) or 0).toLong()) + varint(value)

    private fun message(field: Int, body: ByteArray) =
        varint(((field shl 3) or 2).toLong()) + varint(body.size.toLong()) + body

    private fun varint(value: Long): ByteArray {
        var v = value
        val out = ArrayList<Byte>()
        while (true) {
            if (v and 0x7fL.inv() == 0L) { out += v.toByte(); break }
            out += ((v and 0x7f) or 0x80).toByte()
            v = v ushr 7
        }
        return out.toByteArray()
    }
}