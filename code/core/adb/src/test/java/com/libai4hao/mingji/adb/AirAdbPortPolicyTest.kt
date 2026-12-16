// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A saved port is tried first, the system's port second, and neither is ever the legacy TCP one. */
class AirAdbPortPolicyTest {
    @Test fun aSavedPortComesBeforeTheSystemsPort() {
        assertEquals(listOf(41603, 41615), AirAdbPortPolicy.connectPorts(lastPort = 41603, settingsPort = 41615))
    }

    @Test fun eitherPortAloneIsEnough() {
        assertEquals(listOf(41615), AirAdbPortPolicy.connectPorts(lastPort = null, settingsPort = 41615))
        assertEquals(listOf(41603), AirAdbPortPolicy.connectPorts(lastPort = 41603, settingsPort = null))
    }

    @Test fun aPortKnownBothWaysIsTriedOnce() {
        assertEquals(listOf(41615), AirAdbPortPolicy.connectPorts(lastPort = 41615, settingsPort = 41615))
    }

    @Test fun theLegacyTcpipPortIsNeverTried() {
        assertTrue(AirAdbPortPolicy.connectPorts(lastPort = 5555, settingsPort = 5555).isEmpty())
        assertEquals(listOf(41615), AirAdbPortPolicy.connectPorts(lastPort = 5555, settingsPort = 41615))
    }

    @Test fun portsOutsideTheProtocolRangeAreDropped() {
        assertTrue(AirAdbPortPolicy.connectPorts(lastPort = 0, settingsPort = 70_000).isEmpty())
        assertTrue(AirAdbPortPolicy.connectPorts(lastPort = -1, settingsPort = 65_536).isEmpty())
    }

    @Test fun nothingIsKnownWhenNoPortWasEverSeen() {
        assertTrue(AirAdbPortPolicy.connectPorts(lastPort = null, settingsPort = null).isEmpty())
    }
}
