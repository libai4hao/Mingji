// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnedChangesTest {
    private fun row(pkg: String, permissions: List<String> = emptyList(), ops: List<String> = emptyList(),
                    bucket: Boolean = false, battery: Boolean = false): JSONObject = JSONObject()
        .put("pkg", pkg).put("uid", 10_100).put("installedAt", 1L)
        .put("permissions", JSONArray(permissions)).put("ops", JSONArray(ops))
        .put("bucket", bucket).put("battery", battery)

    @Test
    fun eachAppKeepsItsChangesAndHowToUndoThem() {
        val changes = OwnedChanges.parse(JSONArray().put(row("a.b",
            permissions = listOf("android.permission.CAMERA"), ops = listOf("SYSTEM_ALERT_WINDOW"), bucket = true)))

        assertEquals(listOf(OwnedChange(AppKey(10_100, "a.b"),
            permissions = listOf("android.permission.CAMERA"), ops = listOf("SYSTEM_ALERT_WINDOW"),
            bucket = true)), changes)
        assertEquals(listOf(
            OwnedChange.Undo("allow", "android.permission.CAMERA"),
            OwnedChange.Undo("opAllow", "SYSTEM_ALERT_WINDOW"),
            OwnedChange.Undo("bucketRestore")
        ), changes.single().undos)
    }

    @Test
    fun aRowWithoutChangesOrAPackageIsLeftOut() {
        val changes = OwnedChanges.parse(JSONArray().put(row("a.b")).put(JSONObject().put("uid", 10_100)))

        assertTrue(changes.isEmpty())
    }

    @Test
    fun anAnswerWithoutARunningMonitorReadsAsNone() {
        assertTrue(OwnedChanges.parse(JSONObject().put("lock", "monitor")).isEmpty())
        assertTrue(OwnedChanges.parse(null as JSONObject?).isEmpty())
    }

    @Test
    fun theBatteryExemptionIsRestoredOnItsOwn() {
        val change = OwnedChanges.parse(JSONArray().put(row("a.b", battery = true))).single()

        assertEquals(1, change.size)
        assertEquals(listOf(OwnedChange.Undo("batteryRestore")), change.undos)
    }
}
