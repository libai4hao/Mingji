// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpecialAccessTest {
    private fun app(pkg: String, uid: Int, system: Boolean = false): JSONObject =
        JSONObject().put("pkg", pkg).put("uid", uid).put("system", system)

    private fun answer(): JSONObject = JSONObject()
        .put("apps", JSONArray()
            .put(app("a.overlay", 10_001))
            .put(app("b.system", 10_002, system = true))
            .put(app("c.usage", 10_003)))
        .put("ops", JSONObject()
            .put("SYSTEM_ALERT_WINDOW", JSONArray().put("a.overlay").put("b.system"))
            .put("GET_USAGE_STATS", JSONArray().put("c.usage")))
        .put("opsOff", JSONObject().put("WRITE_SETTINGS", JSONArray().put("a.overlay")))
        .put("missing", JSONArray())

    @Test
    fun eachReportedAccessListsTheAppsAllowedAndTheOnesSetOff() {
        val report = SpecialAccess.parse(answer())

        assertEquals(SpecialAccess.OPS, report.ops.map { it.op })
        assertEquals(listOf(AppKey(10_001, "a.overlay"), AppKey(10_002, "b.system")),
            report.ops.first().allowed.map { it.key })
        // OPS order: overlay, settings, all files, usage.
        assertEquals(listOf(AppKey(10_001, "a.overlay")), report.ops[1].off.map { it.key })
        assertTrue(report.ops[2].allowed.isEmpty())
        assertTrue(report.ops.first().allowed[1].system)
    }

    @Test
    fun anAccessThePhoneDoesNotReportIsNamedApart() {
        val answer = answer().put("missing", JSONArray().put("MANAGE_EXTERNAL_STORAGE"))

        val report = SpecialAccess.parse(answer)

        assertEquals(listOf("MANAGE_EXTERNAL_STORAGE"), report.missing)
        assertTrue(report.ops.none { it.op == "MANAGE_EXTERNAL_STORAGE" })
    }

    @Test
    fun anAppNoLongerListedIsLeftOut() {
        val answer = answer().put("ops", JSONObject().put("GET_USAGE_STATS", JSONArray().put("gone.app")))

        assertTrue(SpecialAccess.parse(answer).ops.first { it.op == "GET_USAGE_STATS" }.allowed.isEmpty())
    }

    @Test
    fun nothingReadableMeansNothingToShow() {
        assertTrue(SpecialAccess.parse(null).empty)
        assertTrue(SpecialAccess.parse(JSONObject().put("lock", "monitor")).empty)
        assertEquals(SpecialAccess.OPS, SpecialAccess.parse(null).missing)
    }
}
