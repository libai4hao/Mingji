// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import java.net.InetAddress

/** Matches network destinations to prior DNS observations made by the same UID. */
class DomainNames private constructor(
    private val byAddress: Map<Key, List<MingjiStore.Lookup>>
) {
    internal data class Key(val uid: Int, val address: String)

    constructor(lookups: List<MingjiStore.Lookup>) : this(Collector().also { c -> lookups.forEach(c::add) }.index())

    /**
     * Feeds lookups one at a time, in the order they were recorded (by query time), so a long
     * window's lookups are never all held as rows: only the positive answers that can name an
     * address are kept, per address. Each address's lookups are ordered by answer time, stably, by
     * [index]: [domainOf] searches them by that time, and equal times keep the order they arrived
     * in, just as sorting the list did.
     */
    internal class Collector {
        private val buckets = HashMap<Key, MutableList<MingjiStore.Lookup>>()

        fun add(lookup: MingjiStore.Lookup) {
            if (lookup.uid < 0 || lookup.rcode != 0) return
            for (answer in lookup.answers) canonical(answer)?.let { address ->
                buckets.getOrPut(Key(lookup.uid, address)) { ArrayList() } += lookup
            }
        }

        /**
         * The index built from what was added, as a snapshot: the map and its lists are copies, so
         * adding more lookups to this collector later never changes a [DomainNames] already built.
         */
        fun index(): Map<Key, List<MingjiStore.Lookup>> {
            for (list in buckets.values) list.sortBy { it.end }
            return buckets.mapValues { it.value.toList() }
        }

        fun build(): DomainNames = DomainNames(index())
    }

    fun domainOf(uid: Int, addr: String, connectedAt: Long): String? {
        if (uid < 0 || byAddress.isEmpty()) return null
        val address = canonical(addr) ?: return null
        val matches = byAddress[Key(uid, address)] ?: return null
        var low = 0
        var high = matches.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (matches[middle].end <= connectedAt) low = middle + 1 else high = middle
        }
        val latest = matches.getOrNull(low - 1) ?: return null
        if (connectedAt - latest.end > LOOKBACK_MS) return null
        // Several answers at the same observed time give no way to decide between their names.
        val tied = matches.subList(0, low - 1).asReversed().takeWhile { it.end == latest.end }
        return latest.domain.takeIf { tied.all { it.domain == latest.domain } }
    }

    companion object {
        /**
         * One spelling per address, so the probe's compressed IPv6 and Java's full form compare
         * equal. Only literal addresses are parsed; nothing is looked up.
         */
        fun canonical(addr: String): String? {
            val literal = if (':' in addr) addr.all { it in "0123456789abcdefABCDEF:." }
                else addr.count { it == '.' } == 3 && addr.split('.').all { part ->
                    part.isNotEmpty() && part.all { it in '0'..'9' } && part.toIntOrNull() in 0..255
                }
            if (!literal) return null
            return runCatching { InetAddress.getByName(addr).hostAddress }.getOrNull()
        }

        /** Lookups this far before a window still name addresses inside it: answers are cached a while. */
        const val LOOKBACK_MS = 6 * 60 * 60 * 1000L
    }
}

/** A domain an app looked up over a window: how often, when last, and whether any lookup found it. */
data class DomainSummary(val domain: String, val lookups: Int, val last: Long, val found: Boolean)
