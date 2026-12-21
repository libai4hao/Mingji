// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Proves to the app that an offered binder belongs to the monitor launched from the app's own
 * configuration. The monitor runs as shell with a private directory (/data/local/tmp/<package>,
 * 0700): the app puts a fresh random token under [TOKEN_KEY] in the launch config, and only a
 * process that can read that file can answer a nonce with HMAC-SHA256(token, nonce). Holding the
 * DUMP permission to deliver the binder does not give another app access to that file.
 */
internal object ProbeAuth {
    /** Key in the launch config; the monitor never logs it and never returns it. */
    const val TOKEN_KEY = "authToken"
    const val TOKEN_BYTES = 32
    const val NONCE_BYTES = 32
    /** Bounds how much a caller can make the monitor hash in one challenge. */
    const val MAX_NONCE_BYTES = 256

    private val random = SecureRandom()

    fun newToken(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(TOKEN_BYTES).also(random::nextBytes))

    fun newNonce(): ByteArray = ByteArray(NONCE_BYTES).also(random::nextBytes)

    /** The monitor's answer to [nonce]: HMAC-SHA256 over the token's bytes. */
    fun answer(token: String, nonce: ByteArray): ByteArray {
        val key = try {
            Base64.getUrlDecoder().decode(token)
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException("invalid auth token", error)
        }
        require(key.size == TOKEN_BYTES) { "invalid auth token" }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(nonce)
    }

    /** Constant-time comparison of the expected and offered answers. */
    fun matches(expected: ByteArray, actual: ByteArray?): Boolean =
        actual != null && MessageDigest.isEqual(expected, actual)

    /** A copy of [config] that carries [token] as its [TOKEN_KEY]. */
    fun withToken(config: String, token: String): String = JSONObject(config).put(TOKEN_KEY, token).toString()
}