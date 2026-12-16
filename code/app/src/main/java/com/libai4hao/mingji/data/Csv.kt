// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * RFC 4180 CSV with spreadsheet formula-injection protection. Fields that contain a comma, quote
 * or line break are quoted and quotes doubled; untrusted text that a spreadsheet could evaluate is
 * prefixed with an apostrophe. Numeric values remain numeric.
 */
object Csv {
    fun row(values: List<Any?>): String = values.joinToString(",") { field(it) } + "\r\n"

    fun field(value: Any?): String {
        if (value == null) return ""
        val text = value.toString()
        val safe = if (value is Number || value is Boolean) text else spreadsheetSafe(text)
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' })
            "\"" + safe.replace("\"", "\"\"") + "\""
        else safe
    }

    /**
     * Excel and similar spreadsheet programs may interpret a text cell as a formula even when it is
     * correctly CSV-quoted. Check past leading whitespace/control characters so values such as
     * "  =1+1" and "\t@SUM(...)" are neutralized as well.
     */
    private fun spreadsheetSafe(text: String): String {
        if (text.isEmpty()) return text
        val first = text.firstOrNull { !it.isWhitespace() && !it.isISOControl() }
        val startsWithControl = text.first().isISOControl()
        val formula = first?.let { it in FORMULA_PREFIXES } == true
        return if (startsWithControl || formula) "'$text" else text
    }

    private val FORMULA_PREFIXES = setOf('=', '+', '-', '@')

    /** Local time with its offset, readable by people and spreadsheets alike ("2026-11-11T09:20:15+08:00"). */
    fun time(t: Long?, zone: ZoneId = ZoneId.systemDefault()): String? =
        t?.takeIf { it > 0 }?.let { DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(it).atZone(zone).withNano(0)) }
}
