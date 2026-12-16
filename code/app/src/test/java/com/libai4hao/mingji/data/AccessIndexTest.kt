// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * The index must answer exactly what walking the app's accesses answers, or a call is left out (or
 * counted) for a reason the rule never meant.
 */
class AccessIndexTest {
    private val slack = 60_000L
    private val key = AppKey(10_350, "com.example.app")
    private val other = AppKey(10_351, "com.example.other")

    private fun access(
        t: Long, end: Long = t, uid: Int = 10_350, pkg: String? = "com.example.app", result: Int = 0
    ) = MingjiStore.Access(t, end, "op", uid, pkg, null, 1, "fg", true, result, false, "live")

    private fun naive(
        accesses: List<Pair<MingjiStore.Access, String>>, key: AppKey, kinds: Set<String>,
        callStart: Long, callEnd: Long
    ): Boolean = accesses.filter { (a, _) -> !a.denied && a.pkg != null }
        .filter { (a, _) -> a.uid == key.uid && a.pkg == key.pkg }
        .any { (a, c) ->
            c in kinds && a.t - slack <= callEnd && callStart <= maxOf(a.end, a.t) + slack
        }

    @Test
    fun aCallAtTheSlacksEdgeStillFindsItsAccess() {
        val rows = listOf(access(1_000_000) to "location")
        val index = AccessIndex(rows, slack)
        assertTrue(index.any(key, setOf("location"), 1_000_000, 1_000_000))
        assertTrue(index.any(key, setOf("location"), 1_000_000 + slack, 1_000_000 + slack))
        assertTrue(index.any(key, setOf("location"), 1_000_000 - slack, 1_000_000))
        assertFalse(index.any(key, setOf("location"), 1_000_000 + slack + 1, 1_000_000 + slack + 1))
        assertFalse(index.any(key, setOf("location"), 1_000_000 - slack - 1, 1_000_000 - slack - 1))
    }

    @Test
    fun anAccessOfAnotherKindOrAppDoesNotCount() {
        val rows = listOf(
            access(1_000_000) to "location",
            access(1_000_000, uid = 10_351, pkg = "com.example.other") to "contacts",
            access(1_000_000, result = 1) to "contacts"
        )
        val index = AccessIndex(rows, slack)
        assertFalse(index.any(key, setOf("contacts"), 1_000_000, 1_000_000))
        assertFalse(index.any(key, setOf("messages"), 1_000_000, 1_000_000))
        assertTrue(index.any(other, setOf("contacts"), 1_000_000, 1_000_000))
    }

    @Test
    fun aRefusedOrUnnamedAccessNeverStandsForACall() {
        val rows = listOf(access(1_000_000, result = 1) to "contacts", access(1_000_000, pkg = null) to "contacts")
        val index = AccessIndex(rows, slack)
        assertFalse(index.any(key, setOf("contacts"), 1_000_000, 1_000_000))
    }

    @Test
    fun aLongAccessStandsForACallThatStartsBeforeItEnds() {
        val rows = listOf(access(1_000_000, end = 1_000_000 + 10 * slack) to "camera")
        val index = AccessIndex(rows, slack)
        assertTrue(index.any(key, setOf("camera"), 1_000_000 + 5 * slack, 1_000_000 + 5 * slack))
    }

    /** The same answer as the row-by-row check, over rows the sort has to put in order first. */
    @Test
    fun theIndexAnswersWhatTheScanAnswers() {
        val random = Random(20261215)
        repeat(200) { round ->
            val rows = List(60) { i ->
                val t = 1_000_000 + random.nextLong(0, 600_000)
                val end = t + random.nextLong(0, if (round % 3 == 0) 120_000 else 5_000)
                access(
                    t, end, uid = if (i % 7 == 0) 10_351 else 10_350,
                    pkg = if (i % 11 == 0) "com.example.other" else "com.example.app",
                    result = if (i % 13 == 0) 1 else 0
                ) to listOf("location", "contacts", "camera")[i % 3]
            }.shuffled(random)
            val index = AccessIndex(rows, slack)
            repeat(40) {
                val start = 1_000_000 + random.nextLong(0, 700_000)
                val end = start + random.nextLong(0, 200_000)
                val kinds = setOf("location", "contacts", "camera").filter { random.nextBoolean() }.toSet()
                if (kinds.isEmpty()) return@repeat
                for (k in listOf(key, other)) {
                    val expected = naive(rows, k, kinds, start, end)
                    val answer = index.any(k, kinds, start, end)
                    if (expected != answer) {
                        throw AssertionError("round $round at $start-$end for ${k.pkg}: scan says $expected, index $answer")
                    }
                }
            }
        }
    }
}