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
            val events = ArrayList<HourSummaryEvent>()
            val length = text.length
            var start = 0
            while (start < length) {
                var end = text.indexOf(';', start)
                if (end < 0) end = length
                val first = text.indexOf(':', start)
                if (first in start until end) {
                    val t = parseLong(text, start, first)
                    val second = text.indexOf(':', first + 1)
                    if (second in (first + 1) until end) {
                        val c = parseInt(text, first + 1, second)
                        // Older data could carry extra fields after the flags; the first three still count.
                        var flagsEnd = text.indexOf(':', second + 1)
                        if (flagsEnd < 0 || flagsEnd > end) flagsEnd = end
                        val flags = parseInt(text, second + 1, flagsEnd)
                        if (t != null && c != null && flags != null) {
                            events += HourSummaryEvent(t, c, background = flags and 1 != 0, call = flags and 2 != 0)
                        }
                    }
                }
                start = end + 1
            }
            return events
        }

        fun encode(list: List<Pair<Long, Int>>): String =
            list.sortedBy { it.first }.joinToString(";") { "${it.first}:${it.second}" }

        fun decode(text: String): List<Pair<Long, Int>> {
            if (text.isEmpty()) return emptyList()
            val pairs = ArrayList<Pair<Long, Int>>()
            val length = text.length
            var start = 0
            while (start < length) {
                var end = text.indexOf(';', start)
                if (end < 0) end = length
                val colon = text.indexOf(':', start)
                if (colon > start && colon < end) {
                    val t = parseLong(text, start, colon)
                    val c = parseInt(text, colon + 1, end)
                    if (t != null && c != null) pairs += t to c
                }
                start = end + 1
            }
            return pairs
        }

        /** Parses one decimal integer field without cutting a substring out of the encoded text. */
        private fun parseLong(text: String, from: Int, to: Int): Long? {
            if (from >= to) return null
            var i = from
            var negative = false
            when (text[i]) {
                '-' -> { negative = true; i++ }
                '+' -> i++
            }
            if (i >= to) return null
            val limit = if (negative) Long.MIN_VALUE else -Long.MAX_VALUE
            val multmin = limit / 10
            var result = 0L
            while (i < to) {
                val digit = text[i] - '0'
                if (digit !in 0..9) return null
                if (result < multmin) return null
                result *= 10
                if (result < limit + digit) return null
                result -= digit
                i++
            }
            return if (negative) result else -result
        }

        private fun parseInt(text: String, from: Int, to: Int): Int? {
            val value = parseLong(text, from, to) ?: return null
            return if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else null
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