// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.MonitorController.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words and the gates of the persistent notification, checked without posting one. */
class MonitorNoticeRulesTest {
    // what counts as a probe-start or a network problem

    @Test
    fun theStartProblemsAreTheThreeThatEndABeginning() {
        assertTrue(MonitorNoticeRules.isProbeStartProblem(Problem.START))
        assertTrue(MonitorNoticeRules.isProbeStartProblem(Problem.START_COMMAND))
        assertTrue(MonitorNoticeRules.isProbeStartProblem(Problem.START_NO_REPLY))
        assertFalse(MonitorNoticeRules.isProbeStartProblem(Problem.CONNECT))
        assertFalse(MonitorNoticeRules.isProbeStartProblem(null))
    }

    @Test
    fun theNetworkProblemsAreTheFourTheNetworkPathReports() {
        assertTrue(MonitorNoticeRules.isNetworkProblem(Problem.NETWORK_UNAVAILABLE))
        assertTrue(MonitorNoticeRules.isNetworkProblem(Problem.NETWORK_AUTHORIZATION))
        assertTrue(MonitorNoticeRules.isNetworkProblem(Problem.NETWORK_IDENTITY))
        assertTrue(MonitorNoticeRules.isNetworkProblem(Problem.NETWORK_KEY))
        assertFalse(MonitorNoticeRules.isNetworkProblem(Problem.SHIZUKU_CONNECTION))
    }

    // the mark that keeps an interruption from being said twice

    @Test
    fun aRunningMonitorDropsTheMark() {
        assertTrue(MonitorNoticeRules.clearsInterruptionFlag(running = true, hasOpenSession = true, persistentOn = true))
    }

    @Test
    fun noSessionOrNoNoticeDropsTheMark() {
        assertTrue(MonitorNoticeRules.clearsInterruptionFlag(running = false, hasOpenSession = false, persistentOn = true))
        assertTrue(MonitorNoticeRules.clearsInterruptionFlag(running = false, hasOpenSession = true, persistentOn = false))
    }

    @Test
    fun anAbsentMonitorUnderAnOpenSessionKeepsTheMark() {
        assertFalse(MonitorNoticeRules.clearsInterruptionFlag(running = false, hasOpenSession = true, persistentOn = true))
    }

    // when the interruption is posted

    @Test
    fun aNetworkMonitorThatWentAwayIsSaidOnce() {
        assertTrue(
            MonitorNoticeRules.postsInterruption(
                network = true, persistentOn = true, hasOpenSession = true, running = false, busy = false,
                alreadyNotified = false, problem = Problem.NETWORK_UNAVAILABLE
            )
        )
    }

    @Test
    fun aFailedStartOnTheNetworkPathIsSaidAsWell() {
        assertTrue(
            MonitorNoticeRules.postsInterruption(
                network = true, persistentOn = true, hasOpenSession = true, running = false, busy = false,
                alreadyNotified = false, problem = Problem.START_NO_REPLY
            )
        )
    }

    @Test
    fun itIsNotSaidTwice() {
        assertFalse(
            MonitorNoticeRules.postsInterruption(
                network = true, persistentOn = true, hasOpenSession = true, running = false, busy = false,
                alreadyNotified = true, problem = Problem.NETWORK_KEY
            )
        )
    }

    @Test
    fun nothingIsSaidWhileStartingOrStopping() {
        assertFalse(
            MonitorNoticeRules.postsInterruption(
                network = true, persistentOn = true, hasOpenSession = true, running = false, busy = true,
                alreadyNotified = false, problem = Problem.NETWORK_UNAVAILABLE
            )
        )
    }

    @Test
    fun anotherPathDoesNotSpeak() {
        assertFalse(
            MonitorNoticeRules.postsInterruption(
                network = false, persistentOn = true, hasOpenSession = true, running = false, busy = false,
                alreadyNotified = false, problem = Problem.START
            )
        )
    }

