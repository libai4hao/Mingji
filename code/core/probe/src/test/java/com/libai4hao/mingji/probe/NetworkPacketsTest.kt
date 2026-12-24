// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading the network packet trace: bytes per uid and port, split by direction, with packet times. */
class NetworkPacketsTest {
    @Test fun anOutgoingPacketIsCountedWithItsPlaceInTime() {
        val result = NetworkPackets.parse(trace(event(ts = 5_000, direction = 2, length = 100)), watermarkNs = 0)
        val bytes = result.flows.getValue(NetworkPackets.Flow(10_123, "tcp", 40_000, 443))
        assertEquals(100, bytes.sent)
        assertEquals(0, bytes.received)
        assertEquals(listOf(5_000L to 100L), bytes.sentAt)
        assertEquals(5_000, result.watermarkNs)
    }

    @Test fun anIncomingPacketCountsAsReceivedOnly() {
        val result = NetworkPackets.parse(trace(event(ts = 5_000, direction = 1, length = 40)), watermarkNs = 0)
        val bytes = result.flows.getValue(NetworkPackets.Flow(10_123, "tcp", 40_000, 443))
        assertEquals(0, bytes.sent)
        assertEquals(40, bytes.received)
        assertTrue(bytes.sentAt.isEmpty())
    }

    @Test fun packetsAlreadyCountedAreSkipped() {
        val result = NetworkPackets.parse(trace(event(ts = 5_000)), watermarkNs = 5_000)
        assertTrue(result.flows.isEmpty())
        assertEquals(5_000, result.watermarkNs)
    }

    @Test fun aBundleSumsItsPacketLengthsWhenItsTotalIsMissing() {
        val result = NetworkPackets.parse(trace(bundle(ts = 7_000, lengths = listOf(50, 70))), watermarkNs = 0)
        val bytes = result.flows.getValue(NetworkPackets.Flow(10_123, "tcp", 40_000, 443))
        assertEquals(120, bytes.sent)
        assertEquals(listOf(7_000L to 120L), bytes.sentAt)
    }

    @Test fun aBundleUsesItsTotalWhenItHasOne() {
        val result = NetworkPackets.parse(trace(bundle(ts = 7_000, lengths = listOf(50, 70), total = 300)), watermarkNs = 0)
        assertEquals(300, result.flows.getValue(NetworkPackets.Flow(10_123, "tcp", 40_000, 443)).sent)
    }

    @Test fun aBundleWithoutAContextIsDropped() {
        // A bundle with packet lengths but no context to attribute them to.
        val body = message(92, message(4, packed(listOf(50, 70))))
        val result = NetworkPackets.parse(trace(packet(ts = 7_000, body = body)), watermarkNs = 0)
        assertTrue(result.flows.isEmpty())
        // The packet was still seen, so the next read does not look at it again.
        assertEquals(7_000, result.watermarkNs)
    }

    @Test fun aProtocolThatIsNeitherTcpNorUdpIsDropped() {
        val result = NetworkPackets.parse(trace(event(ts = 5_000, proto = 1)), watermarkNs = 0)
        assertTrue(result.flows.isEmpty())
        assertEquals(5_000, result.watermarkNs)
    }

    @Test fun udpKeepsItsOwnName() {
        val result = NetworkPackets.parse(trace(event(ts = 5_000, proto = 17)), watermarkNs = 0)
        assertTrue(result.flows.keys.single() in setOf(NetworkPackets.Flow(10_123, "udp", 40_000, 443)))
    }

    @Test fun bytesBeyondTheLengthAreNotRead() {
        val first = trace(event(ts = 5_000, direction = 2, length = 100))
        val stale = first + trace(event(ts = 9_000, direction = 1, length = 7))
        val clean = NetworkPackets.parse(first, watermarkNs = 0)
        val bounded = NetworkPackets.parse(stale, watermarkNs = 0, length = first.size)
        assertEquals(clean.watermarkNs, bounded.watermarkNs)
        assertEquals(clean.flows.keys, bounded.flows.keys)
        val bytes = bounded.flows.getValue(NetworkPackets.Flow(10_123, "tcp", 40_000, 443))
        assertEquals(100, bytes.sent)
        assertEquals(0, bytes.received)
        // The tail is a real packet: reading the whole buffer would count it.
        val whole = NetworkPackets.parse(stale, watermarkNs = 0)
        assertEquals(9_000, whole.watermarkNs)
        assertEquals(7, whole.flows.getValue(NetworkPackets.Flow(10_123, "tcp", 40_000, 443)).received)
    }

    // A TracePacket inside a Trace, as the trace config writes them.

    private fun event(ts: Long, direction: Long = 2, length: Long = 0, proto: Long = 6): ByteArray = packet(ts,
        message(88, body(direction = direction, length = length, proto = proto)))

    private fun bundle(ts: Long, lengths: List<Long>, total: Long? = null): ByteArray {
        val parts = mutableListOf(message(2, body(direction = 2, length = 0)), message(4, packed(lengths)))
        if (total != null) parts += vint(7, total)
        return packet(ts, message(92, concat(parts)))
    }

    private fun body(direction: Long, length: Long, proto: Long = 6) = concat(listOf(
        vint(1, direction), vint(3, length), vint(4, 10_123), vint(6, proto), vint(8, 40_000), vint(9, 443)
    ))

    private fun packet(ts: Long, body: ByteArray) = concat(listOf(vint(8, ts), body))
    private fun trace(packet: ByteArray) = message(1, packet)

    private fun concat(parts: List<ByteArray>) = parts.fold(ByteArray(0)) { acc, bytes -> acc + bytes }

    private fun packed(values: List<Long>) = concat(values.map(::varint))

    private fun vint(field: Int, value: Long) = varint(((field shl 3) or 0).toLong()) + varint(value)
    private fun message(field: Int, body: ByteArray) = varint(((field shl 3) or 2).toLong()) + varint(body.size.toLong()) + body

    private fun varint(value: Long): ByteArray {
        var v = value
        val out = ArrayList<Byte>()
        while (true) {
            val b = (v and 0x7F).toInt()
            v = v ushr 7
            if (v == 0L) return (out + b.toByte()).toByteArray()
            out += (b or 0x80).toByte()
        }
    }
}
