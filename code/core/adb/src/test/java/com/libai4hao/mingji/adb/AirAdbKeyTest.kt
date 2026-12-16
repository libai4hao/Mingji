// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPairGenerator
import java.util.Base64
import javax.crypto.Cipher

/**
 * The local ADB key: generated once, read back byte for byte, replaced only when asked, and signing
 * the token the phone sends the way adbd expects it.
 */
class AirAdbKeyTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun aMissingKeyIsGeneratedAndReadBackTheSameWay() {
        val (privateFile, publicFile) = keyFiles()
        val first = AirAdbKey.loadOrCreate(privateFile, publicFile)

        assertTrue(privateFile.isFile)
        assertTrue(publicFile.isFile)
        val text = publicFile.readText(Charsets.UTF_8)
        assertTrue(text.endsWith(" unknown@unknown"))
        assertEquals(0.toByte(), first.publicKeyBytes.last())

        val second = AirAdbKey.loadOrCreate(privateFile, publicFile)
        assertArrayEquals(first.publicKeyBytes, second.publicKeyBytes)
        assertEquals(text, publicFile.readText(Charsets.UTF_8))
    }

    @Test
    fun aBrokenKeyIsReportedAndKeptUnlessReplacementIsAllowed() {
        val (privateFile, publicFile) = keyFiles()
        privateFile.writeText("-----BEGIN PRIVATE KEY-----\nnot-a-key\n-----END PRIVATE KEY-----", Charsets.UTF_8)
        val reported = ArrayList<String>()

        try {
            AirAdbKey.loadOrCreate(privateFile, publicFile) { reported += it.diagnostic }
            fail("a broken key was accepted")
        } catch (_: InvalidAdbPrivateKeyException) {
        }
        assertEquals("Base64: IllegalArgumentException", reported.single())
        assertEquals("-----BEGIN PRIVATE KEY-----\nnot-a-key\n-----END PRIVATE KEY-----", privateFile.readText(Charsets.UTF_8))
    }

    @Test
    fun aBrokenKeyIsReplacedWhenTheCallerAllowsIt() {
        val (privateFile, publicFile) = keyFiles()
        privateFile.writeText("-----BEGIN PRIVATE KEY-----\nnot-a-key\n-----END PRIVATE KEY-----", Charsets.UTF_8)
        val broken = privateFile.readText(Charsets.UTF_8)

        val key = AirAdbKey.loadOrCreate(privateFile, publicFile, replaceInvalidKey = true)

        assertNotEquals(broken, privateFile.readText(Charsets.UTF_8))
        assertArrayEquals(key.publicKeyBytes, airFormat(publicFile.readText(Charsets.UTF_8)))
    }

    @Test
    fun theTokenIsSignedTheWayAdbdChecksIt() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val (privateFile, publicFile) = keyFiles()
        privateFile.writeText(pem(pair.private.encoded), Charsets.UTF_8)
        val key = AirAdbKey.loadOrCreate(privateFile, publicFile)

        val token = ByteArray(20) { (it + 1).toByte() }
        val signature = key.signToken(token)
        val plain = Cipher.getInstance("RSA/ECB/NoPadding").run {
            init(Cipher.DECRYPT_MODE, pair.public)
            doFinal(signature)
        }

        assertEquals(256, signature.size)
        assertEquals(0.toByte(), plain[0])
        assertEquals(1.toByte(), plain[1])
        assertTrue(plain.copyOfRange(2, 220).all { it == 0xff.toByte() })
        assertEquals(0.toByte(), plain[220])
        assertArrayEquals(DIGEST_INFO, plain.copyOfRange(221, 236))
        assertArrayEquals(token, plain.copyOfRange(236, 256))
    }

    private fun keyFiles(): Pair<File, File> {
        val directory = folder.newFolder()
        return File(directory, "adb_key") to File(directory, "adb_key.pub")
    }

    private fun pem(encoded: ByteArray): String {
        val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(encoded)
        return "-----BEGIN PRIVATE KEY-----\n$body\n-----END PRIVATE KEY-----"
    }

    /** The public key file is the adb-format key in base64, then the comment; the field adds a NUL. */
    private fun airFormat(text: String): ByteArray = text.toByteArray(Charsets.UTF_8) + 0.toByte()

    private companion object {
        /** SHA-1 DigestInfo, the only digest an ADB token is signed with. */
        val DIGEST_INFO = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        )
    }
}
