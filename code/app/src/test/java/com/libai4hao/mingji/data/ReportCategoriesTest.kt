// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

/**
 * Totals per category are now counted as the records are read instead of from one object per record.
 * They must equal what gathering those objects and grouping them answers, whatever the window holds,
 * or a count, a per-app split, a background share or a last-seen time quietly changes.
 */
class ReportCategoriesTest {
    private fun access(
        t: Long, uid: Int = 1000, pkg: String? = "com.example.app", count: Int = 1, end: Long = t,
        state: String? = "fg", screen: Boolean? = true, result: Int = 0
    ) = MingjiStore.Access(t, end, "op", uid, pkg, null, count, state, screen, result, false, "live")

    private fun call(
        t: Long, uid: Int = 1000, process: String? = "com.example.app", count: Int = 1, end: Long = t,
        state: String? = "fg", screen: Boolean? = true
    ) = MingjiStore.Call(t, end, uid, 1, process, "iface", "method", count, state, screen)

    /** What grouping one object per record answers, kept here as the reading the totals must match. */
    private fun gathering(
        accesses: List<Pair<MingjiStore.Access, String>>, calls: List<Pair<MingjiStore.Call, String>>
    ): Map<String, CategorySummary> {
        class Event(
            val category: String, val key: AppKey, val count: Int, val end: Long, val unattended: Boolean, val denied: Boolean
        )

        val events = accesses.map { (a, c) ->
            Event(c, AppKey(a.uid, a.pkg), a.count, maxOf(a.t, a.end), !a.denied && ReportBuilder.isUnattended(a.state, a.screen), a.denied)
        } + calls.map { (c, category) ->
            Event(category, AppKey(c.uid, c.process), c.count, maxOf(c.t, c.end), ReportBuilder.isUnattended(c.state, c.screen), false)
        }
        return events.filter { !it.denied }.groupBy { it.category }.map { (id, list) ->
            val byApp = list.groupBy({ it.key }, { it.count }).map { (k, v) -> k to v.sum() }.sortedByDescending { it.second }
            CategorySummary(id, list.sumOf { it.count }, byApp, list.filter { it.unattended }.sumOf { it.count }, list.maxOf { it.end })
        }.associateBy { it.id }
    }

    /**
     * The same totals with ties in [CategorySummary.byApp] put in one order: the totals decide the
     * counts, and a tie is presented by uid now, so the order of tied apps is not compared here.
     */
    private fun normalized(totals: Map<String, CategorySummary>): Map<String, CategorySummary> = totals.mapValues { (_, summary) ->
        summary.copy(byApp = summary.byApp.sortedWith(
            compareBy<Pair<AppKey, Int>> { it.first.uid }.thenBy { it.first.pkg ?: "" }
        ))
    }

    @Test
    fun `totals match grouping one object per record`() {
        val random = Random(20261215)
        val states = listOf("fg", "bg", "fgsvc", "cch", "gone", ReportBuilder.PERSISTENT, null)
        val categories = listOf("location", "camera", "clipboard", "contacts")
        val uids = listOf(1000, 1001, 1002)
        val keyOf = { c: MingjiStore.Call -> AppKey(c.uid, c.process) }
        repeat(200) {
            val accesses = List(random.nextInt(0, 60)) {
                access(
                    t = random.nextLong(0, 10_000L),
                    uid = uids[random.nextInt(uids.size)],
                    pkg = if (random.nextInt(10) == 0) null else "com.example.p${random.nextInt(3)}",
                    count = random.nextInt(1, 6),
                    end = random.nextLong(0, 10_000L),
                    state = states[random.nextInt(states.size)],
                    screen = listOf(true, false, null)[random.nextInt(3)],
                    result = listOf(0, 0, 0, 1, 2, 3)[random.nextInt(6)]
                ) to categories[random.nextInt(categories.size)]
            }
            val calls = List(random.nextInt(0, 20)) {
                call(
                    t = random.nextLong(0, 10_000L),
                    uid = uids[random.nextInt(2)],
                    process = "com.example.p${random.nextInt(3)}",
                    count = random.nextInt(1, 4),
                    end = random.nextLong(0, 10_000L),
                    state = states[random.nextInt(states.size)],
                    screen = listOf(true, false, null)[random.nextInt(3)]
                ) to categories[random.nextInt(categories.size)]
            }
            assertEquals(normalized(gathering(accesses, calls)), normalized(ReportBuilder.categorySummaries(accesses, calls, keyOf)))
        }
    }

