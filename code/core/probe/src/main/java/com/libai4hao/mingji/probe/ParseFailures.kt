// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Counts work the monitor skipped because the system's output or a callback did not have the shape it
 * reads. A maker changing a format should cost the affected records and a visible count here, not a
 * crash loop under the supervisor. The counts last for the life of one monitor process.
 */
internal object ParseFailures {
    private val counts = ConcurrentHashMap<String, AtomicLong>()

    fun record(source: String) {
        counts.computeIfAbsent(source) { AtomicLong() }.incrementAndGet()
    }

    /** For diagnostics(): {"source": n} for every source that failed at least once. */
    fun snapshot(): JSONObject = JSONObject().also { out ->
        for ((source, count) in counts) out.put(source, count.get())
    }
}