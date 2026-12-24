// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A finished trace is read into the tracer's own buffer, kept across sessions: a shorter trace
 * reuses the larger array and only its first bytes count, a longer one replaces it with an array of
 * the size it needs.
 */
class TraceBufferTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun aShorterTraceReusesTheBufferAndLeavesTheEarlierTailBeyondItsLength() {
        val longer = File(temp.root, "longer").apply { writeBytes(ByteArray(10) { (it + 1).toByte() }) }
        val shorter = File(temp.root, "shorter").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val (first, readFirst) = readTraceInto(longer, ByteArray(0))
        assertEquals(10, first.size)
        assertEquals(10, readFirst)
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), first.toList())

        val (second, readSecond) = readTraceInto(shorter, first)
        assertSame("the buffer was replaced even though it had room", first, second)
        assertEquals(3, readSecond)
        assertEquals(listOf<Byte>(1, 2, 3), second.take(readSecond))
        // What the earlier trace left in the buffer beyond the valid length is still there, and is not read.
        assertEquals(listOf<Byte>(4, 5, 6, 7, 8, 9, 10), second.drop(readSecond))
    }

    @Test fun aLongerTraceGetsABufferOfItsOwnSize() {
        val file = File(temp.root, "longer").apply { writeBytes(ByteArray(32) { 7 }) }
        val (buffer, read) = readTraceInto(file, ByteArray(4))
        assertEquals(32, buffer.size)
        assertEquals(32, read)
        assertEquals(List(32) { 7.toByte() }, buffer.toList())
    }

    @Test fun anEmptyFileReadsNothing() {
        val empty = File(temp.root, "empty").apply { writeBytes(ByteArray(0)) }
        val (buffer, read) = readTraceInto(empty, ByteArray(8))
        assertEquals(8, buffer.size)
        assertEquals(0, read)
    }
}