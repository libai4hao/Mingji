// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EventPageTest {
    private fun page(events: JSONArray, more: Boolean = false) = JSONObject()
        .put("epoch", 42L).put("events", events).put("last", 9L).put("first", 3L).put("more", more)

    @Test fun keepsEveryEventAndPageFieldsWhenItFits() {
        val events = JSONArray().put(JSONObject().put("seq", 3).put("kind", "access"))
            .put(JSONObject().put("seq", 4).put("kind", "call"))
        val encoded = JSONObject(EventPage.encode(page(events), 1024))
        assertEquals(42L, encoded.getLong("epoch"))
        assertEquals(9L, encoded.getLong("last"))
        assertEquals(3L, encoded.getLong("first"))
        assertFalse(encoded.getBoolean("more"))
        assertEquals(events.toString(), encoded.getJSONArray("events").toString())
    }

    @Test fun stopsAtTheCharacterBudgetAndMarksMore() {
        val first = JSONObject().put("seq", 3).put("text", "a".repeat(20))
        val second = JSONObject().put("seq", 4).put("text", "b".repeat(20))
        val events = JSONArray().put(first).put(second)
        val limit = first.toString().length + 1
        val encoded = JSONObject(EventPage.encode(page(events), limit))
        assertTrue(encoded.getBoolean("more"))
        assertEquals(1, encoded.getJSONArray("events").length())
        assertEquals(first.toString(), encoded.getJSONArray("events").getJSONObject(0).toString())
    }

    @Test fun keepsAnOversizedFirstEventAndPreservesEscaping() {
        val first = JSONObject().put("seq", 3).put("text", "quote \" and \\ slash")
        val encoded = JSONObject(EventPage.encode(page(JSONArray().put(first)), 1))
        assertFalse(encoded.getBoolean("more"))
        assertEquals(first.getString("text"), encoded.getJSONArray("events").getJSONObject(0).getString("text"))
    }

    @Test fun keepsOnlyKeysOfEncryptedSegmentsWhoseEventsWereKept() {
        val first = JSONObject().put("seq", 3).put("seg", "3").put("enc", "a")
        val second = JSONObject().put("seq", 4).put("seg", "4").put("enc", "b")
        val keys = JSONObject().put("3", "key3").put("4", "key4")
        val page = page(JSONArray().put(first).put(second)).put("keys", keys)
        val limit = first.toString().length + 1
        val encoded = JSONObject(EventPage.encode(page, limit))
        assertEquals(1, encoded.getJSONArray("events").length())
        assertEquals("key3", encoded.getJSONObject("keys").getString("3"))
        assertFalse(encoded.getJSONObject("keys").has("4"))
    }
}