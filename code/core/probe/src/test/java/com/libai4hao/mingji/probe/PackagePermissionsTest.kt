// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Test

class PackagePermissionsTest {
    private val wanted = setOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO")
    private val granted = android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED

    @Test
    fun onlyTheAskedPermissionsAreKeptInDeclarationOrder() {
        val (declared, allowed) = PackagePermissions.split(
            arrayOf("android.permission.INTERNET", "android.permission.CAMERA", "android.permission.RECORD_AUDIO"),
            intArrayOf(granted, granted, 0),
            wanted
        )

        assertEquals(listOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO"), declared)
        assertEquals(listOf("android.permission.CAMERA"), allowed)
    }

    @Test
    fun aMissingFlagCountsAsNotGranted() {
        val (declared, allowed) = PackagePermissions.split(
            arrayOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO"),
            intArrayOf(granted),
            wanted
        )

        assertEquals(2, declared.size)
        assertEquals(listOf("android.permission.CAMERA"), allowed)
    }

    @Test
    fun aPackageDeclaringNoneOfThemYieldsNothing() {
        val (declared, allowed) = PackagePermissions.split(arrayOf("android.permission.INTERNET"), intArrayOf(granted), wanted)

        assertEquals(emptyList<String>(), declared)
        assertEquals(emptyList<String>(), allowed)
    }

    @Test
    fun aPackageThatDeclaresNoPermissionsYieldsNothing() {
        val (declared, allowed) = PackagePermissions.split(null, null, wanted)

        assertEquals(emptyList<String>(), declared)
        assertEquals(emptyList<String>(), allowed)
    }
}
