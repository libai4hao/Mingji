// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.util

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpoolCryptoTest {
    private val pair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    @Test fun aSealedEventOpensUnderTheSegmentKey() {
        val aes = ByteArray(32) { it.toByte() }
        val plain = "{\"kind\":\"access\",\"op\":\"CAMERA\"}\n".toByteArray()
        val sealed = SpoolCrypto.seal(aes, 7, plain)
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("CAMERA"))
        assertArrayEquals(plain, SpoolCrypto.open(aes, 7, sealed))
    }

    @Test fun aSegmentKeyTravelsWrappedInThePublicKey() {
        val aes = ByteArray(32) { (it * 3).toByte() }
        val wrapped = SpoolCrypto.wrap(pair.public, aes)
        assertFalse(Base64.getEncoder().encodeToString(wrapped).contains(Base64.getEncoder().encodeToString(aes)))
        assertArrayEquals(aes, SpoolCrypto.unwrap(pair.private, wrapped))
    }

    @Test(expected = AEADBadTagException::class)
    fun anEventMovedToAnotherSequenceDoesNotOpen() {
        val aes = ByteArray(32) { 1 }
        val sealed = SpoolCrypto.seal(aes, 7, "{}".toByteArray())
        SpoolCrypto.open(aes, 8, sealed)
    }

    @Test fun aChangedByteDoesNotOpen() {
        val aes = ByteArray(32) { 2 }
        val sealed = SpoolCrypto.seal(aes, 1, "{\"a\":1}\n".toByteArray())
        sealed[sealed.size - 1] = (sealed[sealed.size - 1].toInt() xor 1).toByte()
        assertTrue(runCatching { SpoolCrypto.open(aes, 1, sealed) }.isFailure)
    }
}