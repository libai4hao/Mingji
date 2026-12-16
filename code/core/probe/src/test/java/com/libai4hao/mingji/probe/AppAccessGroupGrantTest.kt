// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertFalse
import org.junit.Test

/** Telling a permission held through its group from one the runtime listing says was granted. */
class AppAccessGroupGrantTest {
    private val granted = android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED
    private val declared = arrayOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION")

    @Test
    fun aPermissionTheListingLeavesOutButTheSystemGrantsIsHeldThroughItsGroup() {
        // Coarse location, once fine location is held: the listing says not granted, the package manager
        // says granted.
        val result = AppAccess.grantedThroughGroup(declared, intArrayOf(granted, granted),
            "android.permission.ACCESS_COARSE_LOCATION", listedAllowed = false)

        org.junit.Assert.assertTrue(result)
    }

    @Test
    fun aPermissionTheListingAlreadyGrantsIsNotMarked() {
        assertFalse(AppAccess.grantedThroughGroup(declared, intArrayOf(granted, granted),
            "android.permission.ACCESS_FINE_LOCATION", listedAllowed = true))
    }

    @Test
    fun aPermissionTheSystemDoesNotGrantIsNotMarked() {
        assertFalse(AppAccess.grantedThroughGroup(declared, intArrayOf(granted, 0),
            "android.permission.ACCESS_COARSE_LOCATION", listedAllowed = false))
    }

    @Test
    fun aPermissionThePackageManagerDoesNotListIsNotMarked() {
        assertFalse(AppAccess.grantedThroughGroup(declared, intArrayOf(granted, granted),
            "android.permission.CAMERA", listedAllowed = false))
        assertFalse(AppAccess.grantedThroughGroup(null, null, "android.permission.CAMERA", listedAllowed = false))
    }
}
