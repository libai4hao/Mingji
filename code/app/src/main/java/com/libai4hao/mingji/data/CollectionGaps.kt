// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.ProbeProtocol

/**
 * What the collection profile left out over a report's window: [callsMissing] when call tracing was
 * off for some part of the window, [bytesMissing] when per-connection byte counts were off for some
 * part of it. Both false when everything was collected, or when no note says otherwise (the default).
 */
data class CollectionGaps(val callsMissing: Boolean = false, val bytesMissing: Boolean = false) {
    val any: Boolean get() = callsMissing || bytesMissing

    companion object {
        val NONE = CollectionGaps()

        /**
         * The gaps over [from]..[to], given [before] the last collection note at or before [from]
         * (null when there is none: the default profile) and the notes [events] in the window.
         */
        fun over(from: Long, to: Long, before: MingjiStore.MonitorEvent?, events: List<MingjiStore.MonitorEvent>): CollectionGaps {
            if (to <= from) return NONE
            var calls = false
            var bytes = false
            var profile = CollectionProfile.ofId(before?.takeIf { it.state == ProbeProtocol.COLLECTION_CHANGED }?.reason)
            var cursor = from
            fun cover(next: CollectionProfile, until: Long) {
                if (until <= cursor) return
                if (!next.callTracing) calls = true
                if (!next.packets) bytes = true
                cursor = until
            }
            for (e in events.sortedBy { it.t }) {
                if (e.state != ProbeProtocol.COLLECTION_CHANGED || e.t <= from || e.t > to) continue
                cover(profile, e.t)
                profile = CollectionProfile.ofId(e.reason)
            }
            cover(profile, to)
            return CollectionGaps(callsMissing = calls, bytesMissing = bytes)
        }
    }
}