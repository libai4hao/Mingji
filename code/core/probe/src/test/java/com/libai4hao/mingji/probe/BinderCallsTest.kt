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

    @Test fun readsCallsAndFindsThemThroughTheProcessTreeInOnePass() {
        // One transaction from tid 100 to process 200, received on server thread 201, with the AIDL slice on that thread.
        val transaction = event(1_000_000, 100, 50, vint(1, 77) + vint(3, 200) + vint(5, 0) + vint(6, 1))
        val received = event(1_000_100, 201, 51, vint(1, 77))
        val slice = event(1_000_200, 201, 3, message(2, "B|201|AIDL::java::IInterface::method::server".toByteArray()))
        val process = message(1, vint(1, 100) + message(3, "com.client".toByteArray()) + vint(5, 10_001))
        val thread = message(2, vint(1, 101) + message(2, "worker".toByteArray()) + vint(3, 100))
        val packet = message(1, message(2, transaction) + message(2, received) + message(2, slice)) + message(2, process + thread)
        val trace = message(1, packet)

        val result = BinderCalls.parse(trace, 0L, selected = { _, _ -> true })
        assertEquals(listOf(BinderCalls.Call(1_000_200, 100, "IInterface", "method")), result.calls)
        assertEquals(ProcessTreeScan.Process(10_001, "com.client"), result.tree.processes[100])
        assertEquals(ProcessTreeScan.Thread(100, "worker"), result.tree.threads[101])
        assertEquals(ProcessTreeScan.parse(trace), result.tree)
    }

    @Test fun aPrintThatDoesNotBeginWithTheSliceMarkerIsNotACall() {
        val transaction = event(1_000_000, 100, 50, vint(1, 77) + vint(3, 200) + vint(5, 0) + vint(6, 1))
        val received = event(1_000_100, 201, 51, vint(1, 77))
        // Same text, but not preceded by "B|tid|": the regex could not match it and the byte check lets it pass by cheaply.
        val print = event(1_000_200, 201, 3, message(2, "X|201|AIDL::java::IInterface::method::server".toByteArray()))
        val trace = message(1, message(1, message(2, transaction) + message(2, received) + message(2, print)))

        val result = BinderCalls.parse(trace, 0L, selected = { _, _ -> true })
        assertTrue(result.calls.isEmpty())
    }

    @Test fun bytesBeyondTheLengthAreNotRead() {
        // A trace with one call, and an earlier, longer trace's tail still in the buffer after it.
        val first = callTrace(ts = 1_000_000, debugId = 77)
        val stale = first + callTrace(ts = 9_000_000, debugId = 78)
        val clean = BinderCalls.parse(first, 0L, selected = { _, _ -> true })
        val bounded = BinderCalls.parse(stale, 0L, selected = { _, _ -> true }, length = first.size)
        assertEquals(clean, bounded)
        // The tail is a real call: reading the whole buffer would pick it up.
        val whole = BinderCalls.parse(stale, 0L, selected = { _, _ -> true })
        assertEquals(clean.calls.size + 1, whole.calls.size)
    }

    /** A complete trace of one call: transaction, receipt, the server's slice and the client's process. */
    private fun callTrace(ts: Long, debugId: Int): ByteArray {
        val transaction = event(ts, 100, 50, vint(1, debugId.toLong()) + vint(3, 200) + vint(5, 0) + vint(6, 1))
        val received = event(ts + 100, 201, 51, vint(1, debugId.toLong()))
        val slice = event(ts + 200, 201, 3, message(2, "B|201|AIDL::java::IInterface::method::server".toByteArray()))
        val process = message(1, vint(1, 100) + message(3, "com.client".toByteArray()) + vint(5, 10_001))
        return message(1, message(1, message(2, transaction) + message(2, received) + message(2, slice)) + message(2, process))
    }

    /** One FtraceEvent: timestamp, thread id, and the event's own message. */
    private fun event(ts: Long, tid: Int, field: Int, body: ByteArray) =
        vint(1, ts) + vint(2, tid.toLong()) + message(field, body)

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