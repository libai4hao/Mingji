// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.ybblab.jiumi.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The rule files as they ship: they load, and keep protecting and tracking what they should. */
class RulesLoadTest {
    private fun rule(name: String) = File("src/main/assets/rules/$name").readText()

    @Test
    fun theManagementRulesLoad() {
        ManageRules.parse(rule("manage.json"))
    }

    @Test
    fun everyAccessCategoryTracksSomething() {
        val rules = AccessRules.parse(rule("access_categories.json"))
        assertTrue(rules.categories.isNotEmpty())
        assertTrue(rules.categories.all { it.ops.isNotEmpty() || it.calls.isNotEmpty() })
    }

    @Test
    fun aListThatIsMissingIsRefused() {
        val withoutProtected = JSONObject(rule("manage.json"))
        withoutProtected.remove("protectedPackages")
        assertTrue(runCatching { ManageRules.parse(withoutProtected.toString()) }.isFailure)
    }

    @Test
    fun aCategoryThatTracksNothingIsRefused() {
        val root = JSONObject(rule("access_categories.json"))
        val first = root.getJSONArray("categories").getJSONObject(0)
        first.remove("ops")
        first.remove("calls")
        assertTrue(runCatching { AccessRules.parse(root.toString()) }.isFailure)
    }

    @Test
    fun aListThatIsWrittenButEmptyIsRefused() {
        val root = JSONObject(rule("access_categories.json"))
        val first = root.getJSONArray("categories").getJSONObject(0)
        // The other list is not empty: what is refused is the list written as empty, as the contract check does.
        first.put("ops", JSONArray()).put("calls", JSONArray().put("getLastKnownLocation"))
        assertTrue(runCatching { AccessRules.parse(root.toString()) }.isFailure)
    }
}
