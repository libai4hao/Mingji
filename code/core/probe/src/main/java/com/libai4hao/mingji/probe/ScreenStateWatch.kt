// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

/**
 * Follows the screen state for [StateHistory] without polling it every second: while a display
 * listener is registered the screen is polled once every [RELAXED_POLL_MS] as a safety net, and
 * the listener reports changes as they happen. A poll that finds a state the listener did not
 * report is recorded and drops the watch back to polling every [POLL_MS], so a listener that is
 * accepted but never called costs one late entry instead of leaving the state wrong after it.
 *
 * Pure decisions: the monitor supplies the screen state and does the recording and registering.
 */
internal class ScreenStateWatch(
    private val pollMs: Long = POLL_MS,
    private val relaxedMs: Long = RELAXED_POLL_MS
) {
    /** [record]: whether the history needs a new entry; [listenerReliable]: whether the listener may still be trusted. */
    data class Poll(val record: Boolean, val screenOn: Boolean, val nextDelayMs: Long, val listenerReliable: Boolean)

    private var last: Boolean? = null
    private var listener = false
    private var reliable = false

    /** Seeds the state the history was begun with; it is not recorded again. */
    fun begin(screenOn: Boolean) {
        last = screenOn
    }

    /** Tells the watch whether the display listener could be registered; without one it polls every [POLL_MS]. */
    fun listenerRegistered(registered: Boolean) {
        listener = registered
        reliable = registered
    }

    /** A display callback arrived: whether the history needs a new entry for [screenOn]. */
    fun callback(screenOn: Boolean): Boolean = change(screenOn)

    /** One poll: whether to record [screenOn], how soon to poll again, and whether the listener still counts. */
    fun poll(screenOn: Boolean): Poll {
        val changed = change(screenOn)
        if (listener && reliable) {
            if (!changed) return Poll(record = false, screenOn = screenOn, nextDelayMs = relaxedMs, listenerReliable = true)
            // The listener missed a change: record it now and poll every tick from here on, so the
            // next change is not late too.
            reliable = false
            return Poll(record = true, screenOn = screenOn, nextDelayMs = pollMs, listenerReliable = false)
        }
        return Poll(record = changed, screenOn = screenOn, nextDelayMs = pollMs, listenerReliable = false)
    }

    private fun change(screenOn: Boolean): Boolean {
        if (last == screenOn) return false
        last = screenOn
        return true
    }

    companion object {
        /** Polling interval without a working listener: how late a screen change may be recorded. */
        const val POLL_MS = 1_000L
        /** Polling interval behind a registered listener, only to catch the changes it missed. */
        const val RELAXED_POLL_MS = 30_000L
    }
}