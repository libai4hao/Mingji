// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.ybblab.jiumi.probe

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale

/** The system's per-access record: what each access was, when it began, and how long it lasted. */
class DiscreteHistoryTest {
    private val ops = setOf("android:camera")

    private fun stamp(text: String) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).parse(text)!!.time

    private fun dump(accesses: String = "Access [top-s] at 2026-11-08 15:49:29.506 for 60000 milliseconds") = """
        Discrete accesses:
          Uid: 10094:
            Package: com.example.app
              Attribution: client-attribution:
                CAMERA:
                  $accesses
    """.trimIndent() + "\n"

    private fun parse(dump: String = dump(), from: Long = 0, ops: Set<String> = this.ops) =
        DiscreteHistory.parse(dump, ops, from)

    @Test fun anAccessIsReadWithItsStateAndLength() {
        val event = parse().single()
        val t = stamp("2026-11-08 15:49:29.506")
        assertEquals("history", event.getString("kind"))
        assertEquals(t, event.getLong("t"))
        assertEquals(t + 60_000, event.getLong("end"))
        assertEquals("android:camera", event.getString("op"))
        assertEquals(10_094, event.getInt("uid"))
        assertEquals("com.example.app", event.getString("pkg"))
        assertEquals("top", event.getString("state"))
        assertEquals("s", event.getString("via"))
    }

    @Test fun onlyTheOperationsAskedForAreKept() {
        assertTrue(parse(ops = setOf("android:record_audio")).isEmpty())
    }

    @Test fun anAccessListedTwiceKeepsItsLongerLength() {
        val twice = """
            Discrete accesses:
              Uid: 10094:
                Package: com.example.app
                  Attribution: client-attribution:
                    CAMERA:
                      Access [top-s] at 2026-11-08 15:49:29.506
                      Access [top-s] at 2026-11-08 15:49:29.506 for 90000 milliseconds
        """.trimIndent() + "\n"
        val event = parse(twice).single()
        assertEquals(stamp("2026-11-08 15:49:29.506") + 90_000, event.getLong("end"))
    }

    @Test fun anAccessBeforeTheCursorIsNotReturnedAgain() {
        assertTrue(parse(from = stamp("2026-11-08 15:50:00.000")).isEmpty())
    }

    @Test fun anOperationTheDumpLeavesUnnamedIsNotTakenForTheOneAboveIt() {
        val unnamed = """
            Discrete accesses:
              Uid: 10094:
                Package com.example.app:
                  CAMERA:
                    Access [top-s] at 2026-11-08 15:49:29.506 for 1000 milliseconds
                  FOO BAR:
                    Access [top-s] at 2026-11-08 15:55:00.000 for 1000 milliseconds
        """.trimIndent() + "\n"
        // "FOO BAR" is not an operation name, so the access under it belongs to nothing.
        assertEquals(1, parse(unnamed).size)
    }

    @Test fun aTableDumpIsReadWithItsCounts() {
        val table = """
            ${AppOpsHistoryTable.DISCRETE}
            UID|PACKAGE_NAME|DEVICE_ID|OP_NAME|ATTRIBUTION_TAG|ACCESS_TIME|ACCESS_COUNTS|REJECT_COUNTS|DURATION|UID_STATE|OP_FLAGS|ATTRIBUTION_CHAIN_ID|ATTRIBUTION_FLAGS
            10094|com.example.app|0|CAMERA|null|2026-11-08 15:49:29.506|2|0|30000|top|s|0|0
            10094|com.example.app|0|CAMERA|null|2026-11-08 16:00:00.000|1|0|5000|fg|s|0|0
        """.trimIndent() + "\n"
        val events = parse(table)
        assertEquals(2, events.size)
        val repeated = events[0]
        assertEquals(2, repeated.getInt("count"))
        // Two accesses are a total, not one continuous span, so the end is its own start.
        assertEquals(repeated.getLong("t"), repeated.getLong("end"))
        val single = events[1]
        assertEquals(1, single.getInt("count"))
        assertEquals(single.getLong("t") + 5_000, single.getLong("end"))
    }

    @Test fun aPageEndsWhereItIsAskedTo() {
        val rows = (0 until 3).map { JSONObject().put("t", it.toLong()) }
        val first = DiscreteHistory.page(rows, offset = 0, max = 2)
        assertEquals(2, first.getJSONArray("events").length())
        assertEquals(2, first.getInt("next"))
        assertTrue(first.getBoolean("more"))
        val last = DiscreteHistory.page(rows, offset = first.getInt("next"), max = 2)
        assertEquals(1, last.getJSONArray("events").length())
        assertEquals(false, last.getBoolean("more"))
    }
}
