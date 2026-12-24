// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import com.libai4hao.mingji.util.SpoolCrypto
import org.json.JSONObject

/**
 * Builds the JSON answer of `readEvents` directly from the spool page, serializing each event once
 * instead of turning the page and its kept events into JSON twice.
 */
object EventPage {
    fun encode(page: JSONObject, maxChars: Int): String {
        val events = page.getJSONArray("events")
        // The events left out are read with the next request, which "more" says; a page cut short is
        // still one the app continues from. The first event goes in whatever its size.
        val kept = StringBuilder()
        val keptSegments = LinkedHashSet<String>()
        var chars = 0
        var more = page.optBoolean("more")
        for (i in 0 until events.length()) {
            val eventObject = events.getJSONObject(i)
            val event = eventObject.toString()
            val size = event.length + 1
            if (kept.isNotEmpty() && chars + size > maxChars) {
                more = true
                break
            }
            if (kept.isNotEmpty()) kept.append(',')
            kept.append(event)
            eventObject.optString(SpoolCrypto.SEG).takeIf { it.isNotEmpty() }?.let(keptSegments::add)
            chars += size
        }
        val keys = JSONObject()
        page.optJSONObject(SpoolCrypto.KEYS)?.let { all ->
            for (segment in keptSegments) {
                all.optString(segment).takeIf { it.isNotEmpty() }?.let { keys.put(segment, it) }
            }
        }
        return buildString(kept.length + 96) {
            append("{\"epoch\":").append(page.getLong("epoch"))
            append(",\"events\":[").append(kept).append(']')
            append(",\"last\":").append(page.getLong("last"))
            append(",\"first\":").append(page.getLong("first"))
            append(",\"more\":").append(more)
            // Keys only for the encrypted segments whose events this page actually kept.
            append(",\"keys\":").append(keys).append('}')
        }
    }
}