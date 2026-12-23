// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Report categories, watched operations and traced methods, from assets/rules/access_categories.json. */
class AccessRules(
    val categories: List<Category>,
    val groups: List<Group> = emptyList(),
    /** IContentProvider transaction codes and their operation names. */
    val providerOperations: Map<Int, String> = emptyMap(),
    /** Operations the system also notes when it only checks an app's rights; their refusals say nothing. */
    val checkedOps: Set<String> = emptySet(),
    /** Operations used only while the system marks them active; their plain notes are checks. */
    val activeOnlyOps: Set<String> = emptySet(),
    /** Operations whose notes count as use only beside a traced call of the same category; see [callConfirmedOps]. */
    val callConfirmedOps: Set<String> = emptySet()
) {
    data class Category(val id: String, val ops: List<String>, val calls: List<String>, val recordedAs: List<String>)
    /** [icon] names the group's symbol in the app. */
    data class Group(val id: String, val categories: List<String>, val icon: String = "")

    fun groupOf(category: String): Group? = groups.firstOrNull { category in it.categories }

    private val categoryByOp = categories.flatMap { c -> c.ops.map { it to c.id } }.toMap()
    private val categoryByCall = categories.flatMap { c -> c.calls.map { it to c.id } }.toMap()

    val ops: List<String> get() = categories.flatMap { it.ops }
    val calls: List<String> get() = categories.flatMap { it.calls }

    fun categoryOf(op: String): String? = categoryByOp[op]

    fun categoryOfCall(iface: String, method: String): String? =
        categoryByCall["$iface.$method"] ?: categoryByCall["$iface.*"]

    /**
     * Categories whose AppOps records count as the system having recorded a call of [category];
     * empty when the system has no record that could cover it.
     */
    fun recordedAs(category: String): Set<String> {
        val own = categories.firstOrNull { it.id == category } ?: return emptySet()
        val candidates = own.recordedAs.ifEmpty { listOf(own.id) }
        return candidates.filter { id -> categories.any { it.id == id && it.ops.isNotEmpty() } }.toSet()
    }

    /**
     * The monitor's configuration for [profile]: the watched operations are always on, the connection
     * table is always read (at the profile's interval), and call tracing and per-connection byte
     * counting follow the profile. The JSON fields are the same whichever profile is picked.
     */
    fun monitorConfig(
        profile: CollectionProfile,
        spoolLimitMb: Int,
        exclusions: JSONArray,
        spoolKey: String? = null
    ): String = JSONObject()
        .put("ops", JSONArray(ops))
        .put("calls", JSONObject().put("enabled", profile.callTracing).put("methods", JSONArray(calls))
            .put("providerOperations", JSONObject(providerOperations.mapKeys { it.key.toString() })))
        .put("network", JSONObject().put("enabled", true).put("intervalMs", profile.connectionPollMs).put("packets", profile.packets))
        .put("exclusions", exclusions)
        .put("spool", JSONObject().put("limitMb", spoolLimitMb))
        // The app's public key: with it the monitor seals spool events, without it lines stay plain.
        .apply { if (!spoolKey.isNullOrEmpty()) put("spoolKey", spoolKey) }
        .toString()

    companion object {
        /**
         * How often the monitor reads the socket tables with no profile chosen; five seconds is what
         * the READMEs promise and what the monitor falls back to. Shorter connections may be missed;
         * the collection profiles in [CollectionProfile] stretch this interval.
         */
        const val CONNECTION_POLL_MS = 5_000L

        fun load(context: Context): AccessRules =
            parse(context.assets.open("rules/access_categories.json").bufferedReader().use { it.readText() })

        fun parse(text: String): AccessRules {
            val root = JSONObject(text)
            val list = root.getJSONArray("categories")
            fun JSONObject.strings(key: String) = optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            val groups = root.optJSONArray("groups") ?: JSONArray()
            val categories = (0 until list.length()).map { i ->
                val item = list.getJSONObject(i)
                val id = item.getString("id")
                // A category that names neither, or that writes a list and leaves it empty, would
                // silently match nothing. The contract check refuses the same files.
                require(item.has("ops") || item.has("calls")) { "access_categories.json: $id has neither ops nor calls" }
                require(!item.has("ops") || item.getJSONArray("ops").length() > 0) { "access_categories.json: $id has an empty ops list" }
                require(!item.has("calls") || item.getJSONArray("calls").length() > 0) { "access_categories.json: $id has an empty calls list" }
                Category(id, item.strings("ops"), item.strings("calls"), item.strings("recordedAs"))
            }
            require(categories.isNotEmpty()) { "access_categories.json: no categories" }
            return AccessRules(
                categories,
                (0 until groups.length()).map { i ->
                    val item = groups.getJSONObject(i)
                    Group(item.getString("id"), item.strings("categories"), item.optString("icon"))
                },
                root.optJSONObject("providerOperations")?.let { o ->
                    o.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { it to o.getString(k) } }.toMap()
                }.orEmpty(),
                root.strings("checkedOps").toSet(),
                root.strings("activeOnlyOps").toSet(),
                root.strings("callConfirmedOps").toSet()
            )
        }
    }
}
