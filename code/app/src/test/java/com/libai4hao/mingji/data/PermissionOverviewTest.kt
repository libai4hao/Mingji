// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class PermissionOverviewTest {
    private val media = PermissionGroups.Group("media",
        listOf("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_EXTERNAL_STORAGE"))
    private val camera = PermissionGroups.Group("camera", listOf("android.permission.CAMERA"))
    private val location = PermissionGroups.Group("location", listOf(
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.ACCESS_BACKGROUND_LOCATION"))

    private fun app(pkg: String, uid: Int, declared: List<String>, granted: List<String>): JSONObject = JSONObject()
        .put("pkg", pkg).put("uid", uid).put("declared", JSONArray(declared)).put("granted", JSONArray(granted))

    @Test
    fun eachAppKeepsWhatItDeclaresAndWhatIsGranted() {
        val apps = PermissionOverview.parse(JSONObject().put("apps", JSONArray().put(
            app("a.b", 10_001, listOf("android.permission.CAMERA"), emptyList()))))

        assertEquals(listOf(AppPermissions(AppKey(10_001, "a.b"), setOf("android.permission.CAMERA"), emptySet())), apps)
    }

    @Test
    fun anAnswerWithoutAppsReadsAsNone() {
        assertEquals(emptyList<AppPermissions>(), PermissionOverview.parse(JSONObject().put("lock", "monitor")))
        assertEquals(emptyList<AppPermissions>(), PermissionOverview.parse(null))
    }

    @Test
    fun aGroupListsOnlyAppsDeclaringOneOfItsPermissionsWithMostGrantsFirst() {
        val apps = listOf(
            AppPermissions(AppKey(1, "z.camera"), setOf("android.permission.CAMERA"), setOf("android.permission.CAMERA")),
            AppPermissions(AppKey(2, "b.media"), setOf("android.permission.READ_MEDIA_IMAGES"),
                setOf("android.permission.READ_MEDIA_IMAGES")),
            AppPermissions(AppKey(3, "a.media"), setOf("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_EXTERNAL_STORAGE"),
                emptySet())
        )

        assertEquals(listOf("b.media", "a.media"), PermissionOverview.section(apps, media).map { it.key.pkg })
        assertEquals(listOf("z.camera"), PermissionOverview.section(apps, camera).map { it.key.pkg })
    }

    @Test
    fun aCountIsTakenWithinTheGroupOnly() {
        val app = AppPermissions(AppKey(4, "c.app"),
            setOf("android.permission.READ_MEDIA_IMAGES", "android.permission.CAMERA"),
            setOf("android.permission.CAMERA"))

        assertEquals(1 to 0, PermissionOverview.counts(app, media))
        assertEquals(1 to 1, PermissionOverview.counts(app, camera))
    }

    @Test
    fun preciseAndApproximateLocationAreOneGrantNotTwo() {
        // The system holds fine location and therefore coarse as well: one grant, plus background.
        val both = AppPermissions(AppKey(5, "d.app"),
            setOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION",
                "android.permission.ACCESS_BACKGROUND_LOCATION"),
            setOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION",
                "android.permission.ACCESS_BACKGROUND_LOCATION"))

        assertEquals(2 to 2, PermissionOverview.counts(both, location))
        // Only the approximate one granted is still one grant.
        val approximate = AppPermissions(AppKey(6, "e.app"),
            setOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION"),
            setOf("android.permission.ACCESS_COARSE_LOCATION"))

        assertEquals(1 to 1, PermissionOverview.counts(approximate, location))
        // Declared and never granted counts as one, not granted.
        val never = AppPermissions(AppKey(7, "f.app"), setOf("android.permission.ACCESS_FINE_LOCATION"), emptySet())

        assertEquals(1 to 0, PermissionOverview.counts(never, location))
    }
}
