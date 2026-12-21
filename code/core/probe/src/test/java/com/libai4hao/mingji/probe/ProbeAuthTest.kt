// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.util.Base64

/**
 * The monitor challenge is the only thing that separates "some app the shell granted DUMP" from
 * "the monitor this app launched". These tests pin the token shape, the HMAC answer, and the
 * comparison so a refactor cannot quietly make the check pass for the wrong binder.
 */
class ProbeAuthTest {
    @Test
    fun tokensAreFreshRandomValuesOfTheExpectedSize() {
        val first = ProbeAuth.newToken()
        val second = ProbeAuth.newToken()
        assertNotEquals(first, second)
        assertEquals(ProbeAuth.TOKEN_BYTES, Base64.getUrlDecoder().decode(first).size)
        assertTrue(first, first.matches(Regex("[A-Za-z0-9_-]+")))
    }

    @Test
    fun theAnswerIsHmacSha256OfTheNonceUnderTheToken() {
        val token = ProbeAuth.newToken()
        val nonce = ProbeAuth.newNonce()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(Base64.getUrlDecoder().decode(token), "HmacSHA256"))
        assertArrayEquals(mac.doFinal(nonce), ProbeAuth.answer(token, nonce))
    }

    @Test
    fun aDifferentTokenOrNonceDoesNotMatch() {
        val token = ProbeAuth.newToken()
        val nonce = ProbeAuth.newNonce()
        val answer = ProbeAuth.answer(token, nonce)
        assertTrue(ProbeAuth.matches(answer, ProbeAuth.answer(token, nonce)))
        assertFalse(ProbeAuth.matches(answer, ProbeAuth.answer(ProbeAuth.newToken(), nonce)))
        assertFalse(ProbeAuth.matches(answer, ProbeAuth.answer(token, ProbeAuth.newNonce())))
        assertFalse(ProbeAuth.matches(answer, answer.copyOf(answer.size - 1)))
        assertFalse(ProbeAuth.matches(answer, null))
    }

    @Test
    fun aTokenThatIsNotTheExpectedShapeIsRefused() {
        for (bad in listOf("", "not base64!", Base64.getUrlEncoder().encodeToString(ByteArray(8)))) {
            try {
                ProbeAuth.answer(bad, ProbeAuth.newNonce())
                fail("accepted a token that is not 32 random bytes: $bad")
            } catch (expected: IllegalArgumentException) {
                // The monitor would only get here with a damaged config; it must not answer.
            }
        }
    }

    @Test
    fun theTokenJoinsTheConfigWithoutDisturbingItsOtherFields() {
        val token = ProbeAuth.newToken()
        val merged = JSONObject(ProbeAuth.withToken("""{"ops":["WAKE_LOCK"],"spool":{"limitMb":64}}""", token))
        assertEquals(token, merged.getString(ProbeAuth.TOKEN_KEY))
        assertEquals("WAKE_LOCK", merged.getJSONArray("ops").getString(0))
        assertEquals(64L, merged.getJSONObject("spool").getLong("limitMb"))
    }
}