// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The local ADB key: sealed with the Keystore-held key, migrated from the old plaintext form without
 * changing identity, read back byte for byte, replaced only when asked, and signing the token the
 * phone sends the way adbd expects it.
 */
class AirAdbKeyTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun aMissingKeyIsGeneratedAndReadBackTheSameWay() {
        val (privateFile, publicFile) = keyFiles()
        val protector = FakeProtector()
        val first = AirAdbKey.loadOrCreate(privateFile, publicFile, protector)

        assertTrue(privateFile.isFile)
        assertTrue(publicFile.isFile)
        val stored = privateFile.readText(Charsets.UTF_8)
        assertTrue(stored.startsWith("MINGJI-ADB-KEY-V1\n"))
        assertFalse(stored.contains("PRIVATE KEY"))
        val text = publicFile.readText(Charsets.UTF_8)
        assertTrue(text.endsWith(" unknown@unknown"))
        assertEquals(0.toByte(), first.publicKeyBytes.last())

        val second = AirAdbKey.loadOrCreate(privateFile, publicFile, protector)
        assertArrayEquals(first.publicKeyBytes, second.publicKeyBytes)
        assertEquals(text, publicFile.readText(Charsets.UTF_8))
    }

    @Test
    fun aLegacyPlaintextKeyIsSealedInPlaceWithTheSameKey() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val (privateFile, publicFile) = keyFiles()
        privateFile.writeText(pem(pair.private.encoded), Charsets.UTF_8)
        val protector = FakeProtector()

        val key = AirAdbKey.loadOrCreate(privateFile, publicFile, protector)

        val stored = privateFile.readText(Charsets.UTF_8)
        assertTrue(stored.startsWith("MINGJI-ADB-KEY-V1\n"))
        assertFalse(stored.contains("PRIVATE KEY"))
        assertArrayEquals(key.publicKeyBytes, AirAdbKey.loadOrCreate(privateFile, publicFile, protector).publicKeyBytes)
        val token = ByteArray(20) { (it + 1).toByte() }
        val signature = key.signToken(token)
        val plain = Cipher.getInstance("RSA/ECB/NoPadding").run {
            init(Cipher.DECRYPT_MODE, pair.public)
            doFinal(signature)
        }
        assertArrayEquals(token, plain.copyOfRange(236, 256))
    }

    @Test
    fun aBrokenKeyIsReportedAndKeptUnlessReplacementIsAllowed() {
        val (privateFile, publicFile) = keyFiles()
        privateFile.writeText("-----BEGIN PRIVATE KEY-----\nnot-a-key\n-----END PRIVATE KEY-----", Charsets.UTF_8)
        val reported = ArrayList<String>()

        try {
            AirAdbKey.loadOrCreate(privateFile, publicFile, FakeProtector()) { reported += it.diagnostic }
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

        val key = AirAdbKey.loadOrCreate(privateFile, publicFile, FakeProtector(), replaceInvalidKey = true)

        val stored = privateFile.readText(Charsets.UTF_8)
        assertNotEquals(broken, stored)
        assertTrue(stored.startsWith("MINGJI-ADB-KEY-V1\n"))
        assertArrayEquals(key.publicKeyBytes, airFormat(publicFile.readText(Charsets.UTF_8)))
    }

    @Test
    fun aKeySealedWithAnotherKeystoreIsRejectedAndKeptUntilReplacementIsAllowed() {
        val (privateFile, publicFile) = keyFiles()
        val original = AirAdbKey.loadOrCreate(privateFile, publicFile, FakeProtector(seed = 1))
        val sealed = privateFile.readText(Charsets.UTF_8)
        val publicText = publicFile.readText(Charsets.UTF_8)
        val reported = ArrayList<String>()

        try {
            AirAdbKey.loadOrCreate(privateFile, publicFile, FakeProtector(seed = 2)) { reported += it.diagnostic }
            fail("a key sealed by another keystore was accepted")
        } catch (_: InvalidAdbPrivateKeyException) {
        }
        assertTrue(reported.single().startsWith("unseal: "))
        assertEquals(sealed, privateFile.readText(Charsets.UTF_8))
        assertEquals(publicText, publicFile.readText(Charsets.UTF_8))

        val replacement = AirAdbKey.loadOrCreate(privateFile, publicFile, FakeProtector(seed = 2),
            replaceInvalidKey = true)
        assertFalse(original.publicKeyBytes.contentEquals(replacement.publicKeyBytes))
        assertTrue(privateFile.readText(Charsets.UTF_8).startsWith("MINGJI-ADB-KEY-V1\n"))
    }

    @Test
    fun aSealingFailureKeepsTheLegacyKeyFileUntouched() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val (privateFile, publicFile) = keyFiles()
        privateFile.writeText(pem(pair.private.encoded), Charsets.UTF_8)
        val original = privateFile.readText(Charsets.UTF_8)
        val protector = FakeProtector().apply { failProtect = true }
        val reported = ArrayList<String>()

        try {
            // Even a caller that may replace a broken key must not replace a valid one whose sealing
            // failed for the moment: the legacy file stays exactly as it was.
            AirAdbKey.loadOrCreate(privateFile, publicFile, protector, replaceInvalidKey = true) {
                reported += it.diagnostic
            }
            fail("a key that could not be sealed was accepted")
        } catch (error: AdbKeyUnavailableException) {
            assertEquals("seal: GeneralSecurityException", error.diagnostic)
        }
        assertTrue(reported.isEmpty())
        assertEquals(original, privateFile.readText(Charsets.UTF_8))
        assertFalse(publicFile.exists())

        protector.failProtect = false
        val key = AirAdbKey.loadOrCreate(privateFile, publicFile, protector, replaceInvalidKey = true)
        assertTrue(privateFile.readText(Charsets.UTF_8).startsWith("MINGJI-ADB-KEY-V1\n"))
        assertArrayEquals(key.publicKeyBytes, airFormat(publicFile.readText(Charsets.UTF_8)))
        val token = ByteArray(20) { (it + 1).toByte() }
        val signature = key.signToken(token)
        val plain = Cipher.getInstance("RSA/ECB/NoPadding").run {
            init(Cipher.DECRYPT_MODE, pair.public)
            doFinal(signature)
        }
        assertArrayEquals("the migrated key is still the same key", token, plain.copyOfRange(236, 256))
    }

    @Test
    fun aTemporaryUnsealFailureKeepsTheStoredKeyEvenWhenReplacementIsAllowed() {
        val (privateFile, publicFile) = keyFiles()
        val protector = FakeProtector()
        val original = AirAdbKey.loadOrCreate(privateFile, publicFile, protector)
        val sealed = privateFile.readText(Charsets.UTF_8)
        val publicText = publicFile.readText(Charsets.UTF_8)
        val reported = ArrayList<String>()
        protector.failUnprotect = KeyStoreException("keystore busy")

        try {
            AirAdbKey.loadOrCreate(privateFile, publicFile, protector, replaceInvalidKey = true) {
                reported += it.diagnostic
            }
            fail("a key that could not be opened for a moment was replaced")
        } catch (error: AdbKeyUnavailableException) {
            assertEquals("unseal: KeyStoreException", error.diagnostic)
        }
        assertTrue("a temporary failure is not reported as an invalid key", reported.isEmpty())
        assertEquals(sealed, privateFile.readText(Charsets.UTF_8))
        assertEquals(publicText, publicFile.readText(Charsets.UTF_8))

        protector.failUnprotect = null
        val reloaded = AirAdbKey.loadOrCreate(privateFile, publicFile, protector, replaceInvalidKey = true)
        assertArrayEquals("the same key is still there after the Keystore recovers", original.publicKeyBytes, reloaded.publicKeyBytes)
    }

    @Test
    fun onlyPermanentSealedKeyFailuresCountAsInvalid() {
        assertTrue(isInvalidSealedKey(AEADBadTagException("tag mismatch")))
        assertTrue(isInvalidSealedKey(BadPaddingException("bad padding")))
        assertTrue(isInvalidSealedKey(IllegalArgumentException("unknown sealed key format")))
        assertTrue(isInvalidSealedKey(MissingWrappingKeyException()))
        assertFalse(isInvalidSealedKey(KeyStoreException("busy")))
        assertFalse(isInvalidSealedKey(ProviderException("keystore failed")))
        assertFalse(isInvalidSealedKey(UnrecoverableKeyException("try again")))
    }

    @Test
    fun theTokenIsSignedTheWayAdbdChecksIt() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val (privateFile, publicFile) = keyFiles()
        privateFile.writeText(pem(pair.private.encoded), Charsets.UTF_8)
        val key = AirAdbKey.loadOrCreate(privateFile, publicFile, FakeProtector())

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

    /** Stands in for the Keystore-backed AES-GCM key, which JVM unit tests do not have. */
    private class FakeProtector(seed: Int = 7) : AdbKeyProtector {
        private val key = SecretKeySpec(ByteArray(32) { ((it + seed) * 31).toByte() }, "AES")
        var failProtect = false
        var failUnprotect: Throwable? = null

        override fun protect(plain: ByteArray): ByteArray {
            if (failProtect) throw GeneralSecurityException("keystore key unavailable")
            val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
            val ciphertext = cipher.doFinal(plain)
            return byteArrayOf(1) + nonce + ciphertext
        }

        override fun unprotect(sealed: ByteArray): ByteArray {
            failUnprotect?.let { throw it }
            require(sealed.size > 13 && sealed[0] == 1.toByte()) { "invalid sealed key" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 1, 12))
            return cipher.doFinal(sealed, 13, sealed.size - 13)
        }
    }

    private companion object {
        /** SHA-1 DigestInfo, the only digest an ADB token is signed with. */
        val DIGEST_INFO = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        )
    }
}