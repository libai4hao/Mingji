// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The removal of a preinstalled app for the whole phone, and the rollback it may make first. */
class SystemRemovalTest {
    @Test
    fun aTargetThatCannotBeReadIsNotRemoved() {
        val calls = mutableListOf<Int>()
        val result = removeSystemApp(false, false, { null }, { false }) { _, flags -> calls += flags; ok() }

        assertEquals(PackageChangeFailure.UNVERIFIED, result.failure)
        assertEquals(emptyList<Int>(), calls)
    }

    @Test
    fun aPlainRemovalDeletesTheSharedApkAndKeepsTheDataWhenAsked() {
        val calls = mutableListOf<Int>()
        val result = removeSystemApp(true, false, { target() }, { false }) { _, flags -> calls += flags; ok() }

        assertNull(result.failure)
        assertEquals(listOf(5), calls)
    }

    @Test
    fun aPlainRemovalWithoutKeepingDataDropsIt() {
        val calls = mutableListOf<Int>()
        removeSystemApp(false, false, { target() }, { false }) { _, flags -> calls += flags; ok() }

        assertEquals(listOf(4), calls)
    }

    @Test
    fun anAppThePhoneLeftInPlaceIsNotReportedAsRemoved() {
        val result = removeSystemApp(false, false, { target() }, { true }) { _, _ -> ok() }

        assertEquals(PackageChangeFailure.NOT_APPLIED, result.failure)
    }

    @Test
    fun aStateThatCannotBeReadAfterwardsIsUnverified() {
        val result = removeSystemApp(false, false, { target() }, { null }) { _, _ -> ok() }

        assertEquals(PackageChangeFailure.UNVERIFIED, result.failure)
    }

    @Test
    fun theInstallersOwnFailureIsKeptWhenTheAppIsStillThere() {
        val result = removeSystemApp(false, false, { target() }, { true }) { _, _ ->
            RemovalResult(PackageChangeFailure.PERMISSION_DENIED, "denied")
        }

        assertEquals(PackageChangeFailure.PERMISSION_DENIED, result.failure)
    }

    @Test
    fun removingUpdatesOfAnAppWithoutAnUpdateChangesNothing() {
        val calls = mutableListOf<Int>()
        val result = removeSystemApp(false, true, { target(updated = false) }, { false }) { _, flags ->
            calls += flags; ok()
        }

        assertEquals(PackageChangeFailure.NOT_APPLIED, result.failure)
        assertEquals(emptyList<Int>(), calls)
    }

    @Test
    fun removingUpdatesRollsBackFirstAndThenRemovesTheFactoryApp() {
        val calls = mutableListOf<Int>()
        var updated = true
        val result = removeSystemApp(false, true, { target(updated = updated) }, { false }) { _, flags ->
            calls += flags
            if (flags == 0) updated = false
            ok()
        }

        assertNull(result.failure)
        assertEquals(listOf(0, 4), calls)
    }

    @Test
    fun aRollbackThePhoneRefusedStillReportedAsDoneIsResetOnly() {
        var updated = true
        val result = removeSystemApp(false, true, { target(updated = updated) }, { true }) { _, flags ->
            if (flags == 0) { updated = false; RemovalResult(PackageChangeFailure.NOT_APPLIED, "refused") } else ok()
        }

        assertEquals(PackageChangeFailure.RESET_ONLY, result.failure)
        assertEquals("refused", result.detail)
    }

    @Test
    fun aRollbackFailureThatLeftTheUpdateReportsThatFailure() {
        val result = removeSystemApp(false, true, { target(updated = true) }, { true }) { _, flags ->
            assertEquals(0, flags)
            RemovalResult(PackageChangeFailure.PERMISSION_DENIED, "denied")
        }

        assertEquals(PackageChangeFailure.PERMISSION_DENIED, result.failure)
        assertEquals("denied", result.detail)
    }

    @Test
    fun anAppStillInstalledAfterARollbackAndARemovalIsResetOnly() {
        var updated = true
        val result = removeSystemApp(false, true, { target(updated = updated) }, { true }) { _, flags ->
            if (flags == 0) updated = false
            ok()
        }

        assertEquals(PackageChangeFailure.RESET_ONLY, result.failure)
    }

    @Test
    fun aRollbackEachStepOfWhichSucceededButLeavesNothingToReadIsUnverified() {
        val result = removeSystemApp(false, true, { null }, { true }) { _, _ -> ok() }

        assertEquals(PackageChangeFailure.UNVERIFIED, result.failure)
    }

    @Test(expected = IllegalArgumentException::class)
    fun removingUpdatesCannotKeepTheData() {
        removeSystemApp(true, true, { target() }, { false }) { _, _ -> ok() }
    }

    private fun ok() = RemovalResult(null, "PackageInstaller (0) success")

    private fun target(updated: Boolean = false) = RemovalTarget(UID, VERSION, updated)

    private companion object {
        const val UID = 10_123
        const val VERSION = 42L
    }
}