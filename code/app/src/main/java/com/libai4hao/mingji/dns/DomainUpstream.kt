// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import java.net.InetAddress

/**
 * Which network's DNS servers a recorded query goes to when the phone is on several, and moves
 * between them: a validated Wi-Fi first, then any validated network, then any at all. Ties keep the
 * order the system reported the networks in, so a switch between two equally good ones does not
 * bounce the choice around.
 */
internal object DomainUpstream {

    /** A network the recorder may send queries through, and what the system says of it. */
    class Candidate<T>(
        val network: T,
        val validated: Boolean,
        val wifi: Boolean,
        val dnsServers: List<InetAddress>,
        val privateDns: Boolean
    )

    fun <T> pick(candidates: List<Candidate<T>>): Candidate<T>? =
        candidates.filter { it.dnsServers.isNotEmpty() }
            .minWithOrNull(compareByDescending<Candidate<T>> { it.validated }.thenByDescending { it.wifi })
}
