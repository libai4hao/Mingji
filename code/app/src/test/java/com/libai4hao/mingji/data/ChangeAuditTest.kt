// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangeAuditTest {
    private fun permissionRow(name: String, allowed: Boolean): JSONObject =
        JSONObject().put("name", name).put("allowed", allowed).put("editable", true)

    @Test
    fun aReadChangesNothing() {
        assertNull(ChangeAudit.actionOf("permissions"))
        assertNull(ChangeAudit.actionOf("ops"))
        assertNull(ChangeAudit.actionOf("network"))
        assertNull(ChangeAudit.actionOf("background"))
        assertNull(ChangeAudit.evaluate("background", "", JSONObject()))
    }

    @Test
    fun turningAPermissionOffIsDoneOnlyWhenTheReadBackShowsItOff() {
        val answer = JSONObject().put("rows", JSONArray().put(permissionRow("android.permission.CAMERA", false)))
        val result = ChangeAudit.evaluate("deny", "android.permission.CAMERA", answer)!!
        assertEquals(ChangeAudit.Result("permissionOff", true, "DONE", "android.permission.CAMERA"), result)

        val still = JSONObject().put("rows", JSONArray().put(permissionRow("android.permission.CAMERA", true)))
        val failed = ChangeAudit.evaluate("deny", "android.permission.CAMERA", still)!!
        assertFalse(failed.ok)
        assertEquals("FAILED", failed.status)
    }

    @Test
    fun turningAPermissionBackOnIsAnUndoAction() {
        val answer = JSONObject().put("rows", JSONArray().put(permissionRow("android.permission.CAMERA", true)))
        val result = ChangeAudit.evaluate("allow", "android.permission.CAMERA", answer)!!
        assertEquals("permissionOn", result.action)
        assertTrue(result.ok)
        assertTrue(result.action in ChangeAudit.UNDOES)
    }

    @Test
    fun aChangeThatNeverReachedTheMonitorIsUnverified() {
        assertEquals(ChangeAudit.Result("permissionOff", false, "UNVERIFIED", "android.permission.CAMERA"),
            ChangeAudit.evaluate("deny", "android.permission.CAMERA", null))
        val locked = ChangeAudit.evaluate("opDeny", "RUN_IN_BACKGROUND", JSONObject().put("lock", "monitor"))!!
        assertEquals("NOT_APPLIED", locked.status)
        assertFalse(locked.ok)
    }

    @Test
    fun anOpIsJudgedByItsRowAlone() {
        val answer = JSONObject().put("lock", "").put("ops", JSONArray().put(
            JSONObject().put("op", "RUN_IN_BACKGROUND").put("mode", "deny").put("allowed", false)))
        val result = ChangeAudit.evaluate("opDeny", "RUN_IN_BACKGROUND", answer)!!
        assertEquals(ChangeAudit.Result("opOff", true, "DONE", "RUN_IN_BACKGROUND"), result)
        val missed = ChangeAudit.evaluate("opDeny", "WRITE_SETTINGS", answer)!!
        assertFalse(missed.ok)
        assertEquals("FAILED", missed.status)
    }

    @Test
    fun denyingEverythingIsDoneWhenNothingIsLockedAndNothingFailed() {
        val ok = ChangeAudit.evaluate("denyAll", "", JSONObject().put("lock", "").put("failed", JSONArray()))!!
        assertEquals(ChangeAudit.Result("permissionAllOff", true, "DONE", null), ok)
        val failed = ChangeAudit.evaluate("denyAll", "", JSONObject().put("failed", JSONArray().put("a.b")))!!
        assertFalse(failed.ok)
        val locked = ChangeAudit.evaluate("restoreAll", "", JSONObject().put("lock", "monitor"))!!
        assertEquals("NOT_APPLIED", locked.status)
    }

    @Test
    fun networkAndBackgroundChangesAreReadBackByTheirFlags() {
        val blocked = JSONObject().put("lock", "").put("allowed", false).put("failed", false)
        assertEquals(ChangeAudit.Result("networkDeny", true, "DONE", null),
            ChangeAudit.evaluate("networkDeny", "", blocked))
        assertFalse(ChangeAudit.evaluate("networkDeny", "", JSONObject().put("allowed", true).put("failed", false))!!.ok)
        assertTrue(ChangeAudit.evaluate("networkAllow", "", JSONObject().put("allowed", true))!!.ok)
        assertEquals("bucketRestrict", ChangeAudit.actionOf("bucketRestrict"))
        assertTrue(ChangeAudit.evaluate("bucketRestrict", "", JSONObject().put("lock", "").put("failed", false))!!.ok)
        assertFalse(ChangeAudit.evaluate("batteryRemove", "", JSONObject().put("lock", "").put("failed", true))!!.ok)
    }
}