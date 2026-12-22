// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.ProbeProtocol
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The collection profiles: what the monitor is configured with, and what a report says they left out. */
class CollectionProfileTest {
    private val rules = AccessRules(listOf(AccessRules.Category("contacts", listOf("read_contacts"), listOf("IContacts.*"), emptyList())))

    // what the monitor is configured with

    @Test fun everyProfileKeepsAccessRecordsAndTheConnectionTable() {
        for (profile in CollectionProfile.entries) {
            val config = JSONObject(rules.monitorConfig(profile, spoolLimitMb = 256, exclusions = JSONArray()))
            assertTrue(profile.id + " ops", config.getJSONArray("ops").length() > 0)
            val network = config.getJSONObject("network")
            assertTrue(profile.id + " network", network.getBoolean("enabled"))
            assertEquals(profile.id + " interval", profile.connectionPollMs, network.getLong("intervalMs"))
        }
    }

    @Test fun eachProfileSetsItsOwnTracing() {
        fun config(profile: CollectionProfile) = JSONObject(rules.monitorConfig(profile, spoolLimitMb = 256, exclusions = JSONArray()))
        val full = config(CollectionProfile.FULL)
        assertTrue(full.getJSONObject("calls").getBoolean("enabled"))
        assertTrue(full.getJSONObject("network").getBoolean("packets"))
        assertEquals(5_000L, full.getJSONObject("network").getLong("intervalMs"))

        val standard = config(CollectionProfile.STANDARD)
        assertTrue(standard.getJSONObject("calls").getBoolean("enabled"))
        assertFalse(standard.getJSONObject("network").getBoolean("packets"))
        assertEquals(10_000L, standard.getJSONObject("network").getLong("intervalMs"))

        val saver = config(CollectionProfile.SAVER)
        assertFalse(saver.getJSONObject("calls").getBoolean("enabled"))
        assertFalse(saver.getJSONObject("network").getBoolean("packets"))
        assertEquals(30_000L, saver.getJSONObject("network").getLong("intervalMs"))
    }

    @Test fun anUnknownOrMissingStoredProfileIsFull() {
        assertEquals(CollectionProfile.FULL, CollectionProfile.ofId(null))
        assertEquals(CollectionProfile.FULL, CollectionProfile.ofId(""))
        assertEquals(CollectionProfile.FULL, CollectionProfile.ofId("something-old"))
        assertEquals(CollectionProfile.SAVER, CollectionProfile.ofId("saver"))
        assertEquals(CollectionProfile.STANDARD, CollectionProfile.ofId("standard"))
    }

    // what the report says was left out

    private fun profileNote(t: Long, profile: CollectionProfile) =
        MingjiStore.MonitorEvent(t, ProbeProtocol.COLLECTION_CHANGED, profile.id)

    @Test fun aWindowWithNoNotesLeftNothingOut() {
        val gaps = CollectionGaps.over(0L, 1_000L, before = null, events = emptyList())
        assertEquals(CollectionGaps.NONE, gaps)
        assertFalse(gaps.any)
    }

    @Test fun aNoteBeforeTheWindowSetsWhatWasCollectedAtItsStart() {
        val gaps = CollectionGaps.over(1_000L, 2_000L, before = profileNote(500L, CollectionProfile.SAVER), events = emptyList())
        assertTrue(gaps.callsMissing)
        assertTrue(gaps.bytesMissing)
    }

    @Test fun aSwitchInsideTheWindowMarksWhatWasLeftOutOverIt() {
        // Full for the first half, standard (no per-connection bytes) for the second.
        val gaps = CollectionGaps.over(0L, 1_000L, before = profileNote(-10L, CollectionProfile.FULL),
            events = listOf(profileNote(500L, CollectionProfile.STANDARD)))
        assertFalse(gaps.callsMissing)
        assertTrue(gaps.bytesMissing)
    }

    @Test fun aSwitchToFullLaterStillMarksWhatTheStartLeftOut() {
        val gaps = CollectionGaps.over(0L, 1_000L, before = profileNote(-10L, CollectionProfile.SAVER),
            events = listOf(profileNote(500L, CollectionProfile.FULL)))
        assertTrue(gaps.callsMissing)
        assertTrue(gaps.bytesMissing)
    }

    @Test fun aNoteExactlyAtTheEndCoversNoTime() {
        val gaps = CollectionGaps.over(0L, 1_000L, before = profileNote(-10L, CollectionProfile.FULL),
            events = listOf(profileNote(1_000L, CollectionProfile.SAVER)))
        assertEquals(CollectionGaps.NONE, gaps)
    }

    @Test fun otherNotesInTheWindowAreNotProfiles() {
        val gaps = CollectionGaps.over(0L, 1_000L, before = profileNote(-10L, CollectionProfile.FULL),
            events = listOf(MingjiStore.MonitorEvent(500L, "alive", null), MingjiStore.MonitorEvent(600L, ProbeProtocol.TRACE_GAP, "trace read")))
        assertEquals(CollectionGaps.NONE, gaps)
    }
}