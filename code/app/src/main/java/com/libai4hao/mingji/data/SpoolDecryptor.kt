// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.libai4hao.mingji.util.SpoolCrypto
import org.json.JSONObject
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.util.Base64
import java.util.LinkedHashMap

/**
 * Opens the monitor's sealed spool events with the app's private key.
 *
 * The monitor wraps each segment's AES-256 key with the app's RSA public key; the private half is
 * generated inside Android Keystore and never leaves it. [unwrap] is the one operation that needs
 * the key: it turns a wrapped segment key into the AES key, and tests pass a plain JVM key instead.
 */
class SpoolDecryptor(private val unwrap: (ByteArray) -> ByteArray) {
    private val segmentKeys = object : LinkedHashMap<String, ByteArray>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 16
    }

    /**
     * The event [envelope] carried, given the [pageKeys] that came with its page. Throws when the
     * page has no key for its segment, the key is no longer the app's, or the bytes were changed;
     * the caller counts that event as lost and moves the cursor on.
     */
    @Synchronized
    fun decode(envelope: JSONObject, pageKeys: JSONObject, seq: Long): JSONObject {
        val wrapped = pageKeys.optString(envelope.optString(SpoolCrypto.SEG))
        check(wrapped.isNotEmpty()) { "no spool key for segment" }
        val aes = segmentKeys.getOrPut(wrapped) { unwrap(Base64.getDecoder().decode(wrapped)) }
        val blob = Base64.getDecoder().decode(envelope.getString(SpoolCrypto.ENC))
        val plain = SpoolCrypto.open(aes, seq, blob)
        return JSONObject(String(plain, Charsets.UTF_8)).put("seq", seq)
    }

    companion object {
        private const val ALIAS = "mingji-spool-key"
        private const val PROVIDER = "AndroidKeyStore"
        private const val TAG = "SpoolDecryptor"

        /** A decoder over the app's Keystore key (created on first use); null when no key can be had. */
        fun keystore(): SpoolDecryptor? = runCatching {
            val key = privateKey()
            SpoolDecryptor { wrapped -> SpoolCrypto.unwrap(key, wrapped) }
        }.onFailure { android.util.Log.w(TAG, "spool key unavailable", it) }.getOrNull()

        /** Base64 X.509 form of the public key the monitor seals under; creates the pair if needed. */
        fun publicKeyBase64(): String? = runCatching {
            val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
            val encoded = (store.getCertificate(ALIAS)?.publicKey ?: createKey().public).encoded
            Base64.getEncoder().encodeToString(encoded)
        }.onFailure { android.util.Log.w(TAG, "spool public key unavailable", it) }.getOrNull()

        private fun privateKey(): PrivateKey {
            val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
            (store.getKey(ALIAS, null) as? PrivateKey)?.let { return it }
            return createKey().private
        }

        private fun createKey(): KeyPair {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, PROVIDER)
            val builder = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            // Android Keystore defaults MGF1 to SHA-1, and Android 15+ rejects an OAEP init whose MGF1
            // digest differs from the key's authorization unless setMgf1Digests says otherwise.
            // SpoolCrypto therefore wraps and unwraps with SHA-256 OAEP and MGF1-SHA-1 on every release.
            generator.initialize(builder.build())
            return generator.generateKeyPair()
        }
    }
}