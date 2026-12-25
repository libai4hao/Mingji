// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.ProbeProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AfterActionTest {
    private val rules = EffectsRules.parse(
        """
        {"actions":{"permissionOff":{"measure":"ACCESS"},"opOff":{"measure":"ACCESS","partial":true},
        "bucketRestrict":{"measure":"BACKGROUND"},"networkDeny":{"measure":"NETWORK","partial":true},
        "disable":{"measure":"ALL"}},
        "permissions":{"android.permission.CAMERA":"camera"}}
        """
    )
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val key = AppKey(10_100, "a.b")

    private fun change(t: Long, action: String, detail: String? = null, ok: Boolean = true) =
        MingjiStore.UserAction(t, 10_100, "a.b", action, ok = ok, result = if (ok) "DONE" else "FAILED", detail = detail)

    @Test
    fun theRuleFileNamesEveryLimitingActionAndTheCommonPermissions() {
        val assets = java.io.File("src/main/assets/rules/effects.json").readText()
        val loaded = EffectsRules.parse(assets)
        for (action in listOf("permissionOff", "permissionAllOff", "opOff", "bucketRestrict", "batteryRemove",
            "networkDeny", "disable")) {
            assertNotNull("rule for $action", loaded.rule(action))
        }
        assertTrue(loaded.rule("networkDeny")!!.partial)
        assertEquals("camera", loaded.categoryOf("android.permission.CAMERA"))
        assertEquals("microphone", loaded.categoryOf("android.permission.RECORD_AUDIO"))
        assertEquals("location_precise", loaded.categoryOf("android.permission.ACCESS_FINE_LOCATION"))
    }

    @Test
    fun onlySuccessfulChangesStillInEffectAreCompared() {
        val t = 1_000_000L
        val rows = listOf(
            change(t, "permissionOff", "android.permission.CAMERA"),
            change(t, "permissionOff", "android.permission.RECORD_AUDIO"),
            change(t + 10, "opOff", "RUN_IN_BACKGROUND"),
            change(t + 20, "bucketRestrict"),
            change(t + 30, "networkDeny"),
            change(t + 40, "forceStop"),
            change(t + 50, "permissionOff", "android.permission.READ_SMS", ok = false)
        )
        assertEquals(listOf("permissionOff", "permissionOff", "opOff", "bucketRestrict", "networkDeny"),
            AfterAction.active(rows, rules).map { it.action })

        val undone = rows + listOf(
            change(t + 60, "permissionOn", "android.permission.CAMERA"),
            change(t + 61, "opOn", "RUN_IN_BACKGROUND"),
            change(t + 62, "bucketRestore"),
            change(t + 63, "networkAllow")
        )
        assertEquals(1, AfterAction.active(undone, rules).count { it.detail == "android.permission.RECORD_AUDIO" })
    }

    @Test
    fun aLaterChangeOfTheSameKindReplacesTheEarlierOneAndAllOffClearsPermissions() {
        val t = 1_000_000L
        val later = AfterAction.active(listOf(
            change(t, "permissionOff", "android.permission.CAMERA"),
            change(t + 10, "permissionAllOff")
        ), rules)
        assertEquals(listOf("permissionAllOff"), later.map { it.action })

        val restored = AfterAction.active(listOf(
            change(t, "permissionAllOff"),
            change(t + 10, "permissionRestoreAll")
        ), rules)
        assertTrue(restored.isEmpty())
    }

    @Test
    fun aPermissionChangeIsObservedByItsCategoryAndAnUnlistedOneByAllAccesses() {
        val camera = AfterAction.metric(change(0, "permissionOff", "android.permission.CAMERA"), rules)
        assertEquals(AfterAction.Metric.Access(category = "camera", all = false), camera)
        assertEquals(AfterAction.Metric.Access(all = true), AfterAction.metric(change(0, "permissionOff", "x.y.Z"), rules))
        assertEquals(AfterAction.Metric.Access(op = "RUN_IN_BACKGROUND", all = false),
            AfterAction.metric(change(0, "opOff", "RUN_IN_BACKGROUND"), rules))
        assertEquals(AfterAction.Metric.Background, AfterAction.metric(change(0, "bucketRestrict"), rules))
        assertEquals(AfterAction.Metric.Network, AfterAction.metric(change(0, "networkDeny"), rules))
        assertNull(AfterAction.metric(change(0, "forceStop"), rules))
        assertNull(AfterAction.metric(change(0, "permissionOn", "android.permission.CAMERA"), rules))
    }

    private val t = 10 * 86_400_000L

    /** How the sources were watched over a window holding [spans]; a profile note decides what was collected. */
    private fun qualityOf(
        spans: List<LongRange>,
        before: MingjiStore.MonitorEvent? = null,
        notes: List<MingjiStore.MonitorEvent> = emptyList()
    ): ObservationQuality.Quality {
        val from = spans.minOfOrNull { it.first } ?: 0L
        val to = spans.maxOfOrNull { it.last } ?: 0L
        return ObservationQuality.over(minOf(from, before?.t ?: from), to, spans, before, notes)
    }

    private fun evaluate(
        now: Long, spans: List<LongRange>, before: AfterAction.Tally, after: AfterAction.Tally,
        change: MingjiStore.UserAction = change(t, "permissionOff", "android.permission.CAMERA"),
        quality: ObservationQuality.Quality = qualityOf(spans)
    ): AfterAction.Effect? = AfterAction.evaluate(key, change, rules, quality, now) { _, from, to ->
        if (to <= t) before else after
    }

    @Test
    fun noRecordsAfterAChangeWithoutCoverageIsNoCoverageNotAbsent() {
        val e = evaluate(t + day, listOf(t - day..t), AfterAction.Tally(total = 10), AfterAction.Tally())!!
        assertEquals(AfterAction.Status.NO_COVERAGE, e.status)
        assertEquals(AfterAction.Verdict.NONE, e.verdict)
        assertNull(evaluate(t + day, listOf(t - day..t), AfterAction.Tally(total = 10), AfterAction.Tally(),
            change(t, "permissionOff", "android.permission.CAMERA", ok = false)))
    }

    @Test
    fun aVerdictNeedsAtLeastADayAfterAndHalfTheElapsedTimeCovered() {
        val short = evaluate(t + 2 * day, listOf(t - day..t, t..t + 12 * hour),
            AfterAction.Tally(total = 5), AfterAction.Tally())!!
        assertEquals(AfterAction.Status.NEED_MORE, short.status)

        val thin = evaluate(t + 3 * day, listOf(t - day..t, t..t + day),
            AfterAction.Tally(total = 5), AfterAction.Tally())!!
        assertEquals(AfterAction.Status.NEED_MORE, thin.status)

        val enough = evaluate(t + 2 * day, listOf(t - day..t, t..t + day + hour),
            AfterAction.Tally(total = 5), AfterAction.Tally())!!
        assertEquals(AfterAction.Status.OBSERVED, enough.status)
        assertEquals(AfterAction.Verdict.ABSENT, enough.verdict)
    }

    @Test
    fun aShortOrEmptyBaselineIsNotCompared() {
        val short = evaluate(t + 2 * day, listOf(t - 6 * hour..t, t..t + 2 * day),
            AfterAction.Tally(total = 5), AfterAction.Tally(total = 1))!!
        assertEquals(AfterAction.Status.BASELINE, short.status)

        val empty = evaluate(t + 2 * day, listOf(t - 2 * day..t, t..t + 2 * day),
            AfterAction.Tally(), AfterAction.Tally(total = 1))!!
        assertEquals(AfterAction.Status.BASELINE, empty.status)
    }

    @Test
    fun recordsStillSeenAreStillOrHigherComparedAsRatesOverCoveredTime() {
        val spans = listOf(t - 2 * day..t, t..t + 2 * day)
        val still = evaluate(t + 2 * day, spans, AfterAction.Tally(total = 8), AfterAction.Tally(total = 4))!!
        assertEquals(AfterAction.Status.OBSERVED, still.status)
        assertEquals(AfterAction.Verdict.STILL, still.verdict)

        val higher = evaluate(t + 2 * day, spans, AfterAction.Tally(total = 2), AfterAction.Tally(total = 6))!!
        assertEquals(AfterAction.Verdict.ELEVATED, higher.verdict)
    }

    @Test
    fun aPartialMetricOrMissingCollectionMarksTheComparisonPartial() {
        val spans = listOf(t - day..t, t..t + 2 * day)
        val op = evaluate(t + 2 * day, spans, AfterAction.Tally(total = 4), AfterAction.Tally(),
            change(t, "opOff", "RUN_IN_BACKGROUND"))!!
        assertTrue(op.partial)

        // Call tracing off under the profile while the monitor was watching marks the comparison partial.
        val profile = MingjiStore.MonitorEvent(t - day - 1, ProbeProtocol.COLLECTION_CHANGED, CollectionProfile.SAVER.id)
        val gaps = evaluate(t + 2 * day, spans, AfterAction.Tally(total = 4), AfterAction.Tally(),
            quality = qualityOf(spans, before = profile))!!
        assertTrue(gaps.partial)
        assertFalse(evaluate(t + 2 * day, spans, AfterAction.Tally(total = 4), AfterAction.Tally())!!.partial)

        // A profile this build does not know leaves collection unsure: partial too, never taken as complete.
        val unknown = MingjiStore.MonitorEvent(t - day - 1, ProbeProtocol.COLLECTION_CHANGED, "battery")
        val unsure = evaluate(t + 2 * day, spans, AfterAction.Tally(total = 4), AfterAction.Tally(),
            quality = qualityOf(spans, before = unknown))!!
        assertTrue(unsure.partial)

        // A profile left out calls only after monitoring had stopped: nothing was being watched there, so
        // the profile left nothing out and the comparison is not partial on that account.
        val afterStop = ObservationQuality.over(t - day - 1, t + 2 * day, listOf(t - day..t),
            MingjiStore.MonitorEvent(t - day - 1, ProbeProtocol.COLLECTION_CHANGED, CollectionProfile.FULL.id),
            listOf(MingjiStore.MonitorEvent(t + hour, ProbeProtocol.COLLECTION_CHANGED, CollectionProfile.SAVER.id)))
        assertFalse(afterStop.leftOut)
        assertFalse(evaluate(t + 2 * day, listOf(t - day..t), AfterAction.Tally(total = 4), AfterAction.Tally(),
            quality = afterStop)!!.partial)
    }
}