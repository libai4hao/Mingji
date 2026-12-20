// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which network domain recording uses, and whether Android's Private DNS policy permits cleartext
 * forwarding: the network Android reports as its default decides when it is known; without it the
 * networks must agree about Private DNS before a preference is guessed.
 */
class DomainUpstreamTest {
    private val wifiDns = address("192.168.1.1")
    private val mobileDns = address("10.0.0.1")

    @Test fun theNetworkAndroidUsesByDefaultIsChosenOverAValidatedWifi() {
        val mobile = candidate("mobile", validated = true, wifi = false, mobileDns, isDefault = true)
        val wifi = candidate("wifi", validated = true, wifi = true, wifiDns)
        assertEquals("mobile", forward(DomainUpstream.decide(listOf(wifi, mobile))))
        assertEquals(listOf(mobileDns), servers(DomainUpstream.decide(listOf(wifi, mobile))))
    }

    @Test fun aValidatedWifiWinsOverAValidatedMobileNetworkWhenTheDefaultIsNotTracked() {
        val mobile = candidate("mobile", validated = true, wifi = false, mobileDns)
        val wifi = candidate("wifi", validated = true, wifi = true, wifiDns)
        assertEquals("wifi", forward(DomainUpstream.decide(listOf(mobile, wifi))))
    }

    @Test fun aValidatedNetworkWinsOverAnUnvalidatedOne() {
        val wifi = candidate("wifi", validated = false, wifi = true, wifiDns)
        val mobile = candidate("mobile", validated = true, wifi = false, mobileDns)
        assertEquals("mobile", forward(DomainUpstream.decide(listOf(wifi, mobile))))
    }

    @Test fun anUnvalidatedWifiIsStillUsedRatherThanNothing() {
        val wifi = candidate("wifi", validated = false, wifi = true, wifiDns)
        assertEquals("wifi", forward(DomainUpstream.decide(listOf(wifi))))
    }

    @Test fun aNetworkWithoutDnsServersIsPassedOver() {
        val empty = candidate("empty", validated = true, wifi = true)
        val mobile = candidate("mobile", validated = false, wifi = false, mobileDns)
        assertEquals("mobile", forward(DomainUpstream.decide(listOf(empty, mobile))))
    }

    @Test fun equallyGoodNetworksKeepTheOrderTheSystemReported() {
        val first = candidate("first", validated = true, wifi = true, wifiDns)
        val second = candidate("second", validated = true, wifi = true, mobileDns)
        assertEquals("first", forward(DomainUpstream.decide(listOf(first, second))))
        assertEquals("second", forward(DomainUpstream.decide(listOf(second, first))))
    }

    @Test fun noCandidateWithDnsServersMeansWaiting() {
        assertEquals(DomainUpstream.Decision.Waiting, DomainUpstream.decide(emptyList<DomainUpstream.Candidate<String>>()))
        assertEquals(DomainUpstream.Decision.Waiting, DomainUpstream.decide(listOf(candidate("empty", validated = true, wifi = true))))
    }

    @Test fun theDefaultNetworkWithoutDnsServersWaitsInsteadOfUsingAnotherNetwork() {
        val emptyDefault = candidate("mobile", validated = true, wifi = false, isDefault = true)
        val wifi = candidate("wifi", validated = true, wifi = true, wifiDns)
        assertEquals(DomainUpstream.Decision.Waiting, DomainUpstream.decide(listOf(wifi, emptyDefault)))
    }

    @Test fun aDefaultNetworkThatRequiresPrivateDnsPausesInsteadOfFallingBack() {
        val wifi = candidate("wifi", validated = true, wifi = true, wifiDns, privateDnsActive = true, isDefault = true)
        val mobile = candidate("mobile", validated = true, wifi = false, mobileDns)
        val decision = DomainUpstream.decide(listOf(mobile, wifi))
        assertTrue(decision is DomainUpstream.Decision.Paused)
        assertEquals("wifi", (decision as DomainUpstream.Decision.Paused).candidate.network)
        assertTrue(decision.candidate.requiresEncryptedDns)
    }

    @Test fun thePlaintextDefaultMobileIsUsedEvenWhenWifiRequiresPrivateDns() {
        // Wi-Fi is encrypted, mobile is plaintext, and Android itself uses mobile for new
        // connections (and so for name resolution): following mobile matches the system's policy.
        val wifi = candidate("wifi", validated = true, wifi = true, wifiDns, privateDnsActive = true)
        val mobile = candidate("mobile", validated = true, wifi = false, mobileDns, isDefault = true)
        assertEquals("mobile", forward(DomainUpstream.decide(listOf(wifi, mobile))))
    }

    @Test fun thePlaintextDefaultWifiIsUsedWhenMobileRequiresPrivateDns() {
        val wifi = candidate("wifi", validated = true, wifi = true, wifiDns, isDefault = true)
        val mobile = candidate("mobile", validated = true, wifi = false, mobileDns, privateDnsActive = true)
        assertEquals("wifi", forward(DomainUpstream.decide(listOf(wifi, mobile))))
    }

