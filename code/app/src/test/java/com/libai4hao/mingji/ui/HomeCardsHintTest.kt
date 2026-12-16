// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import com.libai4hao.mingji.MonitorController.Busy
import com.libai4hao.mingji.MonitorController.Problem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeCardsHintTest {
    @Test
    fun showsOnlyWhenPairedIdleAndClear() {
        assertTrue(showIdleHint(paired = true, pairingFlow = false, running = false, busy = null, problem = null))
    }

    @Test
    fun hidesWhenUnpairedBusyRunningOrBlocked() {
        assertFalse(showIdleHint(paired = false, pairingFlow = false, running = false, busy = null, problem = null))
        assertFalse(showIdleHint(paired = true, pairingFlow = true, running = false, busy = null, problem = null))
        assertFalse(showIdleHint(paired = true, pairingFlow = false, running = true, busy = null, problem = null))
        assertFalse(showIdleHint(paired = true, pairingFlow = false, running = false, busy = Busy.STARTING, problem = null))
        assertFalse(showIdleHint(paired = true, pairingFlow = false, running = false, busy = null, problem = Problem.CONNECT))
    }
}