    @Test
    fun anUnrelatedProblemIsNotAnInterruption() {
        assertFalse(
            MonitorNoticeRules.postsInterruption(
                network = true, persistentOn = true, hasOpenSession = true, running = false, busy = false,
                alreadyNotified = false, problem = Problem.STOP
            )
        )
    }

    // when a stop is said instead of the running notice

    @Test
    fun aStopUnderTheSessionThatShowedTheNoticeSaysSo() {
        assertTrue(
            MonitorNoticeRules.postsStopNotice(
                network = false, persistentOn = true, hasOpenSession = true, running = false,
                shownSince = 1_000L, openStart = 1_000L, stopping = false
            )
        )
    }

    @Test
    fun aSessionTheNoticeNeverShowedSaysNothing() {
        assertFalse(
            MonitorNoticeRules.postsStopNotice(
                network = false, persistentOn = true, hasOpenSession = true, running = false,
                shownSince = null, openStart = 1_000L, stopping = false
            )
        )
    }

    @Test
    fun theNetworkPathHasItsOwnWords() {
        assertFalse(
            MonitorNoticeRules.postsStopNotice(
                network = true, persistentOn = true, hasOpenSession = true, running = false,
                shownSince = 1_000L, openStart = 1_000L, stopping = false
            )
        )
    }

    @Test
    fun aStopInProgressWaits() {
        assertFalse(
            MonitorNoticeRules.postsStopNotice(
                network = false, persistentOn = true, hasOpenSession = true, running = false,
                shownSince = 1_000L, openStart = 1_000L, stopping = true
            )
        )
    }

    // when the notification's report has to be built again

    @Test
    fun aQuietBackgroundStretchKeepsTheLastNoticeReport() {
        // Built for this session at rebuild 7; nothing new came in and the app rebuilt nothing.
        assertFalse(MonitorNoticeRules.noticeReportDue(changed = false, builtSince = 1_000L, since = 1_000L, builtRebuildAt = 7L, rebuiltAt = 7L))
    }

    @Test
    fun newRecordsANewSessionOrARebuiltReportCallForAFreshOne() {
        assertTrue(MonitorNoticeRules.noticeReportDue(changed = true, builtSince = 1_000L, since = 1_000L, builtRebuildAt = 7L, rebuiltAt = 7L))
        assertTrue(MonitorNoticeRules.noticeReportDue(changed = false, builtSince = 1_000L, since = 2_000L, builtRebuildAt = 7L, rebuiltAt = 7L))
        assertTrue(MonitorNoticeRules.noticeReportDue(changed = false, builtSince = 1_000L, since = 1_000L, builtRebuildAt = 6L, rebuiltAt = 7L))
        assertTrue(MonitorNoticeRules.noticeReportDue(changed = false, builtSince = null, since = 1_000L, builtRebuildAt = -1L, rebuiltAt = 0L))
    }

    // the words

    @Test
    fun eachProblemKeepsItsOwnWord() {
        assertEquals(R.string.network_adb_unavailable, MonitorNoticeRules.interruptionMessage(Problem.NETWORK_UNAVAILABLE))
        assertEquals(R.string.network_adb_authorization_needed, MonitorNoticeRules.interruptionMessage(Problem.NETWORK_AUTHORIZATION))
        assertEquals(R.string.network_adb_wrong_identity, MonitorNoticeRules.interruptionMessage(Problem.NETWORK_IDENTITY))
        assertEquals(R.string.network_adb_key_unavailable, MonitorNoticeRules.interruptionMessage(Problem.NETWORK_KEY))
        assertEquals(R.string.error_probe_start_command, MonitorNoticeRules.interruptionMessage(Problem.START_COMMAND))
        assertEquals(R.string.error_probe_start_no_reply, MonitorNoticeRules.interruptionMessage(Problem.START_NO_REPLY))
    }

    @Test
    fun anythingElseFallsBackToThePlainWord() {
        assertEquals(R.string.notification_interrupted_text, MonitorNoticeRules.interruptionMessage(Problem.STOP))
        assertEquals(R.string.notification_interrupted_text, MonitorNoticeRules.interruptionMessage(null))
    }
}
