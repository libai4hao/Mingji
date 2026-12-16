// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellCatalogTest {
    private fun list(vararg pkgs: String): JSONArray = JSONArray().apply {
        pkgs.forEach { put(JSONObject().put("pkg", it).put("uid", 10_000).put("installed", true)) }
    }

    private fun read(json: JSONObject): List<String> {
        val array = json.getJSONArray("packages")
        return List(array.length()) { array.getJSONObject(it).getString("pkg") }
    }

    @Test
    fun aCacheWrittenBeforeInstallTimesIsNotMergedIntoANewerRead() {
        val saved = JSONObject().put("packages", list("old.one", "old.two")).put("packagesComplete", true)
        val fresh = JSONObject().put("packages", list("new.one")).put("packagesComplete", false).put("format", 2)

        val merged = ShellCatalog.retainCompleteSections(fresh, saved)

        assertTrue(ShellCatalog.isCurrent(merged))
        assertEquals(listOf("new.one"), read(merged))
        assertFalse(merged.getBoolean("packagesComplete"))
    }

    @Test
    fun aCompleteSavedReadStillFillsAPartialNewerOne() {
        val saved = JSONObject().put("packages", list("kept")).put("packagesComplete", true).put("format", 2)
        val fresh = JSONObject().put("packages", list()).put("packagesComplete", false).put("format", 2)

        val merged = ShellCatalog.retainCompleteSections(fresh, saved)

        assertEquals(listOf("kept"), read(merged))
        assertTrue(merged.getBoolean("packagesComplete"))
    }

    @Test
    fun aPartialSavedReadDoesNotReplaceACompleteNewerOne() {
        val saved = JSONObject().put("packages", list("kept")).put("packagesComplete", false).put("format", 2)
        val fresh = JSONObject().put("packages", list("read")).put("packagesComplete", true).put("format", 2)

        val merged = ShellCatalog.retainCompleteSections(fresh, saved)

        assertEquals(listOf("read"), read(merged))
        assertTrue(merged.getBoolean("packagesComplete"))
    }

    @Test
    fun modulesFromAnOlderCacheAreDroppedWithTheRestOfIt() {
        val old = JSONObject().put("pkg", "com.example.apex").put("path", "/apex/com.example.apex")
        val saved = JSONObject().put("packages", list()).put("modules", JSONArray().put(old))
        val fresh = JSONObject().put("packages", list()).put("format", 2)

        val merged = ShellCatalog.retainCompleteSections(fresh, saved)

        assertEquals(0, merged.optJSONArray("modules")?.length() ?: 0)
    }

    @Test
    fun aCacheWithoutTheMarkerIsNotCurrent() {
        assertFalse(ShellCatalog.isCurrent(JSONObject().put("packages", list())))
        assertFalse(ShellCatalog.isCurrent(null))
        assertTrue(ShellCatalog.isCurrent(JSONObject().put("format", ShellCatalog.FORMAT)))
    }
}
