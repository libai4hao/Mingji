// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a restore's `pm install-commit` answer means, once the package was read back. */
class ReinstallVerdictTest {
    @Test fun aReportedSuccessOnTheBackedUpAppIsDone() {
        assertEquals(
            CommitVerdict.DONE,
            commitVerdict(exitCode = 0, output = "Success\n", installed = true, listed = null, identityMatches = true)
        )
        // Truncated success text is not a success that was reported.
        assertEquals(
            CommitVerdict.UNVERIFIED,
            commitVerdict(exitCode = 0, output = "Success\n", truncated = true, installed = true, listed = null,
                identityMatches = true)
        )
        // Installed with the backed-up identity, but the commit did not say Success.
        assertEquals(
            CommitVerdict.UNVERIFIED,
            commitVerdict(exitCode = 0, output = "", installed = true, listed = null, identityMatches = true)
        )
        // No answer at all, though the package is there: still unconfirmed.
        assertEquals(
            CommitVerdict.UNVERIFIED,
            commitVerdict(exitCode = null, output = "", installed = true, listed = null, identityMatches = true)
        )
    }

    @Test fun anotherIdentityThanTheBackupIsNotApplied() {
        assertEquals(
            CommitVerdict.NOT_APPLIED,
            commitVerdict(exitCode = 0, output = "Success\n", installed = true, listed = null, identityMatches = false)
        )
    }

    @Test fun anExplicitCommitFailureWithThePackageAbsentIsNotApplied() {
        // pm exited non-zero and said why; the package is not installed. That is a clear failure, not
        // an unknown outcome.
        assertEquals(
            CommitVerdict.NOT_APPLIED,
            commitVerdict(exitCode = 1, output = "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: ...]", installed = false,
                listed = null, identityMatches = null)
        )
        assertEquals(
            CommitVerdict.NOT_APPLIED,
            commitVerdict(exitCode = 0, output = "Failure [INSTALL_FAILED_INVALID_APK]", installed = false,
                listed = null, identityMatches = null)
        )
        assertEquals(
            CommitVerdict.NOT_APPLIED,
            commitVerdict(exitCode = 1, output = "", installed = false, listed = null, identityMatches = null)
        )
        // A refusal the phone named (a SecurityException line) is a failure even with exit code 0.
        assertEquals(
            CommitVerdict.NOT_APPLIED,
            commitVerdict(exitCode = 0, output = "java.lang.SecurityException: Permission denied", installed = false,
                listed = null, identityMatches = null)
        )
    }

    @Test fun aSilentOrUnansweredCommitWithThePackageAbsentIsUnconfirmed() {
        // Timed out: the commit may still have been rolled back or still be settling.
        assertEquals(
            CommitVerdict.UNVERIFIED,
            commitVerdict(exitCode = null, output = "", installed = false, listed = null, identityMatches = null)
        )
        // Exit 0 with nothing that says success or failure.
        assertEquals(
            CommitVerdict.UNVERIFIED,
            commitVerdict(exitCode = 0, output = "", installed = false, listed = null, identityMatches = null)
        )
        assertEquals(
            CommitVerdict.UNVERIFIED,
            commitVerdict(exitCode = 0, output = "Success\n", installed = false, listed = false, identityMatches = null)
        )
    }

    @Test fun aPackageListedButNotReadableBackIsUnconfirmed() {
        // The package dump lists it, but its identity could not be read back: cannot call that applied
        // or failed.
        assertEquals(
            CommitVerdict.UNVERIFIED,
            commitVerdict(exitCode = 1, output = "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]", installed = false,
                listed = true, identityMatches = null)
        )
        assertEquals(
            CommitVerdict.UNVERIFIED,
            commitVerdict(exitCode = null, output = "", installed = false, listed = true, identityMatches = null)
        )
    }
}