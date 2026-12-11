// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.ybblab.jiumi.data

import org.json.JSONArray
import org.json.JSONObject

/** What one app answered: the asked permissions it declares, and which of those the system holds as granted. */
data class AppPermissions(
    val key: AppKey, val declared: Set<String>, val granted: Set<String>,
    /** Shipped with the phone's system image, so its own services can be left out of a view. */
    val system: Boolean = false
)

/**
 * The permissions the apps on the phone declare, read in one call, shown by group. Only the permissions
 * named by [PermissionGroups] are asked for, so an app with none of them is not listed at all.
 */
object PermissionOverview {
    /** Reads the monitor's answer: {"apps":[{"pkg","uid","declared":[…],"granted":[…]}],"truncated":bool}. */
    fun parse(json: JSONObject?): List<AppPermissions> {
        val apps = json?.optJSONArray("apps") ?: return emptyList()
        return (0 until apps.length()).mapNotNull { index ->
            val app = apps.optJSONObject(index) ?: return@mapNotNull null
            val pkg = app.optString("pkg").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val uid = app.optInt("uid", -1).takeIf { it >= 0 } ?: return@mapNotNull null
            AppPermissions(AppKey(uid, pkg), names(app.optJSONArray("declared")), names(app.optJSONArray("granted")),
                app.optBoolean("system"))
        }
    }

    /**
     * [apps] that declare at least one permission of [group], most grants first. Equal counts keep the
     * order they came in, which is the monitor's: apps the person installed before the phone's own.
     */
    fun section(apps: List<AppPermissions>, group: PermissionGroups.Group): List<AppPermissions> {
        val permissions = group.permissions.toSet()
        return apps.filter { app -> app.declared.any(permissions::contains) }
            .sortedByDescending { app -> app.granted.count(permissions::contains) }
    }

    /** How many of [group]'s permissions [app] declares, and how many of those are granted. */
    fun counts(app: AppPermissions, group: PermissionGroups.Group): Pair<Int, Int> {
        val permissions = group.permissions.toSet()
        return app.declared.count(permissions::contains) to app.granted.count(permissions::contains)
    }

    private fun names(array: JSONArray?): Set<String> {
        if (array == null) return emptySet()
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotEmpty) }.toSet()
    }
}
