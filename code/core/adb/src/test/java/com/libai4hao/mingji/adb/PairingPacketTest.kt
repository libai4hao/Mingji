// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The bytes the pairing client puts on the wire and the bytes it accepts back. */
class PairingPacketTest {
    @Test
    fun aHeaderTheProtocolAllowsNamesItsTypeAndLength() {
        assertEquals(1.toByte() to 100, pairingPacket(header(version = 1, type = 1, size = 100)))
    }

    @Test
    fun anotherHeaderVersionIsNotTaken() {
        assertNull(pairingPacket(header(version = 2, type = 1, size = 100)))
    }

    @Test
    fun aLengthOutsideTheProtocolIsNotTaken() {
        assertNull(pairingPacket(header(version = 1, type = 0, size = 0)))
        assertNull(pairingPacket(header(version = 1, type = 0, size = -1)))
        assertNull(pairingPacket(header(version = 1, type = 0, size = 16385)))
        assertEquals(0.toByte() to 16384, pairingPacket(header(version = 1, type = 0, size = 16384)))
    }

    @Test
    fun aHeaderShorterThanSixBytesIsNotTaken() {
        assertNull(pairingPacket(ByteArray(5)))
    }

    @Test
    fun thePeerInfoCarriesTheKeyAfterItsTypeByte() {
        val key = ByteArray(600) { (it % 251).toByte() }
        val peerInfo = pairingPeerInfo(key)
        assertEquals(8192, peerInfo.size)
        assertEquals(0.toByte(), peerInfo[0])
        assertArrayEquals(key, peerInfo.copyOfRange(1, 1 + key.size))
        assertEquals(0.toByte(), peerInfo[1 + key.size])
    }

    @Test
    fun aKeyLongerThanTheRoomLeftIsCutToFit() {
        val key = ByteArray(9000) { it.toByte() }
        val peerInfo = pairingPeerInfo(key)
        assertEquals(8192, peerInfo.size)
        assertArrayEquals(key.copyOfRange(0, 8191), peerInfo.copyOfRange(1, peerInfo.size))
    }

    @Test
    fun thePeerInfoThisClientSendsIsAccepted() {
        val key = ByteArray(600) { (it % 251 + 1).toByte() }

        assertTrue(isPairingPeerInfo(pairingPeerInfo(key)))
    }

    @Test
    fun aPeerInfoOfAnotherSizeIsNotTaken() {
        assertFalse(isPairingPeerInfo(ByteArray(8191).also { it[1] = 7 }))
        assertFalse(isPairingPeerInfo(ByteArray(8193).also { it[1] = 7 }))
    }

    @Test
    fun aPeerInfoNamingAnotherKeyTypeIsNotTaken() {
        val peerInfo = ByteArray(8192).also { it[1] = 7 }
        peerInfo[0] = 1

        assertFalse(isPairingPeerInfo(peerInfo))
    }

    @Test
    fun aPeerInfoWithoutAKeyIsNotTaken() {
        assertFalse(isPairingPeerInfo(ByteArray(8192)))
    }

    private fun header(version: Byte, type: Byte, size: Int): ByteArray =
        ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN).put(version).put(type).putInt(size).array()
}
