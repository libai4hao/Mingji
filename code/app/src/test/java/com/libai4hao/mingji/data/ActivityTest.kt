// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A window told slot by slot: what was watched, what a slot raised, and where the system's count stands in. */
class ActivityTest {
    private val key = AppKey(UID, PKG)
    private val raised = listOf(Attention(AttentionRules.BACKGROUND, listOf(key)))
    private val from = noon() + 30 * STEP
    private val to = from + 12 * STEP

    private fun app() = AppSummary(key, 0, 0, emptyList(), 0, 0, 0, 0, null)

    private fun read(t: Long, count: Int = 1, state: String = "top", screen: Boolean? = true, denied: Boolean = false,
                     category: String = CONTACTS) = LogEntry(key, TimelineItem.AccessItem(
        MingjiStore.Access(t, t, "read_contacts", UID, PKG, null, count, state, screen, if (denied) 1 else 0, false, "live"),
        category))

    private fun slot(i: Int) = from + i * STEP

    @Test fun aSlotNobodyWatchedIsAGap() {
        val activity = Activity.of(listOf(read(slot(0) + 1_000)), emptyList(), listOf(app()), from, to,
            spans = listOf((slot(0) + 1_000)..(slot(0) + 2_000)))
        assertEquals(12, activity.size)
        assertEquals(1, activity.values[0])
        assertNull(activity.values[1])
        assertTrue(activity.unrecorded(1))
        assertFalse(activity.unrecorded(0))
        assertEquals(1, activity.total)
    }

    @Test fun aWatchedSlotWithNothingCountsZero() {
        val activity = Activity.of(emptyList(), emptyList(), listOf(app()), from, to, spans = listOf(from..to))
        assertTrue(activity.values.all { it == 0 })
        assertEquals(0, activity.total)
        assertFalse(activity.values.indices.any { activity.unrecorded(it) })
    }

    @Test fun slotsStillToComeAreNotGaps() {
        // A whole local day is a clock face of 24 hours, the ones still to come empty.
        val midnight = day().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val now = midnight + 10 * Behavior.HOUR + 20 * MINUTE
        val activity = Activity.of(emptyList(), emptyList(), listOf(app()), midnight, now, spans = listOf(midnight..now))
        assertEquals(24, activity.size)
        assertEquals(0, activity.values[10])
        assertNull(activity.values[11])
        assertFalse(activity.unrecorded(11))
    }

    @Test fun backgroundReadsAreRaisedForTheApp() {
        val activity = Activity.of(listOf(read(slot(0) + 1_000, count = 2, state = "bg")), raised, listOf(app()), from, to,
            spans = listOf(from..to))
        assertEquals(2, activity.hits[0].byItem[AttentionRules.BACKGROUND])
        assertEquals(setOf(key), activity.hits[0].apps)
        assertEquals(2, activity.background[0])
        assertEquals(2, activity.backgroundTotal)
    }

    @Test fun aRefusedReadRaisesNothingAndStaysOutOfTheChart() {
        val activity = Activity.of(listOf(read(slot(0) + 1_000, state = "bg", denied = true)), raised, listOf(app()),
            from, to, spans = listOf(from..to))
        assertTrue(activity.hits[0].byItem.isEmpty())
        assertEquals(0, activity.background[0])
        assertEquals(0, activity.hits[0].total)
        // A refused attempt gave the app nothing: the slot it tried in holds what went through, which is nothing.
        assertEquals(0, activity.values[0])
        assertEquals(0, activity.total)
    }

    @Test fun aRefusedReadLeavesTheAllowedOneInTheSameSlot() {
        val activity = Activity.of(listOf(read(slot(0) + 1_000, count = 2), read(slot(0) + 2_000, denied = true)),
            raised, listOf(app()), from, to, spans = listOf(from..to))
        assertEquals(2, activity.values[0])
        assertEquals(2, activity.total)
    }

