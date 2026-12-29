// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

/**
 * Answers the classifier's question — did this app's record still show an access of one of these
 * kinds around this call — without walking that app's accesses one by one: per app and kind the
 * accesses are kept in time order with the furthest end so far, and the window is found by binary
 * search over the starts. The answer is the same one the row-by-row check gives: some access starts
 * no later than the call's end (plus the slack) and ends no earlier than the call's start (minus it).
 *
 * Only what went through counts, as before: a refused access gave the app nothing, and one without a
 * package name belongs to no app.
 */
internal class AccessIndex(
    accesses: List<Pair<MingjiStore.Access, String>>,
    private val slack: Long
) {
    /** Starts by time, and the furthest end among the accesses up to each one. */
    private class Slots(val starts: LongArray, val ends: LongArray)

    /** By app, then by kind: asked once per call, so the lookup makes nothing to look up with. */
    private val slots = HashMap<AppKey, HashMap<String, Slots>>()

    init {
        val byKind = HashMap<AppKey, HashMap<String, ArrayList<MingjiStore.Access>>>()
        for ((access, category) in accesses) {
            val pkg = access.pkg ?: continue
            if (access.denied) continue
            byKind.getOrPut(AppKey(access.uid, pkg)) { HashMap() }
                .getOrPut(category) { ArrayList() } += access
        }
        for ((key, kinds) in byKind) {
            val perKind = HashMap<String, Slots>(kinds.size)
            for ((category, list) in kinds) {
                // Rows arrive by time already; the sort is for the few a held-back record displaces.
                list.sortBy { it.t }
                val starts = LongArray(list.size)
                val ends = LongArray(list.size)
                var furthest = Long.MIN_VALUE
                list.forEachIndexed { i, access ->
                    val end = maxOf(access.end, access.t)
                    if (end > furthest) furthest = end
                    starts[i] = access.t
                    ends[i] = furthest
                }
                perKind[category] = Slots(starts, ends)
            }
            slots[key] = perKind
        }
    }

    /** Some access of [kinds] of [key] falls together with a call from [callStart] to [callEnd]. */
    fun any(key: AppKey, kinds: Set<String>, callStart: Long, callEnd: Long): Boolean {
        val perKind = slots[key] ?: return false
        for (kind in kinds) {
            val slots = perKind[kind] ?: continue
            var low = 0
            var high = slots.starts.size - 1
            var at = -1
            while (low <= high) {
                val mid = (low + high) ushr 1
                if (slots.starts[mid] <= callEnd + slack) {
                    at = mid
                    low = mid + 1
                } else {
                    high = mid - 1
                }
            }
            if (at >= 0 && slots.ends[at] >= callStart - slack) return true
        }
        return false
    }
}

/**
 * Answers whether any traced call of an app and kind of data sits around an access, for the
 * call-confirmed kinds (a permission note that counts only beside a traced call): per app and kind
 * the calls in start order with the furthest end so far, and the candidates found by binary search
 * over starts. The answer equals the row-by-row check: some call starts no later than the access's
 * end (plus the slack) and ends no earlier than the access's start (minus it).
 */
internal class CallIndex(
    calls: List<Pair<MingjiStore.Call, String>>,
    private val slack: Long,
    keyOf: (MingjiStore.Call) -> AppKey
) {
    private class Slots(val starts: LongArray, val ends: LongArray)

    private val slots = HashMap<AppKey, HashMap<String, Slots>>()

    init {
        val byKind = HashMap<AppKey, HashMap<String, ArrayList<MingjiStore.Call>>>()
        for ((call, category) in calls) {
            val key = keyOf(call)
            if (key.pkg == null) continue
            byKind.getOrPut(key) { HashMap() }.getOrPut(category) { ArrayList() } += call
        }
        for ((key, kinds) in byKind) {
            val perKind = HashMap<String, Slots>(kinds.size)
            for ((category, list) in kinds) {
                list.sortBy { it.t }
                val starts = LongArray(list.size)
                val ends = LongArray(list.size)
                var furthest = Long.MIN_VALUE
                list.forEachIndexed { i, call ->
                    if (call.end > furthest) furthest = call.end
                    starts[i] = call.t
                    ends[i] = furthest
                }
                perKind[category] = Slots(starts, ends)
            }
            slots[key] = perKind
        }
    }

    /** Some call of [category] of [key] runs from around [accessStart] to around [accessEnd]. */
    fun any(key: AppKey, category: String, accessStart: Long, accessEnd: Long): Boolean {
        val slots = slots[key]?.get(category) ?: return false
        var low = 0
        var high = slots.starts.size - 1
        var at = -1
        val lastStart = accessEnd + slack
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (slots.starts[mid] <= lastStart) {
                at = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return at >= 0 && slots.ends[at] >= accessStart - slack
    }
}