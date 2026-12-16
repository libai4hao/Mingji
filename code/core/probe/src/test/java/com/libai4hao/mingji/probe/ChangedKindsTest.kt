// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ledger is grouped by app identity, and only what can still be in effect is kept. */
class ChangedKindsTest {
    private fun saved(vararg entries: Pair<String, JSONObject>): JSONObject =
        JSONObject().apply { entries.forEach { (key, value) -> put(key, value) } }

    @Test
    fun oneAppKeepsWhatEachKindRecorded() {
        val kinds = changedKinds(saved(
            "permissions:10001:1:a.b" to JSONObject().put("android.permission.CAMERA", true),
            "background:10001:1:a.b" to JSONObject().put("bucket", 30),
            "permissions:10002:1:c.d" to JSONObject().put("android.permission.RECORD_AUDIO", true)
        ))

        assertEquals(listOf("10001:1:a.b", "10002:1:c.d"), kinds.keys.toList())
        assertEquals(setOf("permissions", "background"), kinds.getValue("10001:1:a.b").keys().asSequence().toSet())
    }

    @Test
    fun networkRulesAndAnEmptyEntryAreLeftOut() {
        val kinds = changedKinds(saved(
            "network:10001:1:a.b" to JSONObject().put("", 120),
            "ops:10001:1:a.b" to JSONObject()
        ))

        assertTrue(kinds.isEmpty())
    }

    @Test
    fun anEmptyLedgerHasNoApps() {
        assertTrue(changedKinds(JSONObject()).isEmpty())
    }
}
