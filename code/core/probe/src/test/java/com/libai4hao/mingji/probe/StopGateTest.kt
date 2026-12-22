// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class StopGateTest {
    @Test
    fun onlyTheFirstCallerClaimsTheStop() {
        val gate = StopGate()

        assertTrue(gate.claim())
        assertFalse(gate.claim())
    }

    @Test
    fun laterClaimerGetsTheOutcomeOfTheFirstStop() {
        val gate = StopGate()
        assertTrue(gate.claim())

        val result = arrayOfNulls<Boolean>(1)
        val waiting = Thread { result[0] = gate.await() }
        waiting.start()
        gate.complete(false)
        waiting.join(5_000)

        assertEquals(false, result[0])
    }

    @Test
    fun aStopStillInFlightIsReportedIncompleteInsteadOfWaitingForever() {
        val gate = StopGate(waitMs = 20)
        assertTrue(gate.claim())

        val started = System.nanoTime()
        assertTrue(gate.await())
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5_000)
    }

    @Test
    fun aCompletedStopIsNotClaimedAgain() {
        val gate = StopGate()
        assertTrue(gate.claim())
        gate.complete(true)

        assertFalse(gate.claim())
        assertTrue(gate.await())
    }

    @Test
    fun aWaitingCallerIsReleasedOnlyWhenTheStopCompletes() {
        val gate = StopGate()
        assertTrue(gate.claim())
        val released = CountDownLatch(1)

        val waiting = Thread {
            gate.await()
            released.countDown()
        }
        waiting.start()
        assertFalse(released.await(100, TimeUnit.MILLISECONDS))

        gate.complete(true)
        assertTrue(released.await(5, TimeUnit.SECONDS))
        waiting.join(5_000)
    }
}
