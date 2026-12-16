// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The table the SQLite AppOps service prints: which rows count, and what they say. */
class AppOpsHistoryTableTest {
    private fun dump(vararg rows: String, interval: String = "LONG_INTERVAL(Aggregation Bucket)=15 Minutes\n") =
        interval + AppOpsHistoryTable.AGGREGATED + "\n" + HEADER + "\n" + rows.joinToString("\n") + "\n"

    private fun rows(dump: String) = AppOpsHistoryTable.read(dump, AppOpsHistoryTable.AGGREGATED).toList()

    @Test fun theAggregationIntervalComesFromTheDump() {
        assertEquals(900_000, AppOpsHistoryTable.interval(dump()))
        assertEquals(3_600_000, AppOpsHistoryTable.interval(dump(interval = "LONG_INTERVAL(Aggregation Bucket)=60 Minutes\n")))
    }

    @Test(expected = IllegalStateException::class)
    fun aDumpWithoutTheIntervalIsRefused() {
        AppOpsHistoryTable.interval(dump(interval = ""))
    }

    @Test fun aRowIsReadFieldByField() {
        val row = rows(dump("10094|com.example.app|0|CAMERA|null|2026-11-08 15:49:29.506|3|1|60000|top|s|0|0")).single()
        assertEquals(10_094, row.uid)
        assertEquals("com.example.app", row.pkg)
        assertEquals("android:camera", row.op)
        assertNull(row.attr)
        assertEquals(3, row.accesses)
        assertEquals(1, row.rejects)
        assertEquals(60_000, row.duration)
        assertEquals("top", row.state)
        assertEquals("s", row.via)
    }

    @Test fun anAttributionIsKeptWhenThereIsOne() {
        val row = rows(dump("10094|com.example.app|0|CAMERA|client-attribution|2026-11-08 15:49:29.506|1|0|0|fg|tp|0|0")).single()
        assertEquals("client-attribution", row.attr)
        assertEquals("tp", row.via)
    }

    @Test fun theProxiedFlagIsTheOneThatIsKept() {
        val row = rows(dump("10094|com.example.app|0|CAMERA|null|2026-11-08 15:49:29.506|1|0|0|bg|tpd|0|0")).single()
        assertEquals("tpd", row.via)
    }

    @Test fun aRowIsDroppedRatherThanGuessedAt() {
        val dump = dump(
            // A state the report does not name.
            "10094|com.example.app|0|CAMERA|null|2026-11-08 15:49:29.506|1|0|0|weird|s|0|0",
            // Flag text nobody knows.
            "10094|com.example.app|0|CAMERA|null|2026-11-08 15:49:29.506|1|0|0|top|zz|0|0",
            // Not an operation at all.
            "10094|com.example.app|0|not an op|null|2026-11-08 15:49:29.506|1|0|0|top|s|0|0",
            // The package is unknown.
            "10094|null|0|CAMERA|null|2026-11-08 15:49:29.506|1|0|0|top|s|0|0",
            // Too few fields to be a row.
            "10094|com.example.app|0|CAMERA",
            // And one that is fine, so the test would notice if everything were dropped.
            "10094|com.example.app|0|CAMERA|null|2026-11-08 15:49:29.506|1|0|0|top|s|0|0"
        )
        assertEquals(1, rows(dump).size)
    }

    @Test(expected = IllegalStateException::class)
    fun aTableWithoutItsHeaderIsRefused() {
        val dump = AppOpsHistoryTable.AGGREGATED + "\n10094|com.example.app|0|CAMERA|null|2026-11-08 15:49:29.506|1|0|0|top|s|0|0\n"
        rows(dump)
    }

    @Test fun aDumpWithoutTheTableSaysSo() {
        assertEquals(false, AppOpsHistoryTable.contains(dump(), AppOpsHistoryTable.DISCRETE))
        assertEquals(true, AppOpsHistoryTable.contains(dump(), AppOpsHistoryTable.AGGREGATED))
    }

    private companion object {
        const val HEADER = "UID|PACKAGE_NAME|DEVICE_ID|OP_NAME|ATTRIBUTION_TAG|ACCESS_TIME|ACCESS_COUNTS" +
            "|REJECT_COUNTS|DURATION|UID_STATE|OP_FLAGS|ATTRIBUTION_CHAIN_ID|ATTRIBUTION_FLAGS"
    }
}
