// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals the local ADB private key (PKCS#8) with an AES-256-GCM key held by Android Keystore. The
 * Keystore key never leaves the Keystore (hardware-backed where the device provides it), so the file
 * in app-private storage only holds ciphertext bound to this app on this device; copying the file out
 * does not yield a usable ADB key. The PKCS#8 key is still decoded in memory while an ADB connection
 * is in use, and the Keystore key is deleted with the app on uninstall like the file was.
 */
internal class AndroidKeystoreAdbKeyProtector(
    private val alias: String = DEFAULT_ALIAS
) : AdbKeyProtector {
    override fun protect(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ciphertext = cipher.doFinal(plain)
        val iv = cipher.iv
        return ByteArray(2 + iv.size + ciphertext.size).apply {
            this[0] = VERSION
            this[1] = iv.size.toByte()
            System.arraycopy(iv, 0, this, 2, iv.size)
            System.arraycopy(ciphertext, 0, this, 2 + iv.size, ciphertext.size)
        }
    }

    override fun unprotect(sealed: ByteArray): ByteArray {
        require(sealed.size > 2 && sealed[0] == VERSION) { "unknown sealed key format" }
        val ivSize = sealed[1].toInt() and 0xff
        require(ivSize in 1..MAX_IV_BYTES && sealed.size > 2 + ivSize) { "truncated sealed key" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 2, ivSize))
        return cipher.doFinal(sealed, 2 + ivSize, sealed.size - 2 - ivSize)
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val DEFAULT_ALIAS = "mingji.adb.key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION: Byte = 1
        const val MAX_IV_BYTES = 32
        const val TAG_BITS = 128
    }
}