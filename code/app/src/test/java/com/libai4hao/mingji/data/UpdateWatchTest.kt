// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.FakeMingjiStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UpdateWatchTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val pkg = "com.example.chat"
    private val uid = 10_100
    private val now = 100 * day
    private val rules = AccessRules.parse(File("src/main/assets/rules/access_categories.json").readText())

    private fun captured(version: Long, permissions: List<String>, install: Long = 1_000L, updatedAt: Long = now) =
        UpdateWatch.Captured(pkg, version, install, updatedAt, permissions)

    /** How the sources were watched over a window holding [spans], up to [now]. */
    private fun watched(vararg spans: LongRange): ObservationQuality.Quality =
        ObservationQuality.over(
            spans.minOfOrNull { it.first } ?: (now - UpdateWatch.BEFORE_MS),
            maxOf(now, spans.maxOfOrNull { it.last } ?: now), spans.toList(), null, emptyList()
        )

    @Test
    fun theFirstSightOnlyWritesABaseline() {
        val (baseline, note) = UpdateWatch.diff(pkg, null, captured(10, listOf("a")), now)!!
        assertEquals(MingjiStore.UpdateBaseline(pkg, 10, now, listOf("a"), now, 1_000L), baseline)
        assertNull(note)
    }

    @Test
    fun aNewerVersionWithTheSameInstallTimeIsAnUpdateThatListsNewlyDeclaredPermissions() {
        val old = MingjiStore.UpdateBaseline(pkg, 10, now - day, listOf("a"), now - day, 1_000L)
        val (baseline, note) = UpdateWatch.diff(pkg, old, captured(11, listOf("a", "b")), now)!!
        assertEquals(11L, baseline.versionCode)
        assertEquals(MingjiStore.UpdateNote(pkg, 10, 11, now, listOf("b"), now), note)
        // Same version and same facts: nothing is rewritten.
        assertNull(UpdateWatch.diff(pkg, baseline, captured(11, listOf("a", "b")), now))
        // Also at a later capture time: the baseline's captured_at must not force a rewrite on its own.
        assertNull(UpdateWatch.diff(pkg, baseline, captured(11, listOf("a", "b")), now + hour))
    }

    @Test
    fun aReinstallResetsTheBaselineAndALowerVersionIsNotedAsADowngrade() {
        val old = MingjiStore.UpdateBaseline(pkg, 10, now - day, listOf("a"), now - day, 1_000L)
        val (reinstalled, note) = UpdateWatch.diff(pkg, old, captured(10, listOf("a"), install = 2_000L), now)!!
        assertEquals(2_000L, reinstalled.firstInstallTime)
        assertNull(note)
        val (lower, downgrade) = UpdateWatch.diff(pkg, old, captured(9, listOf("a")), now)!!
        assertEquals(9L, lower.versionCode)
        assertEquals(10L, downgrade!!.fromVersion)
        assertEquals(9L, downgrade.toVersion)
        assertTrue(downgrade.addedPermissions.isEmpty())
    }

    @Test
    fun withoutCoverageOrRecordsBeforeTheUpdateNoNewBehaviorIsConcluded() {
        val store = FakeMingjiStorage()
        val note = MingjiStore.UpdateNote(pkg, 10, 11, now - day, emptyList(), now - day)
        val span = watched(now - 2 * day..now)
        val none = UpdateWatch.observe(store, rules, uid, note, span, now)
        assertTrue(none.baselineInsufficient)
        assertTrue(none.newCategories.isEmpty())

        // Before the update there was no monitoring coverage, even though the record has rows both sides.
        store.accessRows += MingjiStore.Access(now - 10 * day, now - 10 * day, "android:camera", uid, pkg, null, 1, "top", true, 0, false, "appops")
        store.accessRows += MingjiStore.Access(now - hour, now - hour, "android:read_contacts", uid, pkg, null, 1, "bg", false, 0, false, "appops")
        val uncovered = UpdateWatch.observe(store, rules, uid, note, watched(now - day..now), now)
        assertTrue(uncovered.baselineInsufficient)
    }

    @Test
    fun newCategoriesBackgroundBehaviorAndDomainsAreReportedOnlyWhenObservedBeforeAbsent() {
        val store = FakeMingjiStorage()
        val installed = now - 10 * day
        val updated = now - day
        val note = MingjiStore.UpdateNote(pkg, 10, 11, updated, listOf("android.permission.RECORD_AUDIO"), updated)
        store.accessRows += MingjiStore.Access(updated - 2 * day, updated - 2 * day, "android:read_contacts", uid, pkg, null, 1, "top", true, 0, false, "appops")
        store.accessRows += MingjiStore.Access(updated - hour, updated - hour, "android:read_contacts", uid, pkg, null, 1, "top", true, 0, false, "appops")
        store.accessRows += MingjiStore.Access(updated + hour, updated + hour, "android:read_contacts", uid, pkg, null, 1, "top", true, 0, false, "appops")
        store.accessRows += MingjiStore.Access(updated + hour, updated + hour, "android:camera", uid, pkg, null, 1, "bg", false, 0, false, "appops")
        store.lookupRows += MingjiStore.Lookup(updated - hour, updated - hour, uid, "old.example.com", 1, emptyList(), 0, 1)
        store.lookupRows += MingjiStore.Lookup(updated + hour, updated + hour, uid, "old.example.com", 1, emptyList(), 0, 1)
        store.lookupRows += MingjiStore.Lookup(updated + 2 * hour, updated + 2 * hour, uid, "new.example.com", 1, emptyList(), 0, 1)

        val observed = UpdateWatch.observe(store, rules, uid, note, watched(installed..now), now)
        assertFalse(observed.baselineInsufficient)
        assertFalse(observed.downgrade)
        assertEquals(listOf("camera"), observed.newCategories)
        assertEquals(listOf("camera"), observed.newBackground)
        assertEquals(listOf("new.example.com"), observed.newDomains)
        assertTrue(observed.dnsRecordedAfter)
        assertEquals(listOf("android.permission.RECORD_AUDIO"), observed.addedPermissions)

        val noDns = UpdateWatch.observe(FakeMingjiStorage().apply {
            accessRows += store.accessRows.filter { it.op == "android:read_contacts" }
        }, rules, uid, note, watched(installed..now), now)
        assertFalse(noDns.dnsRecordedAfter)
        assertTrue(noDns.newDomains.isEmpty())

        // Lookups before the update do not make domains comparable after it: without any after, say so.
        val beforeOnlyDns = UpdateWatch.observe(FakeMingjiStorage().apply {
            accessRows += store.accessRows.filter { it.op == "android:read_contacts" }
            lookupRows += MingjiStore.Lookup(updated - hour, updated - hour, uid, "old.example.com", 1, emptyList(), 0, 1)
        }, rules, uid, note, watched(installed..now), now)
        assertFalse(beforeOnlyDns.dnsRecordedAfter)
        assertTrue(beforeOnlyDns.newDomains.isEmpty())
    }
}