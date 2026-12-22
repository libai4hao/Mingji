// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs a one-shot stop exactly once. The binder is not allowed to hold the service's monitor while
 * the collectors wind down (that left configuration, adoption and drop queued behind a stop for up
 * to ~25s), so the single-run guarantee lives here instead: later callers wait for the first one's
 * outcome and never run a second stop.
 */
internal class StopGate(private val waitMs: Long = 30_000L) {
    private val claimed = AtomicBoolean(false)
    private val done = CountDownLatch(1)
    @Volatile private var outcome: Boolean? = null

    /** True for the one caller that must run the stop. */
    fun claim(): Boolean = claimed.compareAndSet(false, true)

    /** The first call's outcome; a stop still in flight past [waitMs] is reported incomplete. */
    fun await(): Boolean {
        done.await(waitMs, TimeUnit.MILLISECONDS)
        return outcome ?: true
    }

    fun complete(partial: Boolean) {
        outcome = partial
        done.countDown()
    }
}
