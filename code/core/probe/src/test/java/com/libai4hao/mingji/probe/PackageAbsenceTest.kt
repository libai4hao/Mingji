// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the user's installed list says about an uninstall the package manager reported as done. */
class PackageAbsenceTest {
    @Test
    fun aListWithoutTheAppSaysTheUninstallTookEffect() {
        assertNull(absenceFailure("package:com.a.settings\npackage:com.b.notes\n", PKG))
    }

    @Test
    fun aListStillNamingTheAppSaysItDidNot() {
        assertEquals(
            PackageChangeFailure.NOT_APPLIED,
            absenceFailure("package:com.example.chat uid:10123\n", PKG)
        )
    }

    @Test
    fun aListThatCouldNotBeReadLeavesTheResultUnconfirmed() {
        assertEquals(PackageChangeFailure.UNVERIFIED, absenceFailure(null, PKG))
    }

    private companion object {
        const val PKG = "com.example.chat"
    }
}
