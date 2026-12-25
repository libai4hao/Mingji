// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import android.annotation.SuppressLint
import android.content.pm.PackageManager

/**
 * What changed after an app update. The permissions are what the system declares for the installed
 * package (reported, not observed); what was newly seen afterwards (categories, background behavior,
 * domains) comes only from records kept around the update, and is never concluded when the stretch
 * before the update had no monitoring coverage or no record of the app.
 */
object UpdateWatch {
    const val BEFORE_MS = 30L * 24 * 3_600_000L

    /** One package as the system reports it at capture time. */
    data class Captured(
        val pkg: String, val versionCode: Long, val firstInstallTime: Long, val updatedAt: Long,
        val permissions: List<String>
    )

    data class Observed(
        val downgrade: Boolean,
        val addedPermissions: List<String>,
        val newCategories: List<String>,
        val newBackground: List<String>,
        val newDomains: List<String>,
        val baselineInsufficient: Boolean,
        /** Whether any domain lookup of the app was kept after the update; without one domains cannot be compared. */
        val dnsRecordedAfter: Boolean
    )

    /**
     * Compares [current] with the stored baseline: a newer version code with the same first install
     * time is an update (a lower one is a downgrade); a changed first install time is a reinstall and
     * only resets the baseline. The first sight of a package only writes a baseline.
     */
    fun diff(pkg: String, baseline: MingjiStore.UpdateBaseline?, current: Captured, now: Long):
        Pair<MingjiStore.UpdateBaseline, MingjiStore.UpdateNote?>? {
        if (current.pkg != pkg) return null
        val fresh = MingjiStore.UpdateBaseline(pkg, current.versionCode, current.updatedAt, current.permissions, now, current.firstInstallTime)
        if (baseline == null) return fresh to null
        if (current.firstInstallTime != baseline.firstInstallTime) return fresh to null
        return when {
            current.versionCode > baseline.versionCode -> fresh to MingjiStore.UpdateNote(
                pkg, baseline.versionCode, current.versionCode, current.updatedAt,
                current.permissions.filterNot { it in baseline.permissions.toSet() }.sorted(), now
            )
            current.versionCode < baseline.versionCode -> fresh to MingjiStore.UpdateNote(
                pkg, baseline.versionCode, current.versionCode, current.updatedAt, emptyList(), now
            )
            else -> {
                val sameFacts = baseline.versionCode == current.versionCode && baseline.updatedAt == current.updatedAt &&
                    baseline.permissions == current.permissions && baseline.firstInstallTime == current.firstInstallTime
                if (sameFacts) null else fresh to null
            }
        }
    }

    /**
     * One batch read of the installed packages (permissions only, never the APK contents or native
     * libraries). Packages the caller skips, and those excluded from monitoring, keep no baseline.
     */
    @SuppressLint("QueryPermissionsNeeded")
    fun capture(pm: PackageManager, store: MingjiStorage, skip: (pkg: String, uid: Int) -> Boolean, now: Long): Int {
        val infos = runCatching { pm.getInstalledPackages(PackageManager.GET_PERMISSIONS) }.getOrNull() ?: return 0
        val baselines = store.updateBaselines().associateBy { it.pkg }
        var notes = 0
        for (info in infos) {
            val pkg = info.packageName ?: continue
            val uid = info.applicationInfo?.uid ?: continue
            if (skip(pkg, uid)) continue
            val current = Captured(pkg, info.longVersionCode, info.firstInstallTime, info.lastUpdateTime,
                info.requestedPermissions?.filterNotNull().orEmpty())
            val result = diff(pkg, baselines[pkg], current, now) ?: continue
            val (baseline, note) = result
            runCatching { store.saveUpdateBaseline(baseline) }
            if (note != null) {
                runCatching { store.insertUpdateNote(note) }
                notes++
            }
        }
        return notes
    }

    private fun unattended(state: String?, screen: Boolean?): Boolean =
        screen == false || state in setOf("fgsvc", "bg", "cch", "gone")

    /**
     * What was newly seen after [note]'s update, from the stored records of [uid] around it.
     * [quality] is how each source was watched over a window holding the whole comparison (see
     * [ObservationQuality]); a stretch no monitoring session covered says nothing was observed there.
     */
    fun observe(
        store: MingjiStorage, rules: AccessRules, uid: Int, note: MingjiStore.UpdateNote,
        quality: ObservationQuality.Quality, now: Long
    ): Observed {
        val t = note.updatedAt
        val beforeFrom = (t - BEFORE_MS).coerceAtLeast(0L)
        val beforeCovered = quality.watched(beforeFrom, t)
        val afterCovered = quality.watched(t, now)

        fun categories(from: Long, to: Long, backgroundOnly: Boolean): Set<String> {
            val set = LinkedHashSet<String>()
            store.forEachAccess(from, to, uid) { a ->
                if (backgroundOnly && !unattended(a.state, a.screen)) return@forEachAccess
                rules.categoryOf(a.op)?.let { set.add(it) }
            }
            store.forEachCall(from, to, uid) { c ->
                if (backgroundOnly && !unattended(c.state, c.screen)) return@forEachCall
                rules.categoryOfCall(c.iface, c.method)?.let { set.add(it) }
            }
            return set
        }

        val beforeCats = categories(beforeFrom, t, false)
        val afterCats = categories(t, now, false)
        val beforeBg = categories(beforeFrom, t, true)
        val afterBg = categories(t, now, true)

        val beforeDomains = HashSet<String>()
        val afterDomains = LinkedHashSet<String>()
        store.forEachLookup(beforeFrom, t, uid) { l -> beforeDomains.add(l.domain) }
        store.forEachLookup(t, now, uid) { l -> afterDomains.add(l.domain) }
        val dnsRecordedAfter = afterDomains.isNotEmpty()
        val newDomains = afterDomains.filter { it !in beforeDomains }.sorted()

        val hadRecordsBefore = beforeCats.isNotEmpty() || beforeDomains.isNotEmpty()
        val insufficient = beforeCovered == 0L || !hadRecordsBefore || afterCovered == 0L
        return Observed(
            downgrade = note.fromVersion != null && note.fromVersion > note.toVersion,
            addedPermissions = note.addedPermissions,
            newCategories = if (insufficient) emptyList() else (afterCats - beforeCats).sorted(),
            newBackground = if (insufficient) emptyList() else (afterBg - beforeBg).sorted(),
            newDomains = if (insufficient) emptyList() else newDomains,
            baselineInsufficient = insufficient,
            dnsRecordedAfter = dnsRecordedAfter
        )
    }
}