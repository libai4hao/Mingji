// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Which of the permissions the app cares about each installed package declares, and whether each is
 * granted, read from the package manager instead of one `dumpsys package` per app. The app names both
 * lists, so the answer holds only those packages that declare at least one of those permissions.
 *
 * The calling user's view is read: the monitor runs as the shell for the user the app runs as.
 */
internal object PackagePermissions {
    /** The most packages one call reads; the rest are reported as cut rather than silently dropped. */
    const val MAX_PACKAGES = 800

    private val name = Regex("""[A-Za-z0-9_.]+""")

    /** JSON {"apps":[{"pkg","uid","system","declared":[…],"granted":[…]}],"truncated":bool}. */
    fun read(pm: PackageManager, packages: List<String>, wanted: List<String>): JSONObject {
        val asked = wanted.map(String::trim).filter(name::matches).distinct().toSet()
        val named = packages.map(String::trim).filter(name::matches).distinct()
        val apps = JSONArray()
        for (pkg in named.take(MAX_PACKAGES)) {
            val info = runCatching { pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS) }.getOrNull() ?: continue
            val (declared, granted) = split(info.requestedPermissions, info.requestedPermissionsFlags, asked)
            if (declared.isEmpty()) continue
            val app = info.applicationInfo
            apps.put(JSONObject().put("pkg", pkg).put("uid", app?.uid ?: -1)
                // Shipping with the phone's system image, which separates its own services from the apps
                // a person installed; the app lets the second kind be shown alone.
                .put("system", app != null && app.flags and ApplicationInfo.FLAG_SYSTEM != 0)
                .put("declared", JSONArray(declared)).put("granted", JSONArray(granted)))
        }
        return JSONObject().put("apps", apps).put("truncated", named.size > MAX_PACKAGES)
    }

    /**
     * [requested] cut to [wanted], in declaration order, and the part of it the system reports as
     * granted. A flag missing for a permission counts as not granted.
     */
    fun split(requested: Array<String>?, flags: IntArray?, wanted: Set<String>): Pair<List<String>, List<String>> {
        if (requested == null) return emptyList<String>() to emptyList()
        val declared = ArrayList<String>()
        val granted = ArrayList<String>()
        requested.forEachIndexed { index, permission ->
            if (permission !in wanted) return@forEachIndexed
            declared.add(permission)
            if ((flags?.getOrNull(index) ?: 0) and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0) granted.add(permission)
        }
        return declared to granted
    }
}
