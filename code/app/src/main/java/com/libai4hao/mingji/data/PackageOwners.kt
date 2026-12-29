// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import android.content.pm.PackageManager
import java.util.concurrent.ConcurrentHashMap

/** Resolves UID-only records to a package only when that UID has exactly one known package. */
class PackageOwners(
    private val pm: PackageManager,
    private val catalogPackages: (Int) -> List<String>,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private data class Snapshot(val packages: List<String>, val readAt: Long)
    private data class Combined(val visible: List<String>, val catalog: List<String>, val all: List<String>)
    private val cache = ConcurrentHashMap<Int, Snapshot>()
    private val combined = ConcurrentHashMap<Int, Combined>()

    fun ownerOf(uid: Int, process: String?): String? {
        val system = uid % PER_USER_RANGE == SYSTEM_UID
        if (process == "system_server" && system) return "android"
        val packages = packagesOf(uid)
        return packages.firstOrNull { process == it || process?.startsWith("$it:") == true }
            ?: packages.singleOrNull()?.takeUnless { system }
    }

    fun packagesOf(uid: Int): List<String> {
        if (uid < 0) return emptyList()
        // Called for every record of a report; reuse the combined answer while both inputs are the
        // same lists (the visible list until its cache expires, the catalog list until reindexed).
        val visible = visiblePackages(uid)
        val catalog = catalogPackages(uid)
        combined[uid]?.let { if (it.visible === visible && it.catalog === catalog) return it.all }
        val all = if (catalog.isEmpty()) visible else (visible + catalog).distinct()
        combined[uid] = Combined(visible, catalog, all)
        return all
    }

    private fun visiblePackages(uid: Int): List<String> {
        val now = clock()
        cache[uid]?.let { if (now - it.readAt in 0 until CACHE_MS) return it.packages }
        val packages = runCatching { pm.getPackagesForUid(uid) }.getOrNull().orEmpty().toList()
        cache[uid] = Snapshot(packages, now)
        return packages
    }

    private companion object {
        const val SYSTEM_UID = 1000
        const val PER_USER_RANGE = 100_000
        const val CACHE_MS = 60_000L
    }
}
