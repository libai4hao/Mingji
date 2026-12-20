// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import com.libai4hao.mingji.R
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which state the domain-recording notification reports, and its text resources. */
class DomainNoticeStateTest {

    @Test fun aFailedNotificationUpdateIsNotRememberedAsShown() {
        val running = DomainNotice.messageRes(DomainNoticeState.RUNNING)
        val paused = DomainNotice.messageRes(DomainNoticeState.PRIVATE_DNS_PAUSED)
        // A failed post leaves the remembered message alone, so the next update posts again.
        assertEquals(running, rememberedNoticeMessage(running, paused, posted = false))
        assertEquals(paused, rememberedNoticeMessage(running, paused, posted = true))
    }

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
        val strict = candidate("wifi", privateDnsServerName = "dns.alidns.com", isDefault = true)
        val state = domainNoticeStateFor(DomainUpstream.decide(listOf(strict)))
        assertEquals(DomainNoticeState.PRIVATE_DNS_PAUSED, state)
        assertEquals(R.string.notification_domains_paused, DomainNotice.titleRes(state))
        assertEquals(R.string.notification_domains_private_dns_paused, DomainNotice.messageRes(state))
    }

    @Test fun coldStartWithActiveOpportunisticPrivateDnsUsesPausedTitle() {
        val active = candidate("wifi", privateDnsActive = true, isDefault = true)
        val state = domainNoticeStateFor(DomainUpstream.decide(listOf(active)))
        assertEquals(DomainNoticeState.PRIVATE_DNS_PAUSED, state)
        assertEquals(R.string.notification_domains_paused, DomainNotice.titleRes(state))
    }

    @Test fun coldStartWithConflictingNetworksAndNoKnownDefaultUsesPausedTitle() {
        val wifi = candidate("wifi", privateDnsActive = true)
        val mobile = candidate("mobile")
        val state = domainNoticeStateFor(DomainUpstream.decide(listOf(wifi, mobile)))
        assertEquals(DomainNoticeState.PRIVATE_DNS_PAUSED, state)
        assertEquals(R.string.notification_domains_paused, DomainNotice.titleRes(state))
    }

    @Test fun coldStartWithoutNetworkUsesPausedTitleWhileWaiting() {
        val state = domainNoticeStateFor(DomainUpstream.decide(emptyList<DomainUpstream.Candidate<String>>()))
        assertEquals(DomainNoticeState.WAITING_NETWORK, state)
        assertEquals(R.string.notification_domains_paused, DomainNotice.titleRes(state))
    }

    @Test fun coldStartOnPlainNetworkUsesRunningTitle() {
        val plain = candidate("wifi", isDefault = true)
        val state = domainNoticeStateFor(DomainUpstream.decide(listOf(plain)))
        assertEquals(DomainNoticeState.RUNNING, state)
        assertEquals(R.string.notification_domains, DomainNotice.titleRes(state))
    }

    private val dns: List<InetAddress> = listOf(InetAddress.getByName("192.168.1.1"))

    private fun candidate(
        network: String,
        privateDnsActive: Boolean = false,
        privateDnsServerName: String? = null,
        isDefault: Boolean = false
    ) = DomainUpstream.Candidate(
        network, validated = true, wifi = network == "wifi", dnsServers = dns,
        privateDnsActive = privateDnsActive, privateDnsServerName = privateDnsServerName, isDefault = isDefault
    )
}