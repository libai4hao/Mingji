// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Call parsing also reports the ftrace events lost in the same trace. */
class BinderCallsTest {
    @Test fun lostFtraceEventsAreCountedAlongsideCalls() {
        val stats = message(34, message(2, vint(3, 5) + vint(8, 2)))
        val packet = message(1, message(8, byteArrayOf(1, 2, 3)) + stats)
        val result = BinderCalls.parse(packet, 0L, selected = { _, _ -> false })
        assertEquals(7L, result.ftraceLost)
        assertTrue(result.calls.isEmpty())
    }

    @Test fun lostFtraceEventsUseTheStartAndEndSnapshots() {
        val start = message(34, vint(1, 1) + message(2, vint(3, 4)))
        val end = message(34, vint(1, 2) + message(2, vint(3, 7)))
        val packet = message(1, start + end)
        val result = BinderCalls.parse(packet, 0L, selected = { _, _ -> false })
        assertEquals(3L, result.ftraceLost)
    }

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