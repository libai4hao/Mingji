// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import java.net.InetAddress

/**
 * Which network's DNS servers domain recording goes to when the phone is on several, and moves
 * between them. Network preference is resolved before the DNS privacy policy: a protected preferred
 * network must pause recording rather than silently falling back to a less-protected network.
 */
internal object DomainUpstream {

    /** A network and the DNS privacy state reported by Android for that same network. */
    class Candidate<T>(
        val network: T,
        val validated: Boolean,
        val wifi: Boolean,
        val dnsServers: List<InetAddress>,
        /** True when Android reports that Private DNS is currently active (including opportunistic mode). */
        val privateDnsActive: Boolean,
        /** Non-null when the user configured a strict Private DNS provider. */
        val privateDnsServerName: String?
    ) {
        /** A custom resolver may use cleartext DNS only when neither condition requires encryption. */
        val requiresEncryptedDns: Boolean
            get() = privateDnsActive || privateDnsServerName != null
    }

    fun <T> pick(candidates: List<Candidate<T>>): Candidate<T>? =
        candidates.filter { it.dnsServers.isNotEmpty() }
            .minWithOrNull(compareByDescending<Candidate<T>> { it.validated }.thenByDescending { it.wifi })
}
