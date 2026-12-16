// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A loopback listener is reused only when its single port listens on loopback and nowhere else. */
class LoopbackAdbPortTest {
    @Test fun aLoopbackListenerOnItsOwnIsTrusted() {
        assertEquals(5555, LoopbackAdbPort.verified("tcp:127.0.0.1:5555", sockets("127.0.0.1:5555")))
    }

    @Test fun anIpv6LoopbackListenerOnTheSamePortIsNoDifferent() {
        assertEquals(5555, LoopbackAdbPort.verified("tcp:127.0.0.1:5555", sockets("127.0.0.1:5555", "[::1]:5555")))
    }

    @Test fun theSamePortListeningAnywhereElseIsRejected() {
        assertNull(LoopbackAdbPort.verified("tcp:127.0.0.1:5555", sockets("127.0.0.1:5555", "0.0.0.0:5555")))
        assertNull(LoopbackAdbPort.verified("tcp:127.0.0.1:5555", sockets("127.0.0.1:5555", "192.168.1.9:5555")))
    }

    @Test fun anAddressThatIsNotActuallyListeningIsRejected() {
        assertNull(LoopbackAdbPort.verified("tcp:127.0.0.1:5555", sockets()))
        assertNull(LoopbackAdbPort.verified("tcp:127.0.0.1:5555", sockets("127.0.0.1:5556")))
    }

    @Test fun onlyAnExplicitLoopbackAddressCounts() {
        assertNull(LoopbackAdbPort.verified("tcp:0.0.0.0:5555", sockets("0.0.0.0:5555")))
        assertNull(LoopbackAdbPort.verified("tcp:192.168.1.9:5555", sockets("192.168.1.9:5555")))
    }

    @Test fun twoConfiguredLoopbackPortsAreAmbiguous() {
        assertNull(LoopbackAdbPort.verified("tcp:127.0.0.1:5555,tcp:127.0.0.1:5556", sockets("127.0.0.1:5555")))
    }

    @Test fun aPortOutsideTheRangeIsRejected() {
        assertNull(LoopbackAdbPort.verified("tcp:127.0.0.1:0", sockets("127.0.0.1:0")))
    }

    @Test fun anEmptyConfigurationIsRejected() {
        assertNull(LoopbackAdbPort.verified("", sockets("127.0.0.1:5555")))
    }

    /** An `ss -ltn` table as the phone prints it, one row per address. */
    private fun sockets(vararg listening: String): String = buildString {
        appendLine("State Recv-Q Send-Q Local Address:Port Peer Address:Port Process")
        for (address in listening) appendLine("LISTEN 0 4096 $address 0.0.0.0:*")
    }
}
