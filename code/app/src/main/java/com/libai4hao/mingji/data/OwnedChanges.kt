// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * What Mingji changed in one app and still holds: the permissions and app ops it turned off, a restricted
 * standby bucket, a removed battery exemption. The monitor read each back before it was listed, so a
 * change undone elsewhere or an app installed again since is not here.
 */
data class OwnedChange(
    val key: AppKey,
    val permissions: List<String> = emptyList(),
    val ops: List<String> = emptyList(),
    val bucket: Boolean = false,
    val battery: Boolean = false
) {
    /** How many separate changes this app holds. */
    val size: Int get() = permissions.size + ops.size + (if (bucket) 1 else 0) + (if (battery) 1 else 0)

    /** Undoing one change, in the shape [com.libai4hao.mingji.MonitorController.appAccess] takes it. */
    data class Undo(val action: String, val name: String = "")

    val undos: List<Undo>
        get() = permissions.map { Undo("allow", it) } + ops.map { Undo("opAllow", it) } +
            (if (bucket) listOf(Undo("bucketRestore")) else emptyList()) +
            (if (battery) listOf(Undo("batteryRestore")) else emptyList())
}

object OwnedChanges {
    /** The changes in an answer from IProbeService.ownedChanges; anything unreadable reads as none. */
    fun parse(answer: JSONArray?): List<OwnedChange> {
        val out = ArrayList<OwnedChange>()
        for (index in 0 until (answer?.length() ?: 0)) {
            val row = answer?.optJSONObject(index) ?: continue
            val pkg = row.optString("pkg").takeIf { it.isNotEmpty() } ?: continue
            if (!row.has("uid")) continue
            val change = OwnedChange(
                AppKey(row.optInt("uid"), pkg),
                names(row.optJSONArray("permissions")),
                names(row.optJSONArray("ops")),
                row.optBoolean("bucket"),
                row.optBoolean("battery")
            )
            if (change.size > 0) out.add(change)
        }
        return out
    }

    fun parse(answer: JSONObject?): List<OwnedChange> = parse(answer?.optJSONArray("changes"))

    private fun names(array: JSONArray?): List<String> =
        (0 until (array?.length() ?: 0)).mapNotNull { array?.optString(it)?.takeIf(String::isNotEmpty) }
}
