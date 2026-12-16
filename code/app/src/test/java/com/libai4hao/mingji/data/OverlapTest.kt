// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One action seen twice — as a traced call and as a permission record — is counted once. */
class OverlapTest {
    private fun access(
        t: Long,
        end: Long = t,
        op: String = "read_contacts",
        pkg: String? = PKG,
        count: Int = 1
    ) = MingjiStore.Access(t, end, op, UID, pkg, null, count, "top", true, 0, false, "live")

    private fun call(
        t: Long,
        end: Long = t,
        count: Int = 1,
        iface: String = "IContentProvider",
        method: String = "query",
        process: String? = PKG
    ) = MingjiStore.Call(t, end, UID, 4_242, process, iface, method, count, "top", true)

    private fun absorb(
        accesses: List<Pair<MingjiStore.Access, String>>,
        calls: List<Pair<MingjiStore.Call, String>>,
        recordedAs: (String) -> Set<String> = { emptySet() }
    ) = Overlap.absorb(accesses, calls, ownerOf = { PKG }, recordedAs = recordedAs)

    @Test fun aQueryAndItsRecordCountOnce() {
        val record = access(1_000)
        val result = absorb(listOf(record to "contacts_read"), listOf(call(1_000) to "contacts_read"))
        assertTrue(result.calls.isEmpty())
        assertEquals(1, result.absorbed.getValue(record).single().count)
    }

    @Test fun onlyAsManyCallsAsTheRecordCountsAreAbsorbed() {
        val record = access(1_000, count = 1)
        val result = absorb(listOf(record to "contacts_read"), listOf(call(1_000, count = 3) to "contacts_read"))
        assertEquals(1, result.absorbed.getValue(record).single().count)
        assertEquals(2, result.calls.single().first.count)
    }

    @Test fun aCallFurtherFromTheRecordStaysItsOwn() {
        val record = access(1_000)
        val result = absorb(listOf(record to "contacts_read"),
            listOf(call(1_000 + Overlap.SLACK_MS + 1) to "contacts_read"))
        assertTrue(result.absorbed.isEmpty())
        assertEquals(1, result.calls.size)
    }

    @Test fun aRecordOfAnotherKindOnlyAbsorbsWhereTheRulesSay() {
        val record = access(1_000, op = "wifi_info")
        val query = call(1_000) to "location"
        assertTrue(absorb(listOf(record to "wifi_info"), listOf(query)) { setOf("location") }.absorbed.isEmpty())
        assertEquals(1, absorb(listOf(record to "wifi_info"), listOf(query)) { setOf("location", "wifi_info") }
            .absorbed.getValue(record).size)
    }

    @Test fun aCallIsCreditedToThePackageThatRunsTheProcess() {
        val record = access(1_000)
        val other = MingjiStore.Call(1_000, 1_000, UID, 4_242, "com.other.app", "IContentProvider", "query", 1, "top", true)
        val result = Overlap.absorb(listOf(record to "contacts_read"), listOf(other to "contacts_read"), ownerOf = { "com.other.app" })
        assertTrue(result.absorbed.isEmpty())
        assertEquals(1, result.calls.size)
    }

    @Test fun aRecordWithoutAPackageAbsorbsNothing() {
        val result = absorb(listOf(access(1_000, pkg = null) to "contacts_read"), listOf(call(1_000) to "contacts_read"))
        assertTrue(result.absorbed.isEmpty())
        assertEquals(1, result.calls.size)
    }

    private companion object {
        const val UID = 10_123
        const val PKG = "com.example.app"
    }
}
