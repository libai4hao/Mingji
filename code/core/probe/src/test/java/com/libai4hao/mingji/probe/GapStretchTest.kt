// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How a break in the record becomes one note with both ends: repeats while the break is open
 * extend it instead of noting another break, and the note goes out when the break closes.
 */
class GapStretchTest {
    private val notes = mutableListOf<Triple<Long, Long, String>>()
    private val gap = GapStretch { from, until, reason -> notes += Triple(from, until, reason) }

    @Test fun aBreakIsWrittenWithBothEndsWhenItCloses() {
        gap.miss(1_000, 1_000, "trace start")
        assertTrue("nothing is written while the stretch is open", notes.isEmpty())
        gap.close(2_000)
        assertEquals(listOf(Triple(1_000L, 2_000L, "trace start")), notes)
    }

    @Test fun retriesWhileOpenExtendTheSameStretchInsteadOfNotingAgain() {
        // A start retried every five minutes is one stretch, from the first failure to where it worked.
        gap.miss(1_000, 1_000, "trace start")
        gap.miss(301_000, 301_000, "trace start")
        gap.miss(601_000, 601_000, "trace start")
        gap.close(610_000)
        assertEquals(listOf(Triple(1_000L, 610_000L, "trace start")), notes)
    }

    @Test fun stretchesThatMeetOrOverlapJoinAndTheFirstReasonStands() {
        // A trace gap between two sessions that the next session could not read out: one stretch.
        gap.miss(1_000, 2_000, "trace gap")
        gap.miss(2_000, 3_500, "trace read")
        gap.miss(3_000, 4_000, "trace read")
        gap.close(4_000)
        assertEquals(listOf(Triple(1_000L, 4_000L, "trace gap")), notes)
    }

    @Test fun aMissThatReachesBackBeforeTheOpenStretchMovesItsStart() {
        gap.miss(1_200, 1_500, "trace read")
        gap.miss(1_000, 1_300, "trace read")
        gap.close(1_500)
        assertEquals(listOf(Triple(1_000L, 1_500L, "trace read")), notes)
    }

    @Test fun closingWithoutAnOpenStretchOrAtItsStartWritesNothing() {
        gap.close(1_000)
        assertTrue(notes.isEmpty())
        gap.miss(1_000, 1_000, "trace start")
        gap.close(1_000)
        assertTrue("a stretch covering no time is not noted", notes.isEmpty())
    }

    @Test fun aStretchEndedByTheWatcherStoppingUsesTheLaterEnd() {
        // The last miss was at 1_000; the watcher was told to stop at 900 (clock skew, or a stop
        // asked while an earlier miss was open): the stretch still ends at the last miss.
        gap.miss(1_000, 1_000, "trace start")
        gap.miss(5_000, 5_000, "trace start")
        gap.close(4_000)
        assertEquals(listOf(Triple(1_000L, 5_000L, "trace start")), notes)
    }

    @Test fun aLaterBreakIsANewNoteAfterTheFirstClosed() {
        gap.miss(1_000, 1_000, "trace start")
        gap.close(2_000)
        gap.miss(9_000, 9_000, "trace read")
        gap.close(9_500)
        assertEquals(listOf(Triple(1_000L, 2_000L, "trace start"), Triple(9_000L, 9_500L, "trace read")), notes)
    }
}