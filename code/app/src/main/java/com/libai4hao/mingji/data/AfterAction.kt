// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

/**
 * What was observed after a change: for each limiting change still in effect, the app's records
 * before it (up to seven days) and after it, compared only as counts. Nothing here claims cause:
 * [Verdict.ABSENT] means no matching record was observed in a period the monitor covered long
 * enough to say so, and [Verdict.ELEVATED] only says the rate after is higher than before.
 *
 * Counts include every source (the system's own per-access history may fill stretches without a
 * monitoring session). An absence is never concluded from a stretch the monitoring sessions did
 * not cover: that needs at least [MIN_POST_COVERED_MS] after the change and half of the elapsed time.
 * The system's time-slot counts (op_history) have no moment and are not used.
 */
object AfterAction {
    const val BEFORE_MS = 7L * 24 * 3_600_000L
    const val MIN_POST_COVERED_MS = 24L * 3_600_000L
    const val MIN_BEFORE_COVERED_MS = 12L * 3_600_000L

    enum class Status { OBSERVED, NEED_MORE, NO_COVERAGE, BASELINE }
    enum class Verdict { NONE, ABSENT, STILL, ELEVATED }

    data class Tally(
        val total: Int = 0, val denied: Int = 0, val background: Int = 0, val processStarts: Int = 0,
        val connections: Int = 0, val lookups: Int = 0, val sentBackground: Long = 0
    ) {
        /** The count a verdict is about for [measure]. */
        fun primary(measure: EffectsRules.Measure): Long = when (measure) {
            EffectsRules.Measure.ACCESS -> total.toLong()
            EffectsRules.Measure.BACKGROUND -> background.toLong() + processStarts
            EffectsRules.Measure.NETWORK -> connections.toLong() + lookups
            EffectsRules.Measure.ALL -> total.toLong() + processStarts + connections + lookups
        }
    }

    /** What a change is compared over: all accesses, one category, one op, background activity, the network, or everything. */
    sealed interface Metric {
        data class Access(val category: String? = null, val op: String? = null, val all: Boolean = true) : Metric
        data object Background : Metric
        data object Network : Metric
        data object All : Metric
    }

    data class Effect(
        val key: AppKey,
        val change: MingjiStore.UserAction,
        val rule: EffectsRules.Rule,
        val target: String?,
        val status: Status,
        val verdict: Verdict,
        val before: Tally,
        val after: Tally,
        val coveredBeforeMs: Long,
        val coveredAfterMs: Long,
        val partial: Boolean
    )

    /** The metric a change is observed by; null for a change with no rule (or an undo). */
    fun metric(change: MingjiStore.UserAction, rules: EffectsRules): Metric? {
        if (change.action == "forceStop" || change.action in ChangeAudit.UNDOES) return null
        val rule = rules.rule(change.action) ?: return null
        return when (change.action) {
            "permissionOff" -> rules.categoryOf(change.detail.orEmpty())?.let { Metric.Access(category = it, all = false) }
                ?: Metric.Access(all = true)
            "permissionAllOff", "disable" -> if (change.action == "disable") Metric.All else Metric.Access(all = true)
            "opOff" -> change.detail?.takeIf { it.isNotEmpty() }?.let { Metric.Access(op = it, all = false) }
                ?: Metric.Access(all = true)
            "bucketRestrict", "batteryRemove" -> Metric.Background
            "networkDeny" -> Metric.Network
            else -> if (rule.measure == EffectsRules.Measure.ALL) Metric.All else null
        }
    }

    /**
     * The changes still in effect for one app, of successful rows only. An undo clears what it
     * reverses; a later change of the same family replaces the earlier one.
     */
    fun active(rows: List<MingjiStore.UserAction>, rules: EffectsRules): List<MingjiStore.UserAction> {
        val active = LinkedHashMap<String, MingjiStore.UserAction>()
        fun family(action: String) = when (action) {
            "permissionOff", "permissionAllOff", "permissionOn", "permissionRestoreAll" -> "permission"
            "opOff", "opOn" -> "op"
            "bucketRestrict", "bucketRestore" -> "bucket"
            "batteryRemove", "batteryRestore" -> "battery"
            "networkDeny", "networkAllow" -> "network"
            "disable", "enable" -> "disable"
            else -> null
        }
        fun keyOf(row: MingjiStore.UserAction): String {
            val family = family(row.action) ?: return row.action
            val target = when (family) {
                "permission" -> if (row.action == "permissionAllOff" || row.action == "permissionRestoreAll") "*" else row.detail.orEmpty()
                "op" -> row.detail.orEmpty()
                else -> ""
            }
            return "$family|$target"
        }
        for (row in rows.filter { it.ok }.sortedBy { it.t }) {
            val action = row.action
            when {
                action == "permissionAllOff" -> {
                    active.keys.filter { it.startsWith("permission|") }.forEach { active.remove(it) }
                    active["permission|*"] = row
                }
                action == "permissionRestoreAll" -> active.keys.filter { it.startsWith("permission|") }.forEach { active.remove(it) }
                action == "permissionOn" -> active.remove("permission|${row.detail.orEmpty()}")
                action == "permissionOff" -> active[keyOf(row)] = row
                action == "opOn" -> active.remove("op|${row.detail.orEmpty()}")
                action == "opOff" -> if (row.detail.isNullOrEmpty()) continue else active[keyOf(row)] = row
                action in setOf("bucketRestore", "batteryRestore", "networkAllow") -> active.remove(keyOf(row))
                action in setOf("bucketRestrict", "batteryRemove", "networkDeny") -> active[keyOf(row)] = row
                action == "enable" || action in setOf("uninstall", "remove", "removeSystem", "reinstall") ->
                    active.keys.filter { it.startsWith("disable|") }.forEach { active.remove(it) }
                action == "disable" -> active[keyOf(row)] = row
                else -> if (rules.rule(action) != null) active[keyOf(row)] = row
            }
        }
        return active.values.sortedBy { it.t }
    }

