// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.util

import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.KeyFactory
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * The format the monitor seals its event spool with and the app opens it with.
 *
 * An encrypted segment starts with a header line `{"spool":1,"key":"<base64>"}`: the segment's
 * random AES-256 key wrapped with the app's RSA public key (OAEP with SHA-256 and MGF1-SHA-1,
 * matching Android Keystore's default MGF1 digest so the app can unwrap with its private key on
 * Android 11 through 17).
 * Every event line is `{"seq":N,"seg":"<segment>","enc":"<base64>"}`, where `enc` is a random
 * 12-byte IV followed by the AES-256-GCM ciphertext and tag of the event's JSON line, with
 * `mingji-spool-v1:N` as additional authenticated data. The sequence number stays readable so
 * paging and gaps work without the private key; the segment keeps a reference to its wrapped key
 * in the page's `keys` object, which the app unwraps once per segment.
 */
object SpoolCrypto {
    const val HEADER = "spool"
    const val KEY = "key"
    const val ENC = "enc"
    const val SEG = "seg"
    const val KEYS = "keys"
    const val FORMAT = 1
    const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val TRANSFORMATION = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
    private const val AES = "AES/GCM/NoPadding"

    fun aad(seq: Long): ByteArray = "mingji-spool-v1:$seq".toByteArray(Charsets.UTF_8)

    fun parsePublicKey(base64: String): PublicKey =
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(base64.trim())))

    fun wrap(publicKey: PublicKey, aesKey: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, publicKey, oaep())
        return cipher.doFinal(aesKey)
    }

    fun unwrap(privateKey: PrivateKey, wrapped: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, privateKey, oaep())
        return cipher.doFinal(wrapped)
    }

    fun seal(aesKey: ByteArray, seq: Long, plaintext: ByteArray, random: SecureRandom = SecureRandom()): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad(seq))
        return iv + cipher.doFinal(plaintext)
    }

    fun open(aesKey: ByteArray, seq: Long, blob: ByteArray): ByteArray {
        require(blob.size > IV_BYTES + TAG_BITS / 8) { "encrypted spool event is too short" }
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(TAG_BITS, blob, 0, IV_BYTES))
        cipher.updateAAD(aad(seq))
        return cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
    }

    private fun oaep() = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
}