// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The DNS-over-TCP endpoint the VPN runs against the local kernel, driven segment by segment with a
 * clock the test moves: no device and no real socket.
 */
class DnsTcpTest {
    private var now = 1_000L
    private val sent = ArrayList<ByteArray>()
    private val queries = ArrayList<Pair<ByteArray, (ByteArray?) -> Unit>>()
    private lateinit var tcp: DnsTcp

    private fun endpoint(): DnsTcp =
        DnsTcp({ now }, { sent += it }, { _, message, complete -> queries += message to complete })
            .also { tcp = it }

    @Test fun aNewConnectionWakesTheTickerAndReportsItselfAlive() {
        var wakes = 0
        val endpoint = DnsTcp({ now }, { sent += it }, { _, _, _ -> }, onActive = { wakes++ })
        assertFalse(endpoint.hasConnections())
        endpoint.receive(segment(SYN, seq = 1_000))
        assertEquals(1, wakes)
        assertTrue(endpoint.hasConnections())
    }

    @Test fun answersSynAndCarriesTheQuery() {
        endpoint()
        tcp.receive(segment(SYN, seq = 1_000))
        val synAck = last()
        assertEquals(SYN or ACK, synAck.flags)
        assertEquals(CLIENT_PORT, synAck.dstPort)
        assertEquals(CLIENT, synAck.dst)
        assertEquals(1_001, synAck.ack)
        assertTrue(synAck.payload.isEmpty())

        tcp.receive(segment(ACK, seq = 1_001, ack = synAck.seq + 1))
        assertTrue(queries.isEmpty())

        val query = message(1)
        tcp.receive(segment(ACK, seq = 1_001, ack = synAck.seq + 1, payload = frame(query)))
        assertEquals(1, queries.size)
        assertArrayEquals(query, queries[0].first)
        assertEquals(ACK, last().flags)
        assertEquals(1_001 + frame(query).size, last().ack)
    }

    @Test fun reassemblesOneMessageSplitAcrossSegments() {
        endpoint()
        val synAck = connect()
        val query = message(2)
        val framed = frame(query)
        var seq = 1_001
        // The length prefix itself arrives a byte at a time.
        for (part in listOf(framed.copyOfRange(0, 1), framed.copyOfRange(1, 5), framed.copyOfRange(5, framed.size))) {
            tcp.receive(segment(ACK, seq = seq, ack = synAck.seq + 1, payload = part))
            seq += part.size
        }
        assertEquals(1, queries.size)
        assertArrayEquals(query, queries[0].first)
        assertEquals(seq, last().ack)
    }

    @Test fun answersSeveralQueriesFromOneSegmentOneAfterAnother() {
        endpoint()
        val synAck = connect()
        val first = message(3)
        val second = message(4)
        tcp.receive(segment(ACK, seq = 1_001, ack = synAck.seq + 1, payload = frame(first) + frame(second)))
        assertEquals(2, queries.size)

        val before = sent.size
        queries[1].second(reply(4))
        assertEquals(before + 1, sent.size)
        val sentSecond = last()
        assertEquals(ACK or PSH, sentSecond.flags)
        assertArrayEquals(frame(reply(4)), sentSecond.payload)

        // The next reply waits for the first to be acknowledged: one segment outstanding at a time.
        queries[0].second(reply(3))
        assertEquals(before + 1, sent.size)
        tcp.receive(segment(ACK, seq = 1_001 + frame(first).size + frame(second).size,
            ack = sentSecond.seq + sentSecond.payload.size))
        assertEquals(before + 2, sent.size)
        assertArrayEquals(frame(reply(3)), last().payload)
    }

    @Test fun retransmitsThenResets() {
        endpoint()
        tcp.receive(segment(SYN, seq = 1_000))
        val first = last()
        assertEquals(1, sent.size)

        now += 499
        tcp.tick()
        assertEquals(1, sent.size)
        now += 1
        tcp.tick()
        assertEquals(2, sent.size)
        assertEquals(first.seq, last().seq)
        assertEquals(SYN or ACK, last().flags)

        repeat(6) { now += 500; tcp.tick() }
        assertEquals(RST or ACK, last().flags)
        assertEquals(8, sent.size)

        // The connection is gone: anything else is answered with a reset.
        tcp.receive(segment(ACK, seq = 1_001, ack = 0))
        assertEquals(RST, last().flags)
    }

    @Test fun zeroWindowHoldsAnswersUntilItOpens() {
        endpoint()
        val synAck = connect()
        val query = message(5)
        tcp.receive(segment(ACK, seq = 1_001, ack = synAck.seq + 1, window = 0, payload = frame(query)))
        assertEquals(1, queries.size)

        val before = sent.size
        queries[0].second(reply(5))
        assertEquals(before, sent.size)

        tcp.receive(segment(ACK, seq = 1_001 + frame(query).size, ack = synAck.seq + 1))
        assertEquals(before + 1, sent.size)
        assertArrayEquals(frame(reply(5)), last().payload)
    }

    @Test fun sendsAnAnswerInWindowsizedSegments() {
        endpoint()
        val synAck = connect(window = 100)
        val query = message(6)
        tcp.receive(segment(ACK, seq = 1_001, ack = synAck.seq + 1, window = 100, payload = frame(query)))
        val answer = reply(6, size = 300)
        queries[0].second(answer)

        val framed = frame(answer)
        val received = ArrayList<Byte>()
        val seq = 1_001 + frame(query).size
        while (received.size < framed.size) {
            val chunk = last()
            assertEquals(minOf(100, framed.size - received.size), chunk.payload.size)
            received += chunk.payload.toList()
            if (received.size < framed.size) {
                tcp.receive(segment(ACK, seq = seq, ack = chunk.seq + chunk.payload.size, window = 100))
            }
        }
        assertArrayEquals(framed, received.toByteArray())
    }

