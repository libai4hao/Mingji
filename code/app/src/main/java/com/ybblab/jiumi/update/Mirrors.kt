// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.ybblab.jiumi.update

import android.content.Context
import org.json.JSONObject

/**
 * One place an update can come from: [provider] says how to turn the two addresses into files,
 * [manifest] is the release notes file and [apk] the package, [code] the share code some platforms
 * ask for before they answer.
 *
 * The addresses are the ones the platform shows, not direct links, because a direct link lives for
 * about an hour and cannot be kept in a configuration file.
 */
data class Mirror(
    val id: String,
    val provider: String,
    val manifest: String,
    val apk: String,
    val code: String
) {
    /** Whether this entry names a manifest at all; the GitHub entry leaves it to the repository. */
    val hasManifest: Boolean get() = provider == "github" || manifest.startsWith("https://")
    val hasApk: Boolean get() = provider == "github" || apk.startsWith("https://")
}

/**
 * The mirror list, read from assets/update/mirrors.json so that adding a platform or changing which
 * one comes first is an edit to a configuration file, not to the update code.
 *
 * The whole file is rejected when any entry is unusable: a typo in one entry would otherwise decide
 * silently where updates come from. A rejected or missing file falls back to GitHub alone, which is
 * where every release is published anyway.
 */
object Mirrors {
    /** Providers this build knows how to resolve. A new platform adds one class and one name here. */
    val PROVIDERS = setOf("github", "direct", "lanzou", "pan123")
    private const val ASSET = "update/mirrors.json"

    fun builtIn(context: Context): List<Mirror> =
        runCatching { context.assets.open(ASSET).bufferedReader().use { it.readText() } }
            .mapCatching { parse(it) }
            .getOrElse { githubOnly() }

    fun githubOnly(): List<Mirror> = listOf(Mirror("github", "github", "", "", ""))

    fun parse(json: String): List<Mirror> {
        val root = JSONObject(json)
        val array = root.optJSONArray("mirrors") ?: throw IllegalArgumentException("mirrors missing")
        val mirrors = (0 until array.length()).mapNotNull { index ->
            val o = array.getJSONObject(index)
            if (!o.optBoolean("enabled", true)) return@mapNotNull null
            val id = o.optString("id").trim()
            val provider = o.optString("provider").trim()
            require(id.isNotEmpty()) { "mirror without an id" }
            require(provider in PROVIDERS) { "unknown provider: $provider" }
            Mirror(
                id = id,
                provider = provider,
                manifest = o.optString("manifest").trim(),
                apk = o.optString("apk").trim(),
                code = o.optString("code").trim()
            )
        }
        require(mirrors.isNotEmpty()) { "no enabled mirror" }
        require(mirrors.map { it.id }.toSet().size == mirrors.size) { "duplicate mirror id" }
        mirrors.forEach { mirror ->
            require(mirror.hasManifest) { "mirror ${mirror.id} has no https manifest" }
            require(mirror.hasApk) { "mirror ${mirror.id} has no https apk" }
        }
        return mirrors
    }
}
