// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.json.JSONObject

/** An app the monitor found holding a special access, or refused one, and whether the phone shipped it. */
data class SpecialAccessApp(val key: AppKey, val system: Boolean)

/** One special access: the apps set to allow it, and the ones set off explicitly (ignored or denied). */
data class SpecialAccessOp(val op: String, val allowed: List<SpecialAccessApp>, val off: List<SpecialAccessApp>)

/**
 * The four special accesses, read once across the phone. Only what the phone reports as set explicitly is
 * here: an app left at the system's default is in neither list.
 */
object SpecialAccess {
    /** The accesses the page lists, in the order it lists them, as the probe names them. */
    val OPS = listOf("SYSTEM_ALERT_WINDOW", "WRITE_SETTINGS", "MANAGE_EXTERNAL_STORAGE", "GET_USAGE_STATS")

    /** The sections to show, one per access this phone reports, with the ones it does not report named apart. */
    data class Report(val ops: List<SpecialAccessOp>, val missing: List<String>) {
        val empty: Boolean get() = ops.all { it.allowed.isEmpty() && it.off.isEmpty() }
    }

    /** Reads an answer from IProbeService.specialAccess; anything unreadable reads as nothing to show. */
    fun parse(answer: JSONObject?): Report {
        val apps = answer?.optJSONArray("apps") ?: return Report(emptyList(), OPS)
        val known = HashMap<String, SpecialAccessApp>()
        for (index in 0 until apps.length()) {
            val row = apps.optJSONObject(index) ?: continue
            val pkg = row.optString("pkg").takeIf { it.isNotEmpty() } ?: continue
            if (!row.has("uid")) continue
            known[pkg] = SpecialAccessApp(AppKey(row.optInt("uid"), pkg), row.optBoolean("system"))
        }
        val missing = answer.strings("missing").toSet()
        val allowed = answer.optJSONObject("ops")
        val off = answer.optJSONObject("opsOff")
        val ops = OPS.filter { it !in missing }.map { op ->
            SpecialAccessOp(op, listed(allowed, op, known), listed(off, op, known))
        }
        return Report(ops, OPS.filter { it in missing })
    }

    private fun JSONObject.strings(name: String): List<String> {
        val rows = optJSONArray(name) ?: return emptyList()
        return (0 until rows.length()).mapNotNull { rows.optString(it).takeIf(String::isNotEmpty) }
    }

    /** The apps of one access, in the order the phone listed them, leaving out any no longer installed. */
    private fun listed(from: JSONObject?, op: String, known: Map<String, SpecialAccessApp>): List<SpecialAccessApp> {
        val rows = from?.optJSONArray(op) ?: return emptyList()
        return (0 until rows.length()).mapNotNull { known[rows.optString(it)] }
    }
}
