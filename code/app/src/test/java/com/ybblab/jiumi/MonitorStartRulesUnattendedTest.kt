// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.ybblab.jiumi

import com.ybblab.jiumi.access.AccessMethod
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which ways can start without asking the user anything. */
class MonitorStartRulesUnattendedTest {
    @Test
    fun wirelessNeedsThePairing() {
        assertTrue(MonitorStartRules.canStartUnattended(AccessMethod.WIRELESS, true, null, false, false))
        assertFalse(MonitorStartRules.canStartUnattended(AccessMethod.WIRELESS, false, 5555, true, true))
    }

    @Test
    fun networkNeedsASavedPort() {
        assertTrue(MonitorStartRules.canStartUnattended(AccessMethod.NETWORK, false, 5555, false, false))
        assertFalse(MonitorStartRules.canStartUnattended(AccessMethod.NETWORK, true, null, true, true))
    }

    @Test
    fun rootNeedsToHaveAnsweredBefore() {
        assertTrue(MonitorStartRules.canStartUnattended(AccessMethod.ROOT, false, null, true, false))
        assertFalse(MonitorStartRules.canStartUnattended(AccessMethod.ROOT, true, 5555, false, true))
    }

    @Test
    fun shizukuNeedsItsOwnReadiness() {
        assertTrue(MonitorStartRules.canStartUnattended(AccessMethod.SHIZUKU, false, null, false, true))
        assertFalse(MonitorStartRules.canStartUnattended(AccessMethod.SHIZUKU, true, 5555, true, false))
    }
}
