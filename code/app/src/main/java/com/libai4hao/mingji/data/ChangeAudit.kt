// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Turns a change made through appAccess, background or network management, together with the
 * monitor's read-back answer, into the row [MingjiStore.UserAction] the audit keeps. Every attempt
 * is recorded, including one that was refused or never reached the monitor; [Result.ok] is true
 * only when the answer shows the change in effect.
 */
object ChangeAudit {
    data class Result(val action: String, val ok: Boolean, val status: String, val detail: String?)

    /** The audit action id for a request, or null for a read that changes nothing. */
    fun actionOf(request: String): String? = when (request) {
        "allow" -> "permissionOn"
        "deny" -> "permissionOff"
        "denyAll" -> "permissionAllOff"
        "restoreAll" -> "permissionRestoreAll"
        "opAllow" -> "opOn"
        "opDeny" -> "opOff"
        "networkDeny" -> "networkDeny"
        "networkAllow" -> "networkAllow"
        "bucketRestrict" -> "bucketRestrict"
        "bucketRestore" -> "bucketRestore"
        "batteryRemove" -> "batteryRemove"
        "batteryRestore" -> "batteryRestore"
        "forceStop" -> "forceStop"
        else -> null
    }

    /** Actions that undo or reverse an earlier limiting action, so an effect comparison stops there. */
    val UNDOES: Set<String> = setOf(
        "permissionOn", "permissionRestoreAll", "opOn", "bucketRestore", "batteryRestore", "networkAllow",
        "forceStop"
    )

    /**
     * Evaluates [request] on [target] (a permission name, an app op, or empty) from the monitor's
     * [answer]. Null for a read action; a null answer is a change that got no reply (unverified).
     */
    fun evaluate(request: String, target: String, answer: JSONObject?): Result? {
        val action = actionOf(request) ?: return null
        val detail = when (request) {
            "allow", "deny", "opAllow", "opDeny" -> target.takeIf { it.isNotEmpty() }
            else -> null
        }
        if (answer == null) return Result(action, false, "UNVERIFIED", detail)
        val lock = answer.opt("lock") as? String ?: ""
        // A list of what failed counts only when it names something; a flag counts when true.
        val failed = when (val f = answer.opt("failed")) {
            is JSONArray -> f.length() > 0
            is Boolean -> f
            else -> false
        }
        val ok = when (request) {
            "allow", "deny" -> {
                val row = rows(answer, "rows", "name", target)
                row != null && row.optBoolean("allowed") == (request == "allow")
            }
            "denyAll", "restoreAll" -> lock.isEmpty() && !failed
            "opAllow", "opDeny" -> {
                val row = rows(answer, "ops", "op", target)
                row != null && row.optBoolean("allowed") == (request == "opAllow")
            }
            "networkDeny", "networkAllow" ->
                lock.isEmpty() && !answer.optBoolean("failed") && answer.optBoolean("allowed") == (request == "networkAllow")
            "bucketRestrict", "bucketRestore", "batteryRemove", "batteryRestore", "forceStop" ->
                lock.isEmpty() && !answer.optBoolean("failed")
            else -> false
        }
        val status = when {
            ok -> "DONE"
            lock.isNotEmpty() -> "NOT_APPLIED"
            else -> "FAILED"
        }
        return Result(action, ok, status, detail)
    }

    private fun rows(answer: JSONObject, key: String, idKey: String, id: String): JSONObject? {
        val array: JSONArray = answer.optJSONArray(key) ?: return null
        for (i in 0 until array.length()) {
            val row = array.optJSONObject(i) ?: continue
            if (row.optString(idKey) == id) return row
        }
        return null
    }
}