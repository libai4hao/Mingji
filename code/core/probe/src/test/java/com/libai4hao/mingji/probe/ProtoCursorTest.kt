// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProtoCursorTest {
    @Test fun readsVarintAndLengthDelimitedFields() {
        val bytes = varintField(1, 300) + lengthField(2, "hi".toByteArray())
        val cursor = ProtoCursor(bytes, 0, bytes.size)
        assertTrue(cursor.next())
        assertEquals(1, cursor.field)
        assertFalse(cursor.isMessage)
        assertEquals(300L, cursor.value)
        assertTrue(cursor.next())
        assertEquals(2, cursor.field)
        assertTrue(cursor.isMessage)
        assertEquals("hi", cursor.text())
        assertFalse(cursor.next())
    }

    @Test fun rejectsVarintCutShort() {
        // Field 1, wire type 0, then a continuation byte with nothing after it.
        assertRejects(byteArrayOf(0x08, 0x80.toByte()))
    }

    @Test fun rejectsLengthPastTheEnd() {
        // Field 1, wire type 2, length 5, one byte of payload.
        assertRejects(byteArrayOf(0x0A, 0x05, 0x41))
    }

    @Test fun rejectsOversizedVarint() {
        val bytes = ByteArray(12) { 0x80.toByte() }
        assertRejects(bytes)
    }

    @Test fun sumsAPackedRepeatedField() {
        val payload = byteArrayOf(10, 20, 30)
        val bytes = lengthField(4, payload)
        val cursor = ProtoCursor(bytes, 0, bytes.size)
        assertTrue(cursor.next())
        assertEquals(60L, cursor.sumPacked())
    }

    @Test fun walksFtraceEventsInsideATrace() {
        val event = varintField(1, 1_000) + varintField(2, 42)
        val bundle = lengthField(2, event)
        val packet = lengthField(1, bundle)
        val trace = lengthField(1, packet)

        val seen = ArrayList<Pair<Long, Int>>()
        ProtoCursor.forEachFtraceEvent(trace) { cursor ->
            var ts = 0L
            var tid = 0
            while (cursor.next()) when (cursor.field) {
                1 -> ts = cursor.value
                2 -> tid = cursor.value.toInt()
            }
            seen += ts to tid
        }
        assertEquals(listOf(1_000L to 42), seen)
    }

    @Test fun keepsChildReadsInsideTheMessage() {
        // Two messages in a row: reading past the first one must stop at its end, not run into the second.
        val bytes = lengthField(1, byteArrayOf(0x08, 0x01)) + lengthField(1, byteArrayOf(0x08, 0x02))
        val cursor = ProtoCursor(bytes, 0, bytes.size)
        assertTrue(cursor.next())
        val first = cursor.child()
        assertTrue(first.next())
        assertEquals(1L, first.value)
        assertFalse(first.next())
    }

    @Test fun comparesAPrefixOnTheBytes() {
        val bytes = lengthField(1, "B|201|AIDL".toByteArray()) + lengthField(1, "b|201".toByteArray()) +
            lengthField(1, "B".toByteArray()) + lengthField(1, ByteArray(0))
        val cursor = ProtoCursor(bytes, 0, bytes.size)
        assertTrue(cursor.next()); assertTrue(cursor.startsWith("B|"))
        assertTrue(cursor.next()); assertFalse(cursor.startsWith("B|"))
        assertTrue(cursor.next()); assertFalse(cursor.startsWith("B|"))
        assertTrue(cursor.next()); assertFalse(cursor.startsWith("B|"))
        assertTrue(cursor.startsWith(""))            // an empty prefix matches, even an empty message
        assertFalse(cursor.next())
    }

    private fun assertRejects(bytes: ByteArray) {
        val cursor = ProtoCursor(bytes, 0, bytes.size)
        try {
            while (cursor.next()) { /* read to the end; the malformed field throws */ }
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun varint(value: Int): ByteArray {
        var current = value
        val out = ArrayList<Byte>()
        do {
            val part = current and 0x7f
            current = current ushr 7
            out += if (current == 0) part.toByte() else (part or 0x80).toByte()
        } while (current != 0)
        return out.toByteArray()
    }

    private fun tag(field: Int, type: Int) = varint((field shl 3) or type)

    private fun varintField(field: Int, value: Int) = tag(field, 0) + varint(value)

    private fun lengthField(field: Int, body: ByteArray) = tag(field, 2) + varint(body.size) + body
}
