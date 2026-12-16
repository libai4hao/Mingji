// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading `dumpsys appops --history`: counts per state and operation, and the time slots they fall in. */
class AppOpsHistoryTest {
    private val snapshot = """
        History:
          snapshot:
            begin = 2026-11-14 20:26:30.666  (-28m50s614ms)
            end = 2026-11-14 20:55:21.280  (-0s0ms)
            Uid u0a94:
              Package com.example.app:
                Attribution null:
                  CAMERA:
                    [top-s] = access=3, reject=1, duration=+1s653ms
                    [bg-tp] = access=2, reject=0, duration=+0ms
                  MIUIOP(10036):
                    [top-s] = access=5, reject=0, duration=+0ms
          snapshot:
            begin = 2026-11-14 19:55:00.000  (-1h0m21s614ms)
            end = 2026-11-14 19:56:00.000  (-59m21s614ms)
            Uid 10094:
              Package com.example.app:
                Attribution null:
                  CAMERA:
                    [fg-tp] = access=1, reject=0, duration=+0ms
    """.trimIndent() + "\n"

    private val ops = setOf("android:camera")

    private fun parse(
        dump: String = snapshot, since: Long = 0, now: Long = Long.MAX_VALUE,
        isMakerOp: (String) -> Boolean = { false }, discrete: String? = null
    ) = AppOpsHistory.parse(dump, ops, since, now, discreteDump = discrete, isMakerOp = isMakerOp)

    private fun opsOf(slot: org.json.JSONObject) = slot.getJSONArray("ops")
        .let { list -> (0 until list.length()).map { list.getJSONObject(it) } }

    @Test fun countsAreKeptPerOperationAndForegroundAgainstBackground() {
        val slots = parse()
        assertEquals(2, slots.length())
        val camera = opsOf(slots.getJSONObject(0)).single { it.getString("op") == "android:camera" }
        assertEquals(10_094, camera.getInt("uid"))
        assertEquals("com.example.app", camera.getString("pkg"))
        assertEquals("android:camera", camera.getString("op"))
        // top counts as in use and bg does not; both land on the one row for this app and operation.
        assertEquals(3, camera.getInt("fg"))
        assertEquals(2, camera.getInt("bg"))
        assertEquals(1, camera.getInt("fgRejected"))
        assertEquals(0, camera.getInt("bgRejected"))
        assertEquals(1_653, camera.getLong("durationMs"))
    }

    @Test fun newerSnapshotsComeFirst() {
        val slots = parse()
        assertTrue(slots.getJSONObject(0).getLong("from") > slots.getJSONObject(1).getLong("from"))
        assertEquals(1, opsOf(slots.getJSONObject(1)).single().getInt("fg"))
    }

    @Test fun aMakersOwnOperationIsReportedAsTheMakers() {
        val named = opsOf(parse().getJSONObject(0)).map { it.getString("op") }
        assertTrue("vendor:MIUIOP(10036)" in named)
    }

    @Test fun aMakerOperationNamedLikeAPlatformOneIsRenamedWhenTheMakerSaysSo() {
        val dump = """
            History:
              snapshot:
                begin = 2026-11-14 20:26:30.666  (-28m50s614ms)
                end = 2026-11-14 20:55:21.280  (-0s0ms)
                Uid 10094:
                  Package com.example.app:
                    WEIRD_OP:
                      [top-s] = access=1
        """.trimIndent() + "\n"
        // Left alone it reads as a platform operation, which nobody asked for, so it is left out;
        // when the maker claims the name it is reported as the maker's.
        assertTrue(opsOf(parse(dump = dump, since = 0).getJSONObject(0)).isEmpty())
        val asMaker = parse(dump = dump, isMakerOp = { it == "android:weird_op" })
        assertEquals("vendor:WEIRD_OP", opsOf(asMaker.getJSONObject(0)).single().getString("op"))
    }

    @Test fun aSnapshotThatEndsBeforeTheWindowIsSkipped() {
        assertEquals(0, parse(since = Long.MAX_VALUE - 1).length())
    }

    @Test fun millisReadsWhatTheDumpWrites() {
        assertEquals(0, AppOpsHistory.millis("+0ms"))
        assertEquals(1_653, AppOpsHistory.millis("+1s653ms"))
        assertEquals(3_600_000 + 120_000 + 3_000 + 456, AppOpsHistory.millis("+1h2m3s456ms"))
        assertEquals(2 * 86_400_000, AppOpsHistory.millis("+2d"))
    }

    @Test(expected = IllegalStateException::class)
    fun aSnapshotWithoutItsEndIsRefused() {
        val broken = """
            History:
              snapshot:
                begin = 2026-11-14 20:26:30.666  (-28m50s614ms)
                  CAMERA:
                    [top-s] = access=3
        """.trimIndent() + "\n"
        parse(dump = broken)
    }

    @Test fun tableRowsAreBucketedIntoTheAggregationInterval() {
        val dump = """
            LONG_INTERVAL(Aggregation Bucket)=15 Minutes
            ${AppOpsHistoryTable.AGGREGATED}
            ${tableHeader()}
            10094|com.example.app|0|CAMERA|null|2026-11-14 20:40:00.000|4|1|2000|top|s|0|0

            ${AppOpsHistoryTable.DISCRETE}
            ${tableHeader()}
            10094|com.example.app|0|RECORD_AUDIO|null|2026-11-14 20:41:00.000|2|0|0|bg|tp|0|0

        """.trimIndent()
        val slots = parse(dump = dump, discrete = dump, now = 1_800_000_000_000L)
        assertEquals(1, slots.length())
        val slot = slots.getJSONObject(0)
        assertEquals(900_000, slot.getLong("to") - slot.getLong("from"))
        // RECORD_AUDIO was not asked for, so the one row is the camera's.
        val camera = opsOf(slot).single()
        assertEquals("android:camera", camera.getString("op"))
        assertEquals(4, camera.getInt("fg"))
        assertEquals(1, camera.getInt("fgRejected"))
        assertEquals(2_000, camera.getLong("durationMs"))
    }

    private fun tableHeader() = "UID|PACKAGE_NAME|DEVICE_ID|OP_NAME|ATTRIBUTION_TAG|ACCESS_TIME|ACCESS_COUNTS" +
        "|REJECT_COUNTS|DURATION|UID_STATE|OP_FLAGS|ATTRIBUTION_CHAIN_ID|ATTRIBUTION_FLAGS"
}
