// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading `appops get`, and telling a package's own mode from its UID's, decides what may be changed. */
class AppAccessOpStateTest {
    @Test fun aPackageModeAndTheUidsAreToldApart() {
        val state = checkNotNull(AppAccess.opState("Uid mode: CAMERA: ignore\nCAMERA: deny\n", "CAMERA"))
        assertEquals("deny", state.pkg)
        assertEquals("ignore", state.uid)
        assertTrue(state.denied)
        // A UID denial is the one Android keeps; restoring the package's own mode would not lift it.
        assertEquals("uid", state.editLock(savedMode = ""))
    }

    @Test fun aPackageModeAloneIsReadableAndLiftableWhenItIsOurs() {
        val state = checkNotNull(AppAccess.opState("CAMERA: ignore\n", "CAMERA"))
        assertNull(state.uid)
        assertEquals("ignore", state.pkg)
        assertEquals("ignore", state.mode)
        // Denied with nothing of ours saved: someone else's rule, so read-only.
        assertEquals("external", state.editLock(savedMode = ""))
        // Denied after we saved what it used to be: ours to take back.
        assertNull(state.editLock(savedMode = "allow"))
        assertNull(state.editLock(savedMode = "default"))
    }

    @Test fun anUnsetOperationIsTheDefaultMode() {
        val state = checkNotNull(AppAccess.opState("CAMERA: default\n", "CAMERA"))
        assertEquals("default", state.mode)
        assertFalse(state.denied)
        assertNull(state.editLock(savedMode = ""))
    }

    @Test fun noOperationsMeansNothingIsSet() {
        val state = checkNotNull(AppAccess.opState("No operations.\n", "CAMERA"))
        assertNull(state.pkg)
        assertNull(state.uid)
        assertEquals("default", state.mode)
        assertFalse(state.denied)
    }

    @Test fun anAnswerAboutSomethingElseIsNotAnAnswer() {
        assertNull(AppAccess.opState("Error: Unknown operation string: CAMERA\n", "CAMERA"))
        assertNull(AppAccess.opState("", "CAMERA"))
    }

    @Test fun anotherOperationsRowIsIgnored() {
        val state = checkNotNull(AppAccess.opState("CAMERA: ignore\nRECORD_AUDIO: allow\n", "RECORD_AUDIO"))
        assertEquals("allow", state.pkg)
        assertFalse(state.denied)
    }

    @Test fun aUidDenialOutranksAnAllowOfThePackagesOwn() {
        val state = checkNotNull(AppAccess.opState("Uid mode: CAMERA: ignore\nCAMERA: allow\n", "CAMERA"))
        assertTrue(state.denied)
        assertEquals("ignore", state.mode)
    }
}
