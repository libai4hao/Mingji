// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EventLogWatcherTest {
    private fun parse(line: String) = EventLogWatcher.parse(line)

    @Test
    fun aStartNamesTheProcessTheReasonAndTheComponent() {
        val start = parse("1794279187.669  639  677 I am_proc_start: [0,3599,10150,com.example,service,{com.example/.Sync}]")

        assertEquals(1_794_279_187_669, start?.t)
        assertEquals(3599, start?.pid)
        assertEquals(10_150, start?.uid)
        assertEquals("com.example", start?.process)
        assertEquals("service", start?.reason)
        assertEquals("com.example/.Sync", start?.component)
    }

    @Test
    fun aResultAfterTheComponentIsNotPartOfIt() {
        val start = parse("1796031607.768  1234  5678 I am_proc_start: [0,9012,10375,com.tencent.weread,next-top-activity," +
            "{com.tencent.weread/com.tencent.weread.LauncherActivity},NULL]")

        assertEquals("com.tencent.weread", start?.process)
        assertEquals("next-top-activity", start?.reason)
        assertEquals("com.tencent.weread/com.tencent.weread.LauncherActivity", start?.component)
    }

    @Test
    fun aStartWithoutAComponentKeepsAnEmptyOne() {
        val start = parse("1794279187.669  639  677 I am_proc_start: [0,3599,10150,com.example,broadcast,,]")

        assertEquals("broadcast", start?.reason)
        assertEquals("", start?.component)
    }

    @Test
    fun otherEventLogLinesAreLeftAlone() {
        assertNull(parse("1794279187.669  639  677 I am_proc_bound: [0,3599,com.example]"))
        assertNull(parse("1794279187.669  639  677 I am_kill: [0,3599,com.example,0,excessive cpu]"))
    }

    @Test
    fun aProviderStartKeepsOnlyItsComponentNotTheCallerThatFollows() {
        val start = parse("1797005056.778  1234  5678 I am_proc_start: [0,27359,10401,com.example:card,content provider," +
            "{com.example/com.example.CardProvider},{ callingPackage = com.example.caller ]")

        assertEquals("com.example:card", start?.process)
        assertEquals("content provider", start?.reason)
        assertEquals("com.example/com.example.CardProvider", start?.component)
    }

    @Test
    fun aStartWhoseNumbersDoNotParseIsDroppedRatherThanThrown() {
        assertNull(parse("1794279187.669  639  677 I am_proc_start: [0,x,10150,com.example,service,{com.example/.S}]"))
    }

    @Test
    fun gapNotesAreThrottledToOnceAMinute() {
        // The first failure always notes the gap; a watcher that keeps failing waits out the interval.
        assertEquals(true, EventLogWatcher.gapNoteDue(now = 1_000_000, lastAt = 0))
        assertEquals(false, EventLogWatcher.gapNoteDue(now = 1_000_000, lastAt = 1_000_000))
        assertEquals(false, EventLogWatcher.gapNoteDue(
            now = 1_000_000 + EventLogWatcher.GAP_NOTE_INTERVAL_MS - 1, lastAt = 1_000_000
        ))
        assertEquals(true, EventLogWatcher.gapNoteDue(
            now = 1_000_000 + EventLogWatcher.GAP_NOTE_INTERVAL_MS, lastAt = 1_000_000
        ))
    }
}
