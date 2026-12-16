// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which network's DNS servers domain recording uses, including while the phone changes networks. */
class DomainUpstreamTest {
    private val wifiDns = address("192.168.1.1")
    private val mobileDns = address("10.0.0.1")

    @Test fun aValidatedWifiWinsOverAValidatedMobileNetwork() {
        val mobile = candidate("mobile", validated = true, wifi = false, mobileDns)
        val wifi = candidate("wifi", validated = true, wifi = true, wifiDns)
        assertEquals("wifi", DomainUpstream.pick(listOf(mobile, wifi))?.network)
    }

    @Test fun aValidatedNetworkWinsOverAnUnvalidatedOne() {
        val wifi = candidate("wifi", validated = false, wifi = true, wifiDns)
        val mobile = candidate("mobile", validated = true, wifi = false, mobileDns)
        assertEquals("mobile", DomainUpstream.pick(listOf(wifi, mobile))?.network)
    }

    @Test fun anUnvalidatedWifiIsStillUsedRatherThanNothing() {
        val wifi = candidate("wifi", validated = false, wifi = true, wifiDns)
        assertEquals("wifi", DomainUpstream.pick(listOf(wifi))?.network)
    }

    @Test fun aNetworkWithoutDnsServersIsPassedOver() {
        val empty = candidate("empty", validated = true, wifi = true)
        val mobile = candidate("mobile", validated = false, wifi = false, mobileDns)
        assertEquals("mobile", DomainUpstream.pick(listOf(empty, mobile))?.network)
    }

    @Test fun equallyGoodNetworksKeepTheOrderTheSystemReported() {
        val first = candidate("first", validated = true, wifi = true, wifiDns)
        val second = candidate("second", validated = true, wifi = true, mobileDns)
        assertEquals("first", DomainUpstream.pick(listOf(first, second))?.network)
        assertEquals("second", DomainUpstream.pick(listOf(second, first))?.network)
    }

    @Test fun noCandidateWithDnsServersMeansNoChoice() {
        assertNull(DomainUpstream.pick(emptyList<DomainUpstream.Candidate<String>>()))
        assertNull(DomainUpstream.pick(listOf(candidate("empty", validated = true, wifi = true))))
    }

    @Test fun aPrivateDnsProviderTravelsWithTheChosenNetwork() {
        val strict = DomainUpstream.Candidate("wifi", validated = true, wifi = true, listOf(wifiDns), privateDns = true)
        val chosen = DomainUpstream.pick(listOf(strict))
        assertEquals("wifi", chosen?.network)
        assertTrue(chosen!!.privateDns)
    }

    private fun candidate(network: String, validated: Boolean, wifi: Boolean, vararg servers: InetAddress) =
        DomainUpstream.Candidate(network, validated, wifi, servers.toList(), privateDns = false)

    private fun address(host: String): InetAddress = InetAddress.getByName(host)
}
