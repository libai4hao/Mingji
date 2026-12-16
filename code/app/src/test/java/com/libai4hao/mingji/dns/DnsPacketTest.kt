// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsPacketTest {
    @Test fun acceptsMatchingResponseIncludingCaseInsensitiveName() {
        val query = query(id = 0x1234, name = "Example.COM", type = 1, qclass = 1)
        val response = response(query).also { it[13] = 'e'.code.toByte() }
        assertTrue(DnsPacket.isAnswerTo(query, response, response.size))
    }

    @Test fun rejectsDifferentTransactionIdAndWrongFlags() {
        val query = query()
        val wrongId = response(query).also { it[0] = (it[0].toInt() xor 1).toByte() }
        val noQr = response(query).also { put16(it, 2, 0x0180) }
        val queryMarkedAsResponse = query.copyOf().also { put16(it, 2, 0x8000) }
        assertFalse(DnsPacket.isAnswerTo(query, wrongId, wrongId.size))
        assertFalse(DnsPacket.isAnswerTo(query, noQr, noQr.size))
        assertFalse(DnsPacket.isAnswerTo(queryMarkedAsResponse, response(query), response(query).size))
    }

    @Test fun rejectsQuestionNameTypeAndClassMismatch() {
        val query = query(name = "example.com", type = 1, qclass = 1)
        val wrongName = response(query).also { replaceQuestion(it, "example.net", 1, 1) }
        val wrongType = response(query).also { replaceQuestion(it, "example.com", 28, 1) }
        val wrongClass = response(query).also { replaceQuestion(it, "example.com", 1, 3) }
        assertFalse(DnsPacket.isAnswerTo(query, wrongName, wrongName.size))
        assertFalse(DnsPacket.isAnswerTo(query, wrongType, wrongType.size))
        assertFalse(DnsPacket.isAnswerTo(query, wrongClass, wrongClass.size))
    }

    @Test fun rejectsOpcodeAndQuestionCountMismatch() {
        val query = query()
        val wrongOpcode = response(query).also { put16(it, 2, 0x8980) }
        val wrongCount = response(query).also { put16(it, 4, 2) }
        assertFalse(DnsPacket.isAnswerTo(query, wrongOpcode, wrongOpcode.size))
        assertFalse(DnsPacket.isAnswerTo(query, wrongCount, wrongCount.size))
    }

    @Test fun acceptsFailureResponseWithoutQuestionSection() {
        val query = query(name = "example.com", type = 1, qclass = 1)
        // Some resolvers answer SERVFAIL/REFUSED without echoing the question section.
        val servfail = response(query).also { put16(it, 2, 0x8182); put16(it, 4, 0) }
        assertTrue(DnsPacket.isAnswerTo(query, servfail, servfail.size))
        // Without a failure code the answer is not about this query at all.
        val emptyNoError = response(query).also { put16(it, 4, 0) }
        assertFalse(DnsPacket.isAnswerTo(query, emptyNoError, emptyNoError.size))
        val wrongId = servfail.also { put16(it, 0, 0x0001) }
        assertFalse(DnsPacket.isAnswerTo(query, wrongId, wrongId.size))
    }

    @Test fun lengthBoundsTheReceivedDatagram() {
        val query = query()
        val padded = response(query) + ByteArray(32)
        assertTrue(DnsPacket.isAnswerTo(query, padded, query.size))
        assertFalse(DnsPacket.isAnswerTo(query, padded, query.size - 1))
        assertFalse(DnsPacket.isAnswerTo(query, padded, padded.size + 1))
    }

    @Test fun malformedAndZeroQuestionMessagesAreRejected() {
        val query = query()
        val malformed = response(query).also { it[12] = 0xC0.toByte(); it[13] = 0x0C }
        val noQuestion = query.copyOf().also { put16(it, 4, 0) }
        val pointerIntoHeader = response(query).also { it[12] = 0xC0.toByte(); it[13] = 0x04 }
        assertFalse(DnsPacket.isAnswerTo(query, malformed, malformed.size))
        assertFalse(DnsPacket.isAnswerTo(query, pointerIntoHeader, pointerIntoHeader.size))
        assertFalse(DnsPacket.isAnswerTo(noQuestion, response(noQuestion), noQuestion.size))
    }

    @Test fun rejectsNonAsciiWireNameChangesAndOverlongNames() {
        val query = query()
        query[13] = 0xFF.toByte()
        val changedWireName = response(query).also { it[13] = 0xFE.toByte() }
        val longName = query(name = listOf("a".repeat(63), "b".repeat(63), "c".repeat(63), "d".repeat(63)).joinToString("."))
        assertFalse(DnsPacket.isAnswerTo(query, changedWireName, changedWireName.size))
        assertFalse(DnsPacket.isAnswerTo(longName, response(longName), longName.size))
    }

    private fun query(
        id: Int = 0x4A31,
        name: String = "example.com",
        type: Int = 1,
        qclass: Int = 1,
        opcode: Int = 0
    ): ByteArray {
        val encoded = name.split('.').flatMap { label ->
            listOf(label.length.toByte()) + label.toByteArray(Charsets.US_ASCII).toList()
        }.toByteArray() + byteArrayOf(0)
        return ByteArray(12 + encoded.size + 4).also {
            put16(it, 0, id)
            put16(it, 2, opcode shl 11)
            put16(it, 4, 1)
            encoded.copyInto(it, 12)
            put16(it, 12 + encoded.size, type)
            put16(it, 12 + encoded.size + 2, qclass)
        }
    }

    private fun response(query: ByteArray): ByteArray = query.copyOf().also { put16(it, 2, 0x8180) }

    private fun replaceQuestion(message: ByteArray, name: String, type: Int, qclass: Int) {
        val replacement = query(name = name, type = type, qclass = qclass)
        // This helper uses equal-length names in the test cases.
        replacement.copyInto(message, 12, 12, replacement.size)
    }

    private fun put16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }
}
