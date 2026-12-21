// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Package management branches driven by a fake shell: what is reported when the command answers
 * cleanly, fails, or cannot be trusted and the phone's state has to settle it (ADR 0002).
 */
class PackageCommandChecksTest {
    private val pkg = "com.example.chat"
    private val restore = listOf("cmd", "package", "install-existing", "--user", "0", pkg)

    private class FakeShell(private val answer: (List<String>) -> Shell.Result) : ShellRunner {
        val commands = mutableListOf<List<String>>()
        override fun run(
            command: List<String>, stdin: String?, timeoutMs: Long, stdinFile: File?,
            stdinStream: InputStream?, digest: MessageDigest?, maxOutputChars: Int
        ): Shell.Result {
            commands += command
            return answer(command)
        }
    }

    @Test fun aCleanCommandWithMatchingStateSucceeds() {
        val run = runPackageCommand(FakeShell { Shell.Result(0, "Success\n", truncated = false) }, restore)
        assertTrue(run.ok)
        assertFalse(run.ambiguous)
        assertTrue(settlePackageState(run) { true }.ok)
        assertEquals("Success", run.output)
    }

    @Test fun aCleanCommandWhoseStateDidNotChangeIsNotApplied() {
        val run = runPackageCommand(FakeShell { Shell.Result(0, "Success", truncated = false) }, restore)
        assertEquals(VerifiedChange(false, PackageChangeFailure.NOT_APPLIED), settlePackageState(run) { false })
    }

    @Test fun aCleanCommandWithUnreadableStateIsUnverified() {
        val run = runPackageCommand(FakeShell { Shell.Result(0, "Success", truncated = false) }, restore)
        assertEquals(VerifiedChange(false, PackageChangeFailure.UNVERIFIED), settlePackageState(run) { null })
    }

    @Test fun aTimeoutThatTookEffectIsUnverifiedNotFailed() {
        val run = runPackageCommand(FakeShell { throw IllegalStateException("pm timed out") }, restore)
        assertFalse(run.ok)
        assertTrue(run.ambiguous)
        assertEquals("pm timed out", run.output)
        assertEquals(VerifiedChange(false, PackageChangeFailure.UNVERIFIED), settlePackageState(run) { true })
    }

    @Test fun aTimeoutThatDidNotTakeEffectIsNotApplied() {
        val run = runPackageCommand(FakeShell { throw IllegalStateException("pm timed out") }, restore)
        assertEquals(VerifiedChange(false, PackageChangeFailure.NOT_APPLIED), settlePackageState(run) { false })
    }

    @Test fun exitZeroWithFailureLookingTextIsReadBackBeforeReporting() {
        val run = runPackageCommand(FakeShell { Shell.Result(0, "Success\nWarning: Exception while logging", false) }, restore)
        assertFalse(run.ok)
        assertTrue(run.ambiguous)
        assertEquals(VerifiedChange(false, PackageChangeFailure.UNVERIFIED), settlePackageState(run) { true })
        assertEquals(VerifiedChange(false, PackageChangeFailure.NOT_APPLIED), settlePackageState(run) { false })
    }

    @Test fun aPermissionDenialIsAPlainFailureAndIsNotReadBack() {
        val run = runPackageCommand(
            FakeShell { Shell.Result(0, "java.lang.SecurityException: Permission Denial", false) },
            listOf("pm", "unsuspend", "--user", "0", pkg)
        )
        assertFalse(run.ok)
        assertFalse(run.ambiguous)
        var read = false
        assertEquals(VerifiedChange(false, null), settlePackageState(run) { read = true; true })
        assertFalse(read)
    }

    @Test fun aNonZeroExitIsAPlainFailure() {
        val run = runPackageCommand(FakeShell { Shell.Result(1, "Failure [DELETE_FAILED_INTERNAL_ERROR]", false) }, restore)
        assertFalse(run.ok)
        assertFalse(run.ambiguous)
        assertEquals(VerifiedChange(false, null), settlePackageState(run) { true })
    }

    @Test fun aDeniedRemovalKeepsNoVerdictForTheStateButPassesTheOutputOn() {
        val run = runPackageCommand(
            FakeShell { Shell.Result(1, "Permission denied", false) },
            listOf("pm", "uninstall", "--user", "0", pkg)
        )
        assertEquals(VerifiedChange(false, null), settlePackageAbsence(run, null, pkg))
    }

    @Test fun anUninstallThatTookEffectDuringATimeoutIsUnverified() {
        val run = runPackageCommand(FakeShell { throw IllegalStateException("pm timed out") }, listOf("pm", "uninstall", "--user", "0", pkg))
        assertEquals(VerifiedChange(false, PackageChangeFailure.UNVERIFIED),
            settlePackageAbsence(run, "package:com.example.other\n", pkg))
    }

    @Test fun anUninstallStillListedDuringATimeoutIsNotApplied() {
        val run = runPackageCommand(FakeShell { throw IllegalStateException("pm timed out") }, listOf("pm", "uninstall", "--user", "0", pkg))
        assertEquals(VerifiedChange(false, PackageChangeFailure.NOT_APPLIED),
            settlePackageAbsence(run, "package:$pkg\n", pkg))
    }

    @Test fun aCleanUninstallWhoseListStillNamesTheAppIsNotApplied() {
        val run = runPackageCommand(FakeShell { Shell.Result(0, "Success", false) }, listOf("pm", "uninstall", "--user", "0", pkg))
        assertEquals(VerifiedChange(false, PackageChangeFailure.NOT_APPLIED), settlePackageAbsence(run, "package:$pkg\n", pkg))
    }

    @Test fun aCleanUninstallWithUnreadableListIsUnverified() {
        val run = runPackageCommand(FakeShell { Shell.Result(0, "Success", false) }, listOf("pm", "uninstall", "--user", "0", pkg))
        assertEquals(VerifiedChange(false, PackageChangeFailure.UNVERIFIED), settlePackageAbsence(run, null, pkg))
    }

    @Test fun aCleanUninstallWithTheAppGoneSucceeds() {
        val run = runPackageCommand(FakeShell { Shell.Result(0, "Success", false) }, listOf("pm", "uninstall", "--user", "0", pkg))
        assertEquals(VerifiedChange(true, null), settlePackageAbsence(run, "package:com.example.other\n", pkg))
    }

    @Test fun theCommandReachesTheInjectedShell() {
        val shell = FakeShell { Shell.Result(0, "Success", false) }
        runPackageCommand(shell, restore)
        assertEquals(listOf(restore), shell.commands)
    }
}