    @Test fun aRecordNoAttentionItemNamesStillCountsAsBackground() {
        // The curve and the background figure count it; only the raised items stay empty.
        val activity = Activity.of(listOf(read(slot(0) + 1_000, state = "bg")), emptyList(), listOf(app()), from, to,
            spans = listOf(from..to))
        assertEquals(1, activity.values[0])
        assertTrue(activity.hits[0].byItem.isEmpty())
        assertEquals(1, activity.background[0])
        assertEquals(1, activity.backgroundTotal)
    }

    @Test fun theSystemsCountNeverAddsToTheRecordsInItsSlot() {
        // The two count the same reads: what the slot holds beyond them stands, never their sum.
        val activity = Activity.of(listOf(read(slot(2) + 1_000, count = 3)), emptyList(), listOf(app()), from, to,
            spans = listOf(from..to), system = listOf(SystemSlot(slot(2), slot(3), key, CONTACTS, 7, 0)))
        assertEquals(7, activity.values[2])
        assertEquals(7, activity.total)
    }

    @Test fun aSystemSlotReachingPastTheWindowCountsItsShareInsideIt() {
        // A slot twice as long as the part of it the window holds, so half of its count is inside.
        val activity = Activity.of(emptyList(), emptyList(), listOf(app()), from, to, spans = listOf(from..to),
            system = listOf(SystemSlot(from - 2 * STEP, from + 2 * STEP, key, CONTACTS, 8, 0)))
        assertEquals(4, activity.total)
        assertTrue(activity.shared[0] && activity.shared[1])
        assertFalse(activity.shared[2])
    }

    @Test fun theSystemsCountStandsForASlotItCountsMore() {
        val activity = Activity.of(emptyList(), raised, listOf(app()), from, to, spans = listOf(from..to),
            system = listOf(SystemSlot(slot(2), slot(2) + 4 * MINUTE, key, CONTACTS, 7, 4)))
        assertEquals(7, activity.values[2])
        assertEquals(7, activity.total)
        assertEquals(4, activity.hits[2].byItem[AttentionRules.BACKGROUND])
        assertEquals(4, activity.background[2])
        assertEquals(4, activity.backgroundTotal)
    }

    @Test fun aSystemSlotLongerThanOursIsSpreadOverTheSlotsItCovers() {
        // Six minutes of the system's count over two five-minute slots: divided by time, not guessed.
        val activity = Activity.of(emptyList(), emptyList(), listOf(app()), from, to, spans = listOf(from..to),
            system = listOf(SystemSlot(slot(2), slot(2) + 6 * MINUTE, key, CONTACTS, 7, 4)))
        assertEquals(5, activity.values[2])
        assertEquals(2, activity.values[3])
        assertEquals(7, activity.total)
        assertTrue(activity.shared[2] && activity.shared[3])
    }

    @Test fun aSlotOnlyTheSystemTellsIsMarkedAsItsRecord() {
        val activity = Activity.of(emptyList(), emptyList(), listOf(app()), from, to, spans = emptyList(),
            system = listOf(SystemSlot(slot(2), slot(2) + 4 * MINUTE, key, CONTACTS, 7, 4)))
        assertEquals(7, activity.values[2])
        assertTrue(activity.fromSystem(2))
    }

    @Test fun onlyTheKindOfDataAskedForIsTold() {
        val activity = Activity.of(listOf(read(slot(0) + 1_000), read(slot(0) + 2_000, category = "location")),
            emptyList(), listOf(app()), from, to, spans = listOf(from..to), category = "location")
        assertEquals(1, activity.values[0])
        assertEquals(0, activity.hits[0].total)
    }

    private fun day() = LocalDate.of(2026, 1, 5)
    private fun noon(): Long = day().atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private companion object {
        const val UID = 10_123
        const val PKG = "com.example.app"
        const val CONTACTS = "contacts"
        const val MINUTE = 60_000L
        const val STEP = 5 * MINUTE
    }
}
