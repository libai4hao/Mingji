// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.MonitorController.Problem
import com.libai4hao.mingji.R

/**
 * When the persistent notification speaks about the monitor: the interruption it reports, the word it
 * uses for each problem, and when a flag that keeps it from repeating is cleared. Pure decisions, so
 * the words and the gates can be checked without a notification manager.
 */
internal object MonitorNoticeRules {
    fun isProbeStartProblem(problem: Problem?): Boolean =
        problem == Problem.START || problem == Problem.START_COMMAND || problem == Problem.START_NO_REPLY

    fun isNetworkProblem(problem: Problem?): Boolean =
        problem == Problem.NETWORK_UNAVAILABLE || problem == Problem.NETWORK_AUTHORIZATION ||
            problem == Problem.NETWORK_IDENTITY || problem == Problem.NETWORK_KEY

    /** Whether the once-per-interruption mark is dropped: the monitor runs, or there is nothing to tell. */
    fun clearsInterruptionFlag(running: Boolean, hasOpenSession: Boolean, persistentOn: Boolean): Boolean =
        running || !hasOpenSession || !persistentOn

    /**
     * Whether a refresh should say the monitor is not running under an open session. Only the network
     * path speaks: it is the one that recovers on its own, and the one whose absence is otherwise silent.
     */
    fun postsInterruption(
        network: Boolean,
        persistentOn: Boolean,
        hasOpenSession: Boolean,
        running: Boolean,
        busy: Boolean,
        alreadyNotified: Boolean,
        problem: Problem?
    ): Boolean = network && persistentOn && hasOpenSession && !running && !busy && !alreadyNotified &&
        (isNetworkProblem(problem) || isProbeStartProblem(problem))

    /**
     * Whether a stop under an open session should be said plainly instead: the session outlives the
     * monitor, so the notice for it is withdrawn, and this one takes its place unless a stop is running.
     */
    fun postsStopNotice(
        network: Boolean,
        persistentOn: Boolean,
        hasOpenSession: Boolean,
        running: Boolean,
        shownSince: Long?,
        openStart: Long?,
        stopping: Boolean
    ): Boolean = !network && persistentOn && hasOpenSession && !running && !stopping &&
        shownSince != null && shownSince == openStart

    /**
     * Whether the notification's report has to be built again: new records came in, the open session
     * changed, or the app rebuilt the report on show meanwhile. A quiet stretch in the background
     * leaves the last report standing: the summary counts what the report holds, nothing time-bound.
     */
    fun noticeReportDue(changed: Boolean, builtSince: Long?, since: Long, builtRebuildAt: Long, rebuiltAt: Long): Boolean =
        changed || builtSince != since || builtRebuildAt != rebuiltAt

    /** What the interruption notice says about the problem that left the monitor away. */
    fun interruptionMessage(problem: Problem?): Int = when (problem) {
        Problem.NETWORK_UNAVAILABLE -> R.string.network_adb_unavailable
        Problem.NETWORK_AUTHORIZATION -> R.string.network_adb_authorization_needed
        Problem.NETWORK_IDENTITY -> R.string.network_adb_wrong_identity
        Problem.NETWORK_KEY -> R.string.network_adb_key_unavailable
        Problem.START_COMMAND -> R.string.error_probe_start_command
        Problem.START_NO_REPLY -> R.string.error_probe_start_no_reply
        else -> R.string.notification_interrupted_text
    }
}
