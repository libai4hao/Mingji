// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.MonitoringExclusions
import java.security.MessageDigest

/** One counted record in an hour: its time, count, and whether it was behind the app and/or a call. */
data class HourSummaryEvent(val t: Long, val count: Int, val background: Boolean = false, val call: Boolean = false)

/**
 * One hour of classified records, per app and category: the summary path's small replacement for
 * walking every raw access and call again. Peaks and the system-share rule need exact seconds and
 * circumstances, so the events stay in [events] and [deniedEvents]; everything else is added up.
 *
 * [pkg] is empty when the record named no package (the store's key columns cannot hold null).
 */
data class HourSummaryRow(
    val hour: Long,
    val uid: Int,
    val pkg: String,
    val category: String,
    val accesses: Int,
    val denied: Int,
    val background: Int,
    val calls: Int,
    val lastT: Long,
    val events: List<HourSummaryEvent>,
    val deniedEvents: List<Pair<Long, Int>>
) {
    val appKey: AppKey get() = AppKey(uid, pkg.ifEmpty { null })

    companion object {
        const val HOUR_MS = 3_600_000L
        /** Context read on each side of an hour so cross-boundary overlap and call matching stay exact. */
        const val PAD_MS = 65_000L

        fun hourOf(t: Long): Long = Math.floorDiv(t, HOUR_MS) * HOUR_MS

        fun encodeEvents(list: List<HourSummaryEvent>): String =
            list.sortedBy { it.t }.joinToString(";") { "${it.t}:${it.count}:${(if (it.background) 1 else 0) or (if (it.call) 2 else 0)}" }

        fun decodeEvents(text: String): List<HourSummaryEvent> {
            if (text.isEmpty()) return emptyList()
            return text.split(';').mapNotNull { part ->
                val p = part.split(':')
                if (p.size < 3) return@mapNotNull null
                val t = p[0].toLongOrNull() ?: return@mapNotNull null
                val c = p[1].toIntOrNull() ?: return@mapNotNull null
                val flags = p[2].toIntOrNull() ?: return@mapNotNull null
                HourSummaryEvent(t, c, background = flags and 1 != 0, call = flags and 2 != 0)
            }
        }

        fun encode(list: List<Pair<Long, Int>>): String =
            list.sortedBy { it.first }.joinToString(";") { "${it.first}:${it.second}" }

        fun decode(text: String): List<Pair<Long, Int>> {
            if (text.isEmpty()) return emptyList()
            return text.split(';').mapNotNull { part ->
                val i = part.indexOf(':')
                if (i <= 0) return@mapNotNull null
                val t = part.substring(0, i).toLongOrNull() ?: return@mapNotNull null
                val c = part.substring(i + 1).toIntOrNull() ?: return@mapNotNull null
                t to c
            }
        }

        /**
         * Identifies the rules, exclusions and device facts that can change how a raw row is
         * classified. A cached hour row made under another version is discarded and rebuilt.
         */
        fun version(rules: AccessRules, exclusions: MonitoringExclusions, salt: String): String {
            val text = buildString {
                append("v20\n")
                for (c in rules.categories) {
                    append(c.id).append('|').append(c.ops.joinToString(",")).append('|')
                    append(c.calls.joinToString(",")).append('|').append(c.recordedAs.joinToString(",")).append('\n')
                }
                append(rules.checkedOps.sorted().joinToString(",")).append('\n')
                append(rules.activeOnlyOps.sorted().joinToString(",")).append('\n')
                append(rules.callConfirmedOps.sorted().joinToString(",")).append('\n')
                append(exclusions.toJson().toString()).append('\n')
                append(salt)
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}