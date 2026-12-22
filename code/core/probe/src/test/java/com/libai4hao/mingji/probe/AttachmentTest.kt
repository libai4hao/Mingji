// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import android.os.IBinder
import java.lang.reflect.Proxy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The monitor's side of the attachment: which token it holds, and how a greeting that the app had
 * already given up on stops being mistaken for a live attachment.
 */
class AttachmentTest {
    private fun token(): IBinder = Proxy.newProxyInstance(
        IBinder::class.java.classLoader, arrayOf(IBinder::class.java)
    ) { proxy, method, args ->
        when (method.name) {
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.get(0)
            "toString" -> "app-token"
            else -> when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                else -> null
            }
        }
    } as IBinder

    @Test fun aNewAttachmentIsNotAttachedUntilItAdoptsAToken() {
        val attachment = Attachment()
        assertFalse(attachment.isAttached)
        val token = token()
        attachment.adopt(token)
        assertTrue(attachment.isAttached)
    }

    @Test fun theDeathOfTheCurrentTokenClearsTheAttachment() {
        val attachment = Attachment()
        val token = token()
        attachment.adopt(token)
        assertTrue(attachment.clearIf(token))
        assertFalse(attachment.isAttached)
        // A second report for the same token changes nothing.
        assertFalse(attachment.clearIf(token))
    }

    @Test fun theDeathOfAnOldTokenLeavesTheNewerAttachmentAlone() {
        val attachment = Attachment()
        val old = token()
        val newer = token()
        attachment.adopt(old)
        attachment.adopt(newer)
        // The app process that held the old token died, but the attachment moved on.
        assertFalse(attachment.clearIf(old))
        assertTrue(attachment.isAttached)
        assertTrue(attachment.clearIf(newer))
        assertFalse(attachment.isAttached)
    }

    @Test fun askingForAnotherOfferDropsEvenALiveLookingAttachment() {
        // The app only asks when it has no monitor adopted, so an attachment held here is stale: the
        // greeting arrived after the app's wait ended. Dropping it makes the offer go out again.
        val attachment = Attachment()
        attachment.adopt(token())
        attachment.drop()
        assertFalse(attachment.isAttached)
        attachment.drop()
        assertFalse(attachment.isAttached)
    }
}