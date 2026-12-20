// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import org.junit.Assert.assertEquals
import org.junit.Test

/** Refreshing tracked network state from the system when the app returns or exclusions change. */
class DomainTrackedNetworksTest {

    private fun tracked(vararg entries: Pair<String, Pair<String?, String?>>) =
        mutableMapOf<String, Pair<String?, String?>>(*entries)

    @Test fun freshCapabilitiesAndLinkPropertiesReplaceTheTrackedEntry() {
        val networks = tracked("wifi" to ("old-caps" to "old-link"))
        refreshTracked(networks) { "new-caps" to "new-link" }
        assertEquals("new-caps" to "new-link", networks["wifi"])
    }

    @Test fun aNetworkWithNoFreshCapabilitiesIsDropped() {
        val networks = tracked("wifi" to ("caps" to "link"))
        refreshTracked(networks) { null to "link" }
        assertEquals(emptyMap<String, Pair<String?, String?>>(), networks)
    }

    @Test fun aNetworkWithNoFreshLinkPropertiesIsDropped() {
        val networks = tracked("wifi" to ("caps" to "link"))
        refreshTracked(networks) { "caps" to null }
        assertEquals(emptyMap<String, Pair<String?, String?>>(), networks)
    }

    @Test fun aNetworkTheSystemNoLongerReportsIsDropped() {
        val networks = tracked("wifi" to ("caps" to "link"))
        refreshTracked(networks) { null }
        assertEquals(emptyMap<String, Pair<String?, String?>>(), networks)
    }

    @Test fun eachTrackedNetworkIsRefreshedIndependently() {
        val networks = tracked(
            "wifi" to ("wifi-caps" to "wifi-link"),
            "mobile" to ("mobile-caps" to "mobile-link")
        )
        refreshTracked(networks) { name ->
            when (name) {
                "wifi" -> "wifi-caps-2" to "wifi-link-2"
                else -> null
            }
        }
        assertEquals(mapOf("wifi" to ("wifi-caps-2" to "wifi-link-2")), networks)
    }

    @Test fun networksTheServiceDoesNotTrackAreNotAdded() {
        val networks = tracked("wifi" to ("caps" to "link"))
        var reads = 0
        refreshTracked(networks) { reads++; "fresh" to "fresh" }
        assertEquals(1, reads)
        assertEquals(setOf("wifi"), networks.keys)
    }
}