// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Only the vendor's own sentence, written by the system server inside the window, counts as evidence. */
class PackageProtectionTest {
    private val disabled = "OplusForbidHideOrDisableManager: Cannot disable protect app com.bank.app"
    private val uninstall = "OplusForbidUninstallAppManager: Cannot uninstall customize protect app com.bank.app"

    private fun line(seconds: Long, millis: Int, pid: Int, message: String) =
        "$seconds.${millis.toString().padStart(3, '0')}  $pid  10123  W $message"

    @Test
    fun theVendorsRefusalInsideTheWindowIsReported() {
        val log = line(1_728_880_000, 123, 1_234, disabled)
        assertEquals(disabled, PackageProtection.evidence(log, 1_234, "com.bank.app", true, 1_728_880_000_000, 1_728_880_001_000))
    }

    @Test
    fun aLineFromAnotherProcessIsNotEvidence() {
        val log = line(1_728_880_000, 123, 9_999, disabled)
        assertNull(PackageProtection.evidence(log, 1_234, "com.bank.app", true, 1_728_880_000_000, 1_728_880_001_000))
    }

    @Test
    fun aLineBeforeTheAttemptStartedIsNotEvidence() {
        val log = line(1_728_879_999, 900, 1_234, disabled)
        assertNull(PackageProtection.evidence(log, 1_234, "com.bank.app", true, 1_728_880_000_000, 1_728_880_001_000))
    }

    @Test
    fun theUninstallSentenceOnlyMatchesAnUninstall() {
        val log = line(1_728_880_000, 500, 1_234, uninstall)
        assertEquals(uninstall, PackageProtection.evidence(log, 1_234, "com.bank.app", false, 1_728_880_000_000, 1_728_880_001_000))
        assertNull(PackageProtection.evidence(log, 1_234, "com.bank.app", true, 1_728_880_000_000, 1_728_880_001_000))
    }

    @Test
    fun anotherPackageIsNotEvidence() {
        val log = line(1_728_880_000, 123, 1_234, disabled)
        assertNull(PackageProtection.evidence(log, 1_234, "com.other.app", true, 1_728_880_000_000, 1_728_880_001_000))
    }

    @Test
    fun anEmptyOrUnrelatedLogIsNotEvidence() {
        assertNull(PackageProtection.evidence("", 1_234, "com.bank.app", true, 0, 1_000))
        assertNull(PackageProtection.evidence("12-14 02:30:00.123  1234  10123  W unrelated", 1_234, "com.bank.app", true, 0, 10_000))
    }
}