    @Test fun switchingTheSystemDefaultSwitchesTheDecision() {
        val wifiEncrypted = candidate("wifi", validated = true, wifi = true, wifiDns, privateDnsActive = true)
        val mobilePlain = candidate("mobile", validated = true, wifi = false, mobileDns)
        // Default is Wi-Fi (protected): pause.
        val paused = DomainUpstream.decide(listOf(wifiEncrypted.copy(isDefault = true), mobilePlain))
        assertTrue(paused is DomainUpstream.Decision.Paused)
        // Default moves to mobile (plaintext): forward through mobile.
        assertEquals("mobile", forward(DomainUpstream.decide(listOf(wifiEncrypted, mobilePlain.copy(isDefault = true)))))
        // Neither is known as the default: conflicting policies pause recording.
        assertEquals(DomainUpstream.Decision.Undecided, DomainUpstream.decide(listOf(wifiEncrypted, mobilePlain)))
    }

    @Test fun conflictingPrivateDnsStatesWithoutAKnownDefaultPauseRecording() {
        val wifi = candidate("wifi", validated = true, wifi = true, wifiDns, privateDnsServerName = "dns.example")
        val mobile = candidate("mobile", validated = false, wifi = false, mobileDns)
        assertEquals(DomainUpstream.Decision.Undecided, DomainUpstream.decide(listOf(wifi, mobile)))
    }

    @Test fun agreeingPrivateDnsStatesWithoutAKnownDefaultStillPickAPreferredNetwork() {
        val plainWifi = candidate("wifi", validated = true, wifi = true, wifiDns)
        val plainMobile = candidate("mobile", validated = false, wifi = false, mobileDns)
        assertEquals("wifi", forward(DomainUpstream.decide(listOf(plainMobile, plainWifi))))
        val protectedWifi = candidate("wifi", validated = true, wifi = true, wifiDns, privateDnsActive = true)
        val protectedMobile = candidate("mobile", validated = false, wifi = false, mobileDns, privateDnsActive = true)
        val decision = DomainUpstream.decide(listOf(protectedMobile, protectedWifi))
        assertTrue(decision is DomainUpstream.Decision.Paused)
        assertEquals("wifi", (decision as DomainUpstream.Decision.Paused).candidate.network)
    }

    @Test fun opportunisticPrivateDnsActiveRequiresEncryptedForwarding() {
        val active = candidate("wifi", validated = true, wifi = true, wifiDns, privateDnsActive = true)
        val decision = DomainUpstream.decide(listOf(active))
        assertTrue(decision is DomainUpstream.Decision.Paused)
        assertTrue((decision as DomainUpstream.Decision.Paused).candidate.requiresEncryptedDns)
    }

    @Test fun strictPrivateDnsRequiresEncryptionEvenWhenNotCurrentlyActive() {
        val strict = candidate("wifi", validated = true, wifi = true, wifiDns, privateDnsServerName = "dns.example")
        assertTrue(DomainUpstream.decide(listOf(strict)) is DomainUpstream.Decision.Paused)
    }

    @Test fun opportunisticPrivateDnsThatIsNotActiveMayUseSystemFallbackDns() {
        val inactive = candidate("wifi", validated = true, wifi = true, wifiDns, privateDnsActive = false)
        assertEquals("wifi", forward(DomainUpstream.decide(listOf(inactive))))
    }

    @Test fun changingNetworkChangesTheEncryptionDecisionWithIt() {
        val plainWifi = candidate("wifi", validated = true, wifi = true, wifiDns, isDefault = true)
        val privateWifi = candidate("wifi", validated = true, wifi = true, wifiDns, privateDnsActive = true, isDefault = true)
        assertEquals("wifi", forward(DomainUpstream.decide(listOf(plainWifi))))
        assertTrue(DomainUpstream.decide(listOf(privateWifi)) is DomainUpstream.Decision.Paused)
        assertEquals("wifi", forward(DomainUpstream.decide(listOf(plainWifi))))
    }

    private fun forward(decision: DomainUpstream.Decision<String>): String? =
        (decision as? DomainUpstream.Decision.Forward)?.candidate?.network

    private fun servers(decision: DomainUpstream.Decision<String>): List<InetAddress> =
        (decision as DomainUpstream.Decision.Forward).servers

    private fun candidate(
        network: String,
        validated: Boolean,
        wifi: Boolean,
        vararg servers: InetAddress,
        privateDnsActive: Boolean = false,
        privateDnsServerName: String? = null,
        isDefault: Boolean = false
    ) = DomainUpstream.Candidate(network, validated, wifi, servers.toList(), privateDnsActive, privateDnsServerName, isDefault)

    private fun address(host: String): InetAddress = InetAddress.getByName(host)
}