    @Test
    fun `totals added one uid at a time match adding them together`() {
        val random = Random(20261216)
        val states = listOf("fg", "bg", "cch", null)
        val categories = listOf("location", "camera", "contacts")
        val uids = listOf(1000, 1001)
        val keyOf = { c: MingjiStore.Call -> AppKey(c.uid, c.process) }
        repeat(100) {
            val accesses = List(random.nextInt(1, 40)) {
                access(
                    t = random.nextLong(0, 5_000L),
                    uid = uids[random.nextInt(uids.size)],
                    count = random.nextInt(1, 5),
                    end = random.nextLong(0, 5_000L),
                    state = states[random.nextInt(states.size)],
                    result = listOf(0, 0, 1, 2)[random.nextInt(4)]
                ) to categories[random.nextInt(categories.size)]
            }
            val calls = List(random.nextInt(0, 10)) {
                call(t = random.nextLong(0, 5_000L), uid = uids[random.nextInt(uids.size)], count = random.nextInt(1, 4)) to
                    categories[random.nextInt(categories.size)]
            }
            val together = ReportBuilder.CategoryTotals().also { it.add(accesses, calls, keyOf) }.summaries()
            val sliced = ReportBuilder.CategoryTotals()
            for (uid in uids) {
                sliced.add(accesses.filter { it.first.uid == uid }, calls.filter { it.first.uid == uid }, keyOf)
            }
            assertEquals(normalized(together), normalized(sliced.summaries()))
        }
    }

    @Test
    fun `a refused attempt joins no category but still ends at its time`() {
        val rows = listOf(
            access(t = 100, count = 2, end = 150) to "location",
            access(t = 200, count = 5, end = 260, result = 1) to "location",
            access(t = 300, count = 1, end = 310, state = "bg") to "camera"
        )
        val totals = ReportBuilder.categorySummaries(rows, emptyList())
        assertEquals(listOf("camera", "location"), totals.keys.sorted())
        assertEquals(2, totals.getValue("location").count)
        assertEquals(150L, totals.getValue("location").last)
        assertEquals(1, totals.getValue("camera").count)
        assertEquals(1, totals.getValue("camera").background)
    }

    @Test
    fun `a call joins the category of the app it is attributed to`() {
        val calls = listOf(
            call(t = 100, count = 3, end = 120) to "contacts"
        )
        val totals = ReportBuilder.categorySummaries(
            emptyList(), calls,
            callKey = { AppKey(it.uid, "com.example.owner") }
        )
        assertEquals(listOf(AppKey(1000, "com.example.owner") to 3), totals.getValue("contacts").byApp)
    }

    @Test
    fun `the peak counts refused attempts only when asked for them`() {
        val rules = AttentionRules(items = emptyList(), frequentPerHour = 3)
        val accesses = (1..2).map { access(t = 1_000L * it, count = 1, result = 1) to "location" } +
            (1..4).map { access(t = 5_000L + 1_000L * it, count = 1) to "location" }
        val granted = ReportBuilder.peak(accesses, emptyList(), denied = false, rules = rules)
        val refused = ReportBuilder.peak(accesses, emptyList(), denied = true, rules = rules)
        assertEquals(4, granted?.count)
        assertEquals(Peak("location", 4, 6_000L, 9_000L), granted)
        assertNull(refused)
    }

    @Test
    fun `a call never counts as a refused attempt`() {
        val rules = AttentionRules(items = emptyList(), frequentPerHour = 2)
        val calls = (1..3).map { call(t = 1_000L * it) to "contacts" }
        assertNull(ReportBuilder.peak(emptyList(), calls, denied = true, rules = rules))
        assertEquals(3, ReportBuilder.peak(emptyList(), calls, denied = false, rules = rules)?.count)
    }

    @Test
    fun `routine list reads are split from sensitive frequent reads`() {
        val rules = AttentionRules(
            items = emptyList(), frequentPerHour = 60,
            byCategory = mapOf("installed_apps" to 20, "clipboard_read" to 10),
            lowSensitivityCategories = setOf("installed_apps", "app_usage", "running_apps")
        )
        val accesses = (1..100).map { access(t = 1_000L * it) to "installed_apps" } +
            (1..12).map { access(t = 200_000L + 1_000L * it) to "clipboard_read" }
        val sensitive = ReportBuilder.peak(accesses, emptyList(), denied = false, rules, exclude = rules.lowSensitivityCategories)
        val routine = ReportBuilder.peak(accesses, emptyList(), denied = false, rules, only = rules.lowSensitivityCategories)
        assertEquals("clipboard_read", sensitive?.category)
        assertEquals(12, sensitive?.count)
        assertEquals("installed_apps", routine?.category)
        assertEquals(100, routine?.count)
    }

    @Test
    fun `an empty low sensitivity set raises no routine peak`() {
        val rules = AttentionRules(
            items = emptyList(), frequentPerHour = 60,
            byCategory = mapOf("installed_apps" to 20),
            lowSensitivityCategories = emptySet()
        )
        val accesses = (1..30).map { access(t = 1_000L * it) to "installed_apps" }
        assertNull(ReportBuilder.peak(accesses, emptyList(), denied = false, rules, only = rules.lowSensitivityCategories))
    }
}
