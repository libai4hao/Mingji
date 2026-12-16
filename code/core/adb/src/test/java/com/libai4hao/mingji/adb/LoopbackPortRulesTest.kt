// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoopbackPortRulesTest {

    private fun usable(port: Int, boot: Int, recorded: Int) =
        LoopbackPortRules.usable(port, boot, recorded, LoopbackPortRules.LOOPBACK_PORT_RANGE)

    @Test
    fun `a port from this boot is usable`() {
        assertEquals(5555, usable(5555, 7, 7))
    }

    @Test
    fun `a port from an earlier boot is ignored`() {
        assertNull(usable(5555, 8, 7))
    }

    @Test
    fun `an unknown boot is not trusted`() {
        assertNull(usable(5555, -1, -1))
    }

    @Test
    fun `a port never recorded is ignored`() {
        assertNull(usable(-1, 7, -2))
    }

    @Test
    fun `a port outside the range is ignored`() {
        assertNull(usable(0, 7, 7))
        assertNull(usable(65_536, 7, 7))
    }

    @Test
    fun `the classic listener keeps its own range`() {
        assertNull(LoopbackPortRules.usable(5555, 7, 7, LoopbackPortRules.CLASSIC_PORT_RANGE))
        assertEquals(50_001, LoopbackPortRules.usable(50_001, 7, 7, LoopbackPortRules.CLASSIC_PORT_RANGE))
    }
}