    /**
     * Compares one change at [change].t. [count] returns the records of [metric] in a window, from
     * every source; [quality] is how each source was watched over the windows compared (see
     * [ObservationQuality]): time no monitoring session covered says nothing, and a source the
     * profile left out, kept off, or broke off — or whose collection cannot be told — over the
     * window marks the comparison partial.
     */
    fun evaluate(
        key: AppKey, change: MingjiStore.UserAction, rules: EffectsRules,
        quality: ObservationQuality.Quality, now: Long,
        count: (metric: Metric, from: Long, to: Long) -> Tally
    ): Effect? {
        if (!change.ok) return null
        val rule = rules.rule(change.action) ?: return null
        val metric = metric(change, rules) ?: return null
        val t = change.t
        val beforeFrom = maxOf(0L, t - BEFORE_MS)
        val before = count(metric, beforeFrom, t)
        val after = count(metric, t, now)
        val coveredBefore = quality.watched(beforeFrom, t)
        val coveredAfter = quality.watched(t, now)
        val elapsedAfter = (now - t).coerceAtLeast(0L)
        val afterPrimary = after.primary(rule.measure)
        val beforePrimary = before.primary(rule.measure)
        val status = when {
            coveredAfter == 0L && afterPrimary == 0L -> Status.NO_COVERAGE
            coveredAfter < MIN_POST_COVERED_MS || coveredAfter * 2 < elapsedAfter -> Status.NEED_MORE
            coveredBefore < MIN_BEFORE_COVERED_MS || beforePrimary == 0L -> Status.BASELINE
            else -> Status.OBSERVED
        }
        val verdict = if (status != Status.OBSERVED) Verdict.NONE else when {
            afterPrimary == 0L -> Verdict.ABSENT
            rate(afterPrimary, coveredAfter) > rate(beforePrimary, coveredBefore) -> Verdict.ELEVATED
            else -> Verdict.STILL
        }
        val partial = rule.partial ||
            (rule.measure in setOf(EffectsRules.Measure.ACCESS, EffectsRules.Measure.ALL) &&
                (quality.missing(ObservationQuality.Source.CALLS) || quality.unsure(ObservationQuality.Source.CALLS))) ||
            (rule.measure in setOf(EffectsRules.Measure.NETWORK, EffectsRules.Measure.ALL) &&
                (quality.missing(ObservationQuality.Source.BYTES) || quality.unsure(ObservationQuality.Source.BYTES)))
        val target = when (metric) {
            is Metric.Access -> metric.category ?: metric.op
            else -> change.detail
        }
        return Effect(key, change, rule, target, status, verdict, before, after, coveredBefore, coveredAfter, partial)
    }

    private fun rate(count: Long, coveredMs: Long): Double = if (coveredMs <= 0L) 0.0 else count * 3_600_000.0 / coveredMs

    /** The app's records for [metric] in [from]..[to], from the tables as stored. */
    fun count(
        store: MingjiStorage, access: AccessRules?, uid: Int, metric: Metric, from: Long, to: Long
    ): Tally {
        var total = 0; var denied = 0; var background = 0; var starts = 0
        var connections = 0; var lookups = 0; var sentBackground = 0L
        fun unattended(state: String?, screen: Boolean?): Boolean =
            screen == false || state in setOf("fgsvc", "bg", "cch", "gone")
        val wantAccess = metric !is Metric.Network
        if (wantAccess) {
            store.forEachAccess(from, to, uid) { a ->
                val matches = when (metric) {
                    is Metric.Access -> metric.all || metric.op == a.op ||
                        (metric.category != null && access?.categoryOf(a.op) == metric.category)
                    Metric.Background -> unattended(a.state, a.screen)
                    else -> true
                }
                if (!matches) return@forEachAccess
                total += a.count
                if (a.denied) denied += a.count
                if (unattended(a.state, a.screen)) background += a.count
            }
            store.forEachCall(from, to, uid) { c ->
                val matches = when (metric) {
                    is Metric.Access -> metric.all ||
                        (metric.category != null && access?.categoryOfCall(c.iface, c.method) == metric.category)
                    Metric.Background -> unattended(c.state, c.screen)
                    else -> true
                }
                if (!matches) return@forEachCall
                total += c.count
                if (unattended(c.state, c.screen)) background += c.count
            }
            store.processStarts(from, to, uid).forEach { _ -> starts++ }
        }
        if (metric is Metric.Network || metric is Metric.All) {
            store.forEachConnection(from, to, uid) { c ->
                connections++
                sentBackground += c.sentUnattended ?: 0L
            }
            store.forEachLookup(from, to, uid) { l -> lookups += l.count }
        }
        return Tally(total, denied, background, starts, connections, lookups, sentBackground)
    }
}