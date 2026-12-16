// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import android.content.Context
import org.json.JSONObject

/**
 * The permission groups an app's permissions are shown by (assets/rules/permission_groups.json). One
 * list serves both the single app's page and the overview across apps, so the two never disagree.
 */
object PermissionGroups {
    data class Group(val key: String, val permissions: List<String>)

    /** The groups in the order the rules give them. */
    fun read(context: Context): List<Group> {
        val text = context.assets.open(FILE).bufferedReader().use { it.readText() }
        val rules = JSONObject(text)
        return rules.keys().asSequence().map { key ->
            val names = rules.getJSONArray(key)
            Group(key, List(names.length()) { names.getString(it) })
        }.toList()
    }

    /** Every permission the rules name: what an overview asks the monitor about, and all it can show. */
    fun wanted(groups: List<Group>): List<String> = groups.flatMap { it.permissions }.distinct()

    /** A permission name to the key of the group it belongs to. */
    fun byPermission(groups: List<Group>): Map<String, String> =
        buildMap { groups.forEach { group -> group.permissions.forEach { put(it, group.key) } } }

    private const val FILE = "rules/permission_groups.json"
}
