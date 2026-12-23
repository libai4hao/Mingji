// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import android.content.Context
import org.json.JSONObject

/** Which metric a change is observed by, and the permission-to-category map, from assets/rules/effects.json. */
class EffectsRules(val actions: Map<String, Rule>, val permissions: Map<String, String>) {
    enum class Measure { ACCESS, BACKGROUND, NETWORK, ALL }

    /** [partial]: the system shows only part of this metric (silent op denial, limited firewall view, bytes by profile). */
    data class Rule(val measure: Measure, val partial: Boolean)

    fun rule(action: String): Rule? = actions[action]

    /** The report category a dangerous permission's access is recorded under, or null when unlisted. */
    fun categoryOf(permission: String): String? = permissions[permission]

    companion object {
        val NONE = EffectsRules(emptyMap(), emptyMap())

        fun load(context: Context): EffectsRules =
            parse(context.assets.open("rules/effects.json").bufferedReader().use { it.readText() })

        fun parse(text: String): EffectsRules {
            val root = JSONObject(text)
            val actions = root.optJSONObject("actions") ?: JSONObject()
            val rules = buildMap {
                for (name in actions.keys()) {
                    val row = actions.optJSONObject(name) ?: continue
                    val measure = Measure.entries.firstOrNull { it.name == row.optString("measure").uppercase() } ?: continue
                    put(name, Rule(measure, row.optBoolean("partial")))
                }
            }
            val permissions = root.optJSONObject("permissions")?.let { o ->
                o.keys().asSequence().associateWith { o.optString(it) }.filterValues { it.isNotEmpty() }
            }.orEmpty()
            return EffectsRules(rules, permissions)
        }
    }
}