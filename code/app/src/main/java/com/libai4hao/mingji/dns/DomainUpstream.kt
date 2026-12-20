// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import java.net.InetAddress

/**
 * Which network's DNS servers domain recording goes to when the phone is on several, and moves
 * between them. The network Android actually uses for new connections ([Candidate.isDefault]) is
 * preferred and decides the DNS privacy policy; only when the system's default is not among the
 * tracked networks is a preference guessed from validation and transport, and then only if all
 * usable networks agree about Private DNS. A protected preferred network must pause recording
 * rather than silently falling back to a less-protected network.
 */
internal object DomainUpstream {

    /** A network and the DNS privacy state reported by Android for that same network. */
    data class Candidate<T>(
        val network: T,
        val validated: Boolean,
        val wifi: Boolean,
        val dnsServers: List<InetAddress>,
        /** True when Android reports that Private DNS is currently active (including opportunistic mode). */
        val privateDnsActive: Boolean,
        /** Non-null when the user configured a strict Private DNS provider. */
        val privateDnsServerName: String?,
        /** True for the network Android reports as its default (the one new connections use). */
        val isDefault: Boolean = false
    ) {
        /** A custom resolver may use cleartext DNS only when neither condition requires encryption. */
        val requiresEncryptedDns: Boolean
            get() = privateDnsActive || privateDnsServerName != null
    }

    /** What domain recording should do with the DNS upstream, given the tracked networks. */
    sealed interface Decision<out T> {
        /** Forward cleartext DNS through the servers of [candidate]. */
        data class Forward<T>(val candidate: Candidate<T>, val servers: List<InetAddress>) : Decision<T>
        /** The network Android prefers requires encrypted DNS: pause recording. */
        data class Paused<T>(val candidate: Candidate<T>) : Decision<T>
        /** The network Android prefers is known but has no DNS servers, or no network has any: wait. */
        data object Waiting : Decision<Nothing>
        /**
         * The tracked networks disagree about Private DNS and the network Android actually uses
         * cannot be told from them: pause rather than pick one that may allow cleartext DNS.
         */
        data object Undecided : Decision<Nothing>
    }

    fun <T> decide(candidates: List<Candidate<T>>): Decision<T> {
        val systemDefault = candidates.firstOrNull { it.isDefault }
        if (systemDefault != null) {
            // Android's own default network decides: its Private DNS policy is the one the system
            // applies to name resolution. Another network's servers are not used in its place.
            if (systemDefault.dnsServers.isEmpty()) return Decision.Waiting
            return if (systemDefault.requiresEncryptedDns) Decision.Paused(systemDefault)
            else Decision.Forward(systemDefault, systemDefault.dnsServers)
        }
        val usable = candidates.filter { it.dnsServers.isNotEmpty() }
        if (usable.isEmpty()) return Decision.Waiting
        // Without the system's default, a disagreement about Private DNS cannot be settled.
        if (usable.map { it.requiresEncryptedDns }.distinct().size > 1) return Decision.Undecided
        val best = usable.minWithOrNull(compareByDescending<Candidate<T>> { it.validated }.thenByDescending { it.wifi })!!
        return if (best.requiresEncryptedDns) Decision.Paused(best) else Decision.Forward(best, best.dnsServers)
    }
}
