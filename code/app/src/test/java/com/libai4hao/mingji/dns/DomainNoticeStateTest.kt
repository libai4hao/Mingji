// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import com.libai4hao.mingji.R
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which state the domain-recording notification reports, and its text resources. */
class DomainNoticeStateTest {

    @Test fun runningWhenNeitherPausedNorWaiting() {
        assertEquals(DomainNoticeState.RUNNING, domainNoticeState(privateDnsPaused = false, waitingForNetwork = false))
        assertEquals(R.string.notification_domains, DomainNotice.titleRes(DomainNoticeState.RUNNING))
        assertEquals(R.string.notification_domains_text, DomainNotice.messageRes(DomainNoticeState.RUNNING))
    }

    @Test fun privateDnsPausedWhenAndroidRequiresEncryption() {
        assertEquals(DomainNoticeState.PRIVATE_DNS_PAUSED,
            domainNoticeState(privateDnsPaused = true, waitingForNetwork = false))
        assertEquals(R.string.notification_domains_paused, DomainNotice.titleRes(DomainNoticeState.PRIVATE_DNS_PAUSED))
        assertEquals(R.string.notification_domains_private_dns_paused,
            DomainNotice.messageRes(DomainNoticeState.PRIVATE_DNS_PAUSED))
    }

    @Test fun waitingForNetworkWhenNoNetworkHasDnsServers() {
        assertEquals(DomainNoticeState.WAITING_NETWORK,
            domainNoticeState(privateDnsPaused = false, waitingForNetwork = true))
        assertEquals(R.string.notification_domains_paused, DomainNotice.titleRes(DomainNoticeState.WAITING_NETWORK))
        assertEquals(R.string.notification_domains_waiting_network,
            DomainNotice.messageRes(DomainNoticeState.WAITING_NETWORK))
    }

    @Test fun privateDnsPauseTakesPriorityOverWaiting() {
        // A protected network is still selected, so the pause reason is the encryption policy.
        assertEquals(DomainNoticeState.PRIVATE_DNS_PAUSED,
            domainNoticeState(privateDnsPaused = true, waitingForNetwork = true))
    }

    @Test fun coldStartWithStrictPrivateDnsUsesPausedTitle() {
        val strict = DomainUpstream.Candidate("wifi", validated = true, wifi = true, dnsServers = emptyList(),
            privateDnsActive = false, privateDnsServerName = "dns.alidns.com")
        val state = domainNoticeStateFor(strict)
        assertEquals(DomainNoticeState.PRIVATE_DNS_PAUSED, state)
        assertEquals(R.string.notification_domains_paused, DomainNotice.titleRes(state))
        assertEquals(R.string.notification_domains_private_dns_paused, DomainNotice.messageRes(state))
    }

    @Test fun coldStartWithActiveOpportunisticPrivateDnsUsesPausedTitle() {
        val active = DomainUpstream.Candidate("wifi", validated = true, wifi = true, dnsServers = emptyList(),
            privateDnsActive = true, privateDnsServerName = null)
        val state = domainNoticeStateFor(active)
        assertEquals(DomainNoticeState.PRIVATE_DNS_PAUSED, state)
        assertEquals(R.string.notification_domains_paused, DomainNotice.titleRes(state))
    }

    @Test fun coldStartWithoutNetworkUsesPausedTitleWhileWaiting() {
        val state = domainNoticeStateFor(null)
        assertEquals(DomainNoticeState.WAITING_NETWORK, state)
        assertEquals(R.string.notification_domains_paused, DomainNotice.titleRes(state))
    }

    @Test fun coldStartOnPlainNetworkUsesRunningTitle() {
        val plain = DomainUpstream.Candidate("wifi", validated = true, wifi = true, dnsServers = emptyList(),
            privateDnsActive = false, privateDnsServerName = null)
        val state = domainNoticeStateFor(plain)
        assertEquals(DomainNoticeState.RUNNING, state)
        assertEquals(R.string.notification_domains, DomainNotice.titleRes(state))
    }
}