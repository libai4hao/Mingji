// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.ProbeProtocol
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The monitor refuses the never-change list on its own; the app's rules are the first line. Both
 * lists must name the same packages, or expert mode and the monitor's backstop would disagree.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManageHardListTest {
    @Test fun theMonitorHardListMatchesTheRules() {
        val rules = ManageRules.load(RuntimeEnvironment.getApplication())
        assertEquals(rules.corePackages, ProbeProtocol.NEVER_CHANGE_PACKAGES)
    }
}