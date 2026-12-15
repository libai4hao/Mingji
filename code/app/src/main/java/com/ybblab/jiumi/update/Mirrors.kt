// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.ybblab.jiumi.update

import android.content.Context
import org.json.JSONObject

/**
 * One place an update can come from: [provider] says how to turn the two addresses into files,
 * [manifest] is the release notes file, [apk] the package and [code] a share code, for a platform
 * that asks for one before it answers; no provider this build has asks.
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
    /** Whether this entry names a manifest, either its own or the repository's latest release. */
    val hasManifest: Boolean get() = provider == "github" || manifest.startsWith("https://")
    /** Whether this entry names a package, either its own or the one the release points at. */
    val hasApk: Boolean get() = provider == "github" || apk.startsWith("https://")
}

/**
 * A page a person opens to download by hand, for a platform the app cannot fetch by itself: some
 * file hosts answer only a browser that runs their script first, so the app hands the page over
 * instead of pretending to resolve it.
 */
data class DownloadPage(val id: String, val name: String, val url: String) {
    /** The host, shown under the name so it is clear where the link goes before it is opened. */
    val host: String get() = runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault("")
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
    val PROVIDERS = setOf("github", "direct")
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
            // An address that is present but not HTTPS is a typo, not an omission: refuse it here
            // rather than leave it out quietly and let the entry fall back to the other address.
            require(mirror.manifest.isBlank() || mirror.manifest.startsWith("https://")) {
                "mirror ${mirror.id} has a manifest that is not https"
            }
            require(mirror.apk.isBlank() || mirror.apk.startsWith("https://")) {
                "mirror ${mirror.id} has an apk that is not https"
            }
            // A mirror may carry either file alone: where the notes are readable is not always where
            // the package is reachable. It has to carry one of them.
            require(mirror.provider == "github" || mirror.hasManifest || mirror.hasApk) {
                "mirror ${mirror.id} gives neither a manifest nor an apk"
            }
        }
        return mirrors
    }

    /**
     * The pages offered for a hand download, in the order the configuration puts them. A page is a
     * convenience beside the update itself, so one unusable entry is left out rather than taking the
     * others down with it; a missing list is simply no page to offer.
     */
    fun pages(context: Context): List<DownloadPage> =
        runCatching { context.assets.open(ASSET).bufferedReader().use { it.readText() } }
            .mapCatching { parsePages(it) }
            .getOrElse { emptyList() }

    fun parsePages(json: String): List<DownloadPage> = runCatching {
        val array = JSONObject(json).optJSONArray("downloadPages") ?: return emptyList()
        val seen = mutableSetOf<String>()
        (0 until array.length()).mapNotNull { index ->
            val o = runCatching { array.getJSONObject(index) }.getOrNull() ?: return@mapNotNull null
            if (!o.optBoolean("enabled", true)) return@mapNotNull null
            val id = o.optString("id").trim()
            val name = o.optString("name").trim()
            val url = o.optString("url").trim()
            if (id.isEmpty() || name.isEmpty() || !url.startsWith("https://")) return@mapNotNull null
            if (!seen.add(id)) return@mapNotNull null
            DownloadPage(id, name, url)
        }
    }.getOrElse { emptyList() }
}
