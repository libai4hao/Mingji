// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** A discovered service is only probed on this phone's own addresses, loopback always first. */
class LocalAdbCandidatesTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val wifi = InetAddress.getByName("192.168.18.240")
    private val elsewhere = InetAddress.getByName("203.0.113.9")

    @Test fun aWifiAddressOfThisPhoneIsKeptAfterLoopback() {
        assertEquals(listOf(loopback, wifi), localAdbCandidates(listOf(wifi), listOf(wifi), loopbackOnly = false))
    }

    @Test fun anAddressOfAnotherHostIsDropped() {
        assertTrue(localAdbCandidates(listOf(elsewhere), listOf(wifi), loopbackOnly = false).isEmpty())
    }

    @Test fun loopbackAloneIsEnoughWhenNothingElseMatches() {
        assertEquals(listOf(loopback), localAdbCandidates(listOf(loopback), listOf(wifi), loopbackOnly = false))
    }

    @Test fun loopbackOnlyKeepsJustLoopback() {
        assertEquals(listOf(loopback), localAdbCandidates(listOf(wifi), listOf(wifi), loopbackOnly = true))
    }

    @Test fun aServiceWithoutAddressesYieldsNothing() {
        assertTrue(localAdbCandidates(emptyList(), listOf(wifi), loopbackOnly = false).isEmpty())
    }

    @Test fun thePhoneWithoutWifiStillHasItsLoopback() {
        assertEquals(listOf(loopback), localAdbCandidates(listOf(loopback), emptyList(), loopbackOnly = false))
    }
}
