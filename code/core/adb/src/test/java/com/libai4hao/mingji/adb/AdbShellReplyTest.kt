// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A shell reply is frames of stdout, stderr and one exit code, and anything else is a broken reply. */
class AdbShellReplyTest {
    @Test fun stdoutAndStderrAreJoinedInArrivalOrder() {
        val reply = decodeAdbShellV2(text(1, "total ") + text(2, "warning") + text(1, "0") + exit(0))
        assertEquals("total warning0", reply.output)
        assertEquals(0, reply.exitCode)
    }

    @Test fun theExitCodeIsTakenFromTheLastFrame() {
        assertEquals(7, decodeAdbShellV2(text(1, "busy") + exit(7)).exitCode)
        assertEquals(255, decodeAdbShellV2(exit(255)).exitCode)
    }

    @Test fun anEmptyCommandIsAnEmptySuccessfulReply() {
        assertEquals("", decodeAdbShellV2(exit(0)).output)
        assertEquals("", decodeAdbShellV2(frame(1, ByteArray(0)) + exit(0)).output)
    }

    @Test fun anIdentityAnswerCountsOnlyWhenTheCommandSucceeded() {
        assertEquals(2000, AdbShellResult("2000\n", 0).uid)
        assertNull(AdbShellResult("2000\n", 1).uid)
        assertNull(AdbShellResult("", 0).uid)
        assertNull(AdbShellResult("shell", 0).uid)
        assertNull(AdbShellResult("-1", 0).uid)
    }

    @Test fun aReplyWithoutAnExitFrameIsRejected() {
        assertThrows(IllegalStateException::class.java) { decodeAdbShellV2(byteArrayOf()) }
        assertThrows(IllegalStateException::class.java) { decodeAdbShellV2(text(1, "no exit")) }
    }

    @Test fun aTruncatedHeaderIsRejected() {
        assertThrows(IllegalStateException::class.java) { decodeAdbShellV2(byteArrayOf(1, 2, 3)) }
    }

    @Test fun aLengthBeyondTheReplyIsRejected() {
        val declared = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).put(1).putInt(1_000).array()
        assertThrows(IllegalStateException::class.java) { decodeAdbShellV2(declared + text(1, "x")) }
    }

    @Test fun anUnknownStreamIsRejected() {
        assertThrows(IllegalStateException::class.java) { decodeAdbShellV2(frame(4, "?".toByteArray()) + exit(0)) }
    }

    @Test fun anExitFrameWithMoreToComeIsRejected() {
        assertThrows(IllegalStateException::class.java) { decodeAdbShellV2(exit(0) + text(1, "late")) }
    }

    private fun frame(stream: Int, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(5 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(stream.toByte()).putInt(payload.size).put(payload).array()

    private fun text(stream: Int, value: String): ByteArray = frame(stream, value.toByteArray())

    private fun exit(code: Int): ByteArray = frame(3, byteArrayOf(code.toByte()))
}
