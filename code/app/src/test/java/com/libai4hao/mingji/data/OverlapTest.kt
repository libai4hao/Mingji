// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** One action seen twice — as a traced call and as a permission record — is counted once. */
class OverlapTest {
    private fun access(
        t: Long,
        end: Long = t,
        op: String = "read_contacts",
        pkg: String? = PKG,
        count: Int = 1,
        uid: Int = UID
    ) = MingjiStore.Access(t, end, op, uid, pkg, null, count, "top", true, 0, false, "live")

    private fun call(
        t: Long,
        end: Long = t,
        count: Int = 1,
        iface: String = "IContentProvider",
        method: String = "query",
        process: String? = PKG,
        uid: Int = UID
    ) = MingjiStore.Call(t, end, uid, 4_242, process, iface, method, count, "top", true)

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

    /** The row-by-row reading kept as the reference the indexed version must equal. */
    private fun naive(
        accesses: List<Pair<MingjiStore.Access, String>>,
        calls: List<Pair<MingjiStore.Call, String>>,
        ownerOf: (MingjiStore.Call) -> String?,
        recordedAs: (String) -> Set<String>
    ): Pair<List<Pair<MingjiStore.Call, String>>, Map<MingjiStore.Access, List<MingjiStore.Call>>> {
        val room = HashMap<MingjiStore.Access, Int>()
        accesses.forEach { (a, _) -> room[a] = a.count }
        val byKey = accesses.filter { it.first.pkg != null }.groupBy({ (access, category) ->
            AppKey(access.uid, access.pkg) to category
        }, { it.first })
        val absorbed = LinkedHashMap<MingjiStore.Access, MutableList<MingjiStore.Call>>()
        val left = ArrayList<Pair<MingjiStore.Call, String>>()
        for (entry in calls.sortedBy { it.first.t }) {
            val (call, category) = entry
            var remaining = call.count
            val key = AppKey(call.uid, ownerOf(call))
            val candidates = (listOf(category) + (recordedAs(category) - category)).flatMap { byKey[key to it].orEmpty() }
            for (a in candidates) {
                if (remaining == 0) break
                if (call.t > maxOf(a.t, a.end) + Overlap.SLACK_MS || call.end < a.t - Overlap.SLACK_MS) continue
                val take = minOf(remaining, room.getValue(a))
                if (take == 0) continue
                room[a] = room.getValue(a) - take
                remaining -= take
                absorbed.getOrPut(a) { ArrayList() } += call.copy(count = take)
            }
            if (remaining > 0) left += (if (remaining == call.count) call else call.copy(count = remaining)) to category
        }
        return left to absorbed
    }

    @Test
    fun theIndexedAbsorbMatchesTheRowByRowReading() {
        val random = Random(20261229)
        val categories = listOf("contacts_read", "location", "wifi_info", "clipboard")
        val recordedAs: (String) -> Set<String> = { c ->
            when (c) {
                "location" -> setOf("wifi_info", "location")
                "contacts_read" -> setOf("contacts_read")
                "clipboard" -> linkedSetOf("contacts_read", "clipboard")
                else -> emptySet()
            }
        }
        val ownerOf: (MingjiStore.Call) -> String? = { if (it.uid == UID) PKG else OTHER_PKG }
        val base = 1_700_000_000_000L
        repeat(3000) { round ->
            val n = random.nextInt(0, 40)
            val accesses = List(n) {
                val uid = if (random.nextInt(4) == 0) UID + 1 else UID
                val pkg = when {
                    random.nextInt(8) == 0 -> null
                    uid == UID -> PKG
                    else -> OTHER_PKG
                }
                val t = base + random.nextLong(0, 600_000)
                val end = t + if (round % 5 == 0) random.nextLong(0, 120_000) else random.nextLong(0, 4_000)
                access(
                    t, end, op = categories[random.nextInt(categories.size)], pkg = pkg,
                    count = random.nextInt(1, 5), uid = uid
                ) to categories[random.nextInt(categories.size)]
            }.sortedBy { it.first.t }
            val calls = List(random.nextInt(0, 30)) {
                val uid = if (random.nextInt(4) == 0) UID + 1 else UID
                val t = base + random.nextLong(0, 600_000)
                val end = t + random.nextLong(0, 8_000)
                call(
                    t, end, count = random.nextInt(1, 4), process = if (uid == UID) PKG else OTHER_PKG, uid = uid
                ) to categories[random.nextInt(categories.size)]
            }
            val expected = naive(accesses, calls, ownerOf, recordedAs)
            val actual = Overlap.absorb(accesses, calls, ownerOf, recordedAs)
            assertEquals("round $round calls", expected.first, actual.calls)
            assertEquals("round $round absorbed", expected.second, actual.absorbed)
        }
    }

    @Test
    fun theIndexedAbsorbIsIndependentOfInputOrder() {
        val random = Random(20261230)
        val categories = listOf("contacts_read", "location", "wifi_info", "clipboard")
        val recordedAs: (String) -> Set<String> = { c ->
            when (c) {
                "location" -> setOf("wifi_info", "location")
                "clipboard" -> linkedSetOf("contacts_read", "clipboard")
                else -> emptySet()
            }
        }
        val ownerOf: (MingjiStore.Call) -> String? = { if (it.uid == UID) PKG else OTHER_PKG }
        val base = 1_700_000_000_000L
        repeat(1000) { round ->
            val accesses = List(random.nextInt(0, 30)) {
                val t = base + random.nextLong(0, 300_000)
                val end = t + if (round % 4 == 0) random.nextLong(0, 90_000) else random.nextLong(0, 4_000)
                access(t, end, op = categories[random.nextInt(categories.size)], count = random.nextInt(1, 5)) to
                    categories[random.nextInt(categories.size)]
            }.shuffled(random)
            val calls = List(random.nextInt(0, 25)) {
                val t = base + random.nextLong(0, 300_000)
                call(t, t + random.nextLong(0, 8_000), count = random.nextInt(1, 4)) to
                    categories[random.nextInt(categories.size)]
            }.shuffled(random)
            // Absorption follows start-time order, so an unordered input equals the old row-by-row
            // reading over the same accesses in time order.
            val expected = naive(accesses.sortedBy { it.first.t }, calls, ownerOf, recordedAs)
            val actual = Overlap.absorb(accesses, calls, ownerOf, recordedAs)
            assertEquals("round $round calls", expected.first, actual.calls)
            assertEquals("round $round absorbed", expected.second, actual.absorbed)
        }
    }

    private companion object {
        const val UID = 10_123
        const val PKG = "com.example.app"
        const val OTHER_PKG = "com.example.other"
    }
}
