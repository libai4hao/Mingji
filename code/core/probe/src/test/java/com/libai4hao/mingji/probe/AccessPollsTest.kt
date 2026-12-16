// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Accesses appear once each between polls, and a session AppOps marks running opens and closes. */
class AccessPollsTest {
    private fun times(access: Long = 0, reject: Long = 0, duration: Long = -1) = AccessPolls.Times(access, reject, duration)

    private fun entry(access: Long = 0, reject: Long = 0, duration: Long = -1,
                      proxied: AccessPolls.Times = AccessPolls.Times(0, 0, -1), running: Boolean = false) =
        AccessPolls.Entry(OP, UID, PKG, null, times(access, reject, duration), proxied, running)

    private fun noted(result: Int, t: Long, flags: Int = AccessPolls.SELF_FLAGS) =
        AccessPolls.Event.Noted(OP, UID, PKG, null, flags, result, t)

    private fun active(on: Boolean, t: Long) = AccessPolls.Event.Active(OP, UID, PKG, null, on, t)

    @Test fun anAccessNewerThanTheStartIsReportedOnce() {
        val polls = AccessPolls(since = 1_000)
        assertEquals(listOf(noted(ALLOWED, 2_000)), polls.diff(listOf(entry(access = 2_000)), 3_000))
        assertTrue(polls.diff(listOf(entry(access = 2_000)), 4_000).isEmpty())
    }

    @Test fun anAccessFromBeforeMonitoringStartedIsNotReported() {
        val polls = AccessPolls(since = 2_000)
        assertTrue(polls.diff(listOf(entry(access = 1_500)), 3_000).isEmpty())
    }

    @Test fun aRefusalIsReportedAsIgnored() {
        val polls = AccessPolls(since = 0)
        assertEquals(listOf(noted(IGNORED, 2_500)), polls.diff(listOf(entry(reject = 2_500)), 3_000))
    }

    @Test fun aProviderAccessKeepsItsOwnFlags() {
        val polls = AccessPolls(since = 0)
        val proxied = times(access = 2_200)
        assertEquals(listOf(noted(ALLOWED, 2_200, AccessPolls.PROXIED_FLAGS)),
            polls.diff(listOf(entry(proxied = proxied)), 3_000))
    }

    @Test fun aRunningSessionOpensAtItsStartAndClosesAtItsEnd() {
        val polls = AccessPolls(since = 0)
        assertEquals(listOf(active(true, 2_000)), polls.diff(listOf(entry(access = 2_000, running = true)), 3_000))
        // AppOps keeps the start time and fills in the duration once the operation ends.
        assertEquals(listOf(active(false, 7_000)),
            polls.diff(listOf(entry(access = 2_000, duration = 5_000)), 10_000))
        assertTrue(polls.diff(listOf(entry(access = 2_000, duration = 5_000)), 11_000).isEmpty())
    }

    @Test fun aSessionThatOpenedAndClosedBetweenPollsIsReportedInFull() {
        val polls = AccessPolls(since = 0)
        assertEquals(listOf(active(true, 2_000), active(false, 3_500)),
            polls.diff(listOf(entry(access = 2_000, duration = 1_500)), 10_000))
    }

    @Test fun aSessionAlreadyRunningWhenMonitoringBeganIsNotReported() {
        val polls = AccessPolls(since = 2_000)
        assertTrue(polls.diff(listOf(entry(access = 1_000, running = true)), 3_000).isEmpty())
        // Its end is not reported either: there was no opening for it here.
        assertTrue(polls.diff(listOf(entry(access = 1_000, duration = 900)), 10_000).isEmpty())
    }

    @Test fun anAppThatDisappearsEndsItsSessionAtThisPoll() {
        val polls = AccessPolls(since = 0)
        assertEquals(listOf(active(true, 2_000)), polls.diff(listOf(entry(access = 2_000, running = true)), 3_000))
        assertEquals(listOf(active(false, 9_000)), polls.diff(emptyList(), 9_000))
    }

    @Test fun eventsComeOutInTimeOrder() {
        val polls = AccessPolls(since = 0)
        val proxied = times(access = 1_500, reject = 2_500)
        assertEquals(listOf(noted(ALLOWED, 1_500, AccessPolls.PROXIED_FLAGS), noted(IGNORED, 2_500, AccessPolls.PROXIED_FLAGS)),
            polls.diff(listOf(entry(proxied = proxied)), 3_000))
    }

    @Test fun aListenerThatIsPolledDropsTheOtherKind() {
        assertTrue(AccessPolls(since = 0, includeNoted = false).diff(listOf(entry(access = 2_000)), 3_000).isEmpty())
        assertTrue(AccessPolls(since = 0, includeActive = false)
            .diff(listOf(entry(access = 2_000, running = true)), 3_000).isEmpty())
    }

    private companion object {
        const val OP = "CAMERA"
        const val UID = 10_123
        const val PKG = "com.example.app"
        const val ALLOWED = 0
        const val IGNORED = 1
    }
}
