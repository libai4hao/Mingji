// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A connection is named by the lookup of its address that came before it, when no other name ties. */
class DomainNamesTest {
    private fun lookup(end: Long, domain: String = DOMAIN, answer: String = ADDRESS, rcode: Int = 0) =
        MingjiStore.Lookup(end - 10, end, UID, domain, 1, listOf(answer), rcode, 1)

    @Test fun anAddressIsNamedByTheLookupBeforeTheConnection() {
        assertEquals(DOMAIN, DomainNames(listOf(lookup(1_000))).domainOf(UID, ADDRESS, 2_000))
    }

    @Test fun anotherAppsLookupDoesNotNameIt() {
        assertNull(DomainNames(listOf(lookup(1_000))).domainOf(UID + 1, ADDRESS, 2_000))
    }

    @Test fun aLookupAfterTheConnectionDoesNotNameIt() {
        assertNull(DomainNames(listOf(lookup(1_000))).domainOf(UID, ADDRESS, 500))
    }

    @Test fun aLookupLongBeforeTheConnectionExpires() {
        assertNull(DomainNames(listOf(lookup(1_000))).domainOf(UID, ADDRESS, 1_000 + DomainNames.LOOKBACK_MS + 1))
    }

    @Test fun twoNamesForOneAddressAtOnceNameNeither() {
        val names = DomainNames(listOf(lookup(1_000, "a.example"), lookup(1_000, "b.example")))
        assertNull(names.domainOf(UID, ADDRESS, 2_000))
    }

    @Test fun theSameNameTwiceStillNamesIt() {
        val names = DomainNames(listOf(lookup(1_000), lookup(1_000)))
        assertEquals(DOMAIN, names.domainOf(UID, ADDRESS, 2_000))
    }

    @Test fun aNameIsNotAnAddress() {
        assertNull(DomainNames.canonical(DOMAIN))
        assertEquals(ADDRESS, DomainNames.canonical(ADDRESS))
    }

    @Test fun oneSpellingPerAddress() {
        assertEquals(DomainNames.canonical("2001:db8::1"), DomainNames.canonical("2001:db8:0:0:0:0:0:1"))
    }

    private companion object {
        const val UID = 10_123
        const val DOMAIN = "example.com"
        const val ADDRESS = "93.184.216.34"
    }
}