    @Test fun closesAfterThePeerFinishesAndItsAnswerIsSent() {
        endpoint()
        val synAck = connect()
        val query = message(7)
        val framed = frame(query)
        tcp.receive(segment(ACK or FIN, seq = 1_001, ack = synAck.seq + 1, payload = framed))
        assertEquals(1, queries.size)
        assertEquals(1_001 + framed.size + 1, last().ack)

        queries[0].second(reply(7))
        val answer = last()
        assertEquals(ACK or PSH, answer.flags)

        tcp.receive(segment(ACK, seq = 1_001 + framed.size + 1, ack = answer.seq + answer.payload.size))
        val fin = last()
        assertEquals(ACK or FIN, fin.flags)

        tcp.receive(segment(ACK, seq = 1_001 + framed.size + 2, ack = fin.seq + 1))
        tcp.receive(segment(ACK, seq = 1_001 + framed.size + 2, ack = fin.seq + 1))
        assertEquals(RST, last().flags)
    }

    @Test fun resetFromThePeerEndsTheConnection() {
        endpoint()
        val synAck = connect()
        tcp.receive(segment(RST, seq = 1_001, ack = synAck.seq + 1))
        val before = sent.size
        tcp.receive(segment(ACK, seq = 1_001, ack = synAck.seq + 1, payload = frame(message(8))))
        assertEquals(before + 1, sent.size)
        assertEquals(RST, last().flags)
        assertTrue(queries.isEmpty())
    }

    @Test fun anIdleConnectionIsRecycled() {
        endpoint()
        connect()
        now += 29_999
        tcp.tick()
        assertEquals(SYN or ACK, last().flags)

        now += 1
        tcp.tick()
        assertEquals(RST or ACK, last().flags)
        val before = sent.size
        tcp.receive(segment(ACK, seq = 1_001, ack = 0))
        assertEquals(before + 1, sent.size)
        assertEquals(RST, last().flags)
    }

    @Test fun refusesConnectionsBeyondTheLimit() {
        endpoint()
        repeat(64) { index -> tcp.receive(segment(SYN, seq = 1_000, port = 4_000 + index)) }
        assertEquals(64, sent.size)
        assertEquals(SYN or ACK, last().flags)

        tcp.receive(segment(SYN, seq = 1_000, port = 5_000))
        assertEquals(64, sent.size)
    }

    @Test fun resetsAConnectionPastItsQueryLimit() {
        endpoint()
        val synAck = connect()
        val frames = (1..9).map { frame(message(it)) }.reduce { all, next -> all + next }
        tcp.receive(segment(ACK, seq = 1_001, ack = synAck.seq + 1, payload = frames))
        assertEquals(8, queries.size)
        assertEquals(RST or ACK, last().flags)
    }

    @Test fun answersServfailWhenTheQueryCouldNotBeForwarded() {
        endpoint()
        val synAck = connect()
        tcp.receive(segment(ACK, seq = 1_001, ack = synAck.seq + 1, payload = frame(message(9))))
        queries[0].second(null)
        val framed = last().payload
        val answer = DnsPacket.readMessage(framed.copyOfRange(2, framed.size))
        assertEquals(2, answer?.rcode)
    }

    private fun connect(window: Int = 65_535, mss: Int = 536): DnsPacket.TcpSegment {
        tcp.receive(segment(SYN, seq = 1_000, window = window, mss = mss))
        val synAck = last()
        tcp.receive(segment(ACK, seq = 1_001, ack = synAck.seq + 1, window = window, mss = mss))
        return synAck
    }

    private fun segment(
        flags: Int, seq: Int, ack: Int = 0, window: Int = 65_535, mss: Int = 536,
        payload: ByteArray = EMPTY, port: Int = CLIENT_PORT
    ) = DnsPacket.TcpSegment(CLIENT, port, DNS, 53, seq, ack, flags, window, mss, payload)

    private fun packet(at: Int) = DnsPacket.readTcp4(sent[at], sent[at].size)!!
    private fun last() = packet(sent.size - 1)

    /** A DNS message, header only: the endpoint does not read inside it. */
    private fun message(id: Int): ByteArray = ByteArray(12).also {
        put16(it, 0, id)
        put16(it, 2, 0x0100)
    }

    private fun reply(id: Int, size: Int = 12): ByteArray = ByteArray(size).also {
        put16(it, 0, id)
        put16(it, 2, 0x8180)
    }

    /** A DNS message as it travels over TCP: a two byte length, then the message. */
    private fun frame(message: ByteArray): ByteArray = ByteArray(message.size + 2).also {
        it[0] = (message.size ushr 8).toByte()
        it[1] = message.size.toByte()
        message.copyInto(it, 2)
    }

    private fun put16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }

    private companion object {
        const val CLIENT = 0x0A00000A
        const val CLIENT_PORT = 4_000
        const val DNS = 0x0AD7AD02
        const val FIN = 1
        const val SYN = 2
        const val RST = 4
        const val PSH = 8
        const val ACK = 16
        val EMPTY = ByteArray(0)
    }
}
