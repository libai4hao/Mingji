// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import android.os.IBinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeGreetingTest {
    @Test
    fun aHelloFromTheShellCounts() {
        assertTrue(ProbeProtocol.isMonitorGreeting(ProbeProtocol.TOKEN_HELLO, ProbeProtocol.SHELL_UID))
    }

    @Test
    fun aHelloFromAnyOtherUidDoesNotCount() {
        for (uid in listOf(0, 1_000, 10_000, 10_123, 1_010_123)) {
            assertFalse("uid $uid", ProbeProtocol.isMonitorGreeting(ProbeProtocol.TOKEN_HELLO, uid))
        }
    }

    @Test
    fun anyOtherCallFromTheShellDoesNotCount() {
        assertFalse(ProbeProtocol.isMonitorGreeting(ProbeProtocol.TOKEN_HELLO + 1, ProbeProtocol.SHELL_UID))
        assertFalse(ProbeProtocol.isMonitorGreeting(IBinder.PING_TRANSACTION, ProbeProtocol.SHELL_UID))
        assertFalse(ProbeProtocol.isMonitorGreeting(0, ProbeProtocol.SHELL_UID))
    }

    @Test
    fun theGreetingIsTheFirstUserTransaction() {
        assertEquals(IBinder.FIRST_CALL_TRANSACTION, ProbeProtocol.TOKEN_HELLO)
    }
}
