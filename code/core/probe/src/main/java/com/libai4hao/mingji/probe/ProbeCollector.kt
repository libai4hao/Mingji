// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import com.libai4hao.mingji.util.ignoringFailure
import org.json.JSONObject

/**
 * One source of records inside the monitor. The probe drives every collector through this
 * contract: [configure] applies the app's configuration (the whole parsed config, the collector
 * reads its own section), [health] adds its capabilities section to the report, and
 * [finishRecording] ends it before shutdown, answering whether what was recorded may be
 * incomplete. A collector that notices a stretch it could not record reports it as a
 * `monitor` note with a protocol gap state (`TRACE_GAP`, `PROC_GAP`) through [CollectorGaps],
 * with both ends when it knows them.
 */
internal interface ProbeCollector {
    /** Short name used when a collector cannot keep recording and the monitor has to be replaced. */
    val id: String

    /** Applies the parts of the configuration that belong to this collector. */
    fun configure(config: JSONObject)

    /** Adds this collector's section to the capabilities object the app reads. */
    fun health(into: JSONObject)

    /** Stops recording; true when the records of this run may be incomplete. */
    fun finishRecording(): Boolean

    /** Stops for a planned handover (APK replacement) where no gap note should be written. */
    fun dismiss() {}

    /** True when the configuration still asks for work this collector can no longer do. */
    val needsRestart: Boolean get() = false
}

/** Builds the capabilities JSON from [collectors]: SDK version plus each collector's own keys. */
internal fun collectorsCapabilities(collectors: List<ProbeCollector>, sdk: Int): JSONObject =
    JSONObject().put("sdk", sdk).also { out -> collectors.forEach { it.health(out) } }

/**
 * Writes one interrupted stretch as a single gap note of [state] (`TRACE_GAP`, `PROC_GAP`) with
 * its start and end, merging repeated failures and moves of the start into the same stretch.
 * Confined to one thread, like the [GapStretch] it wraps.
 */
internal class CollectorGaps(private val spool: EventSpool, private val state: String) {
    private val stretch = GapStretch { from, until, reason ->
        ignoringFailure {
            spool.append(JSONObject()
                .put("kind", "monitor")
                .put("state", state)
                .put("reason", reason)
                .put("t", from)
                .put("until", until))
        }
    }

    fun miss(from: Long, until: Long, reason: String) = stretch.miss(from, until, reason)

    fun close(at: Long) = stretch.close(at)
}