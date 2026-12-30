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

    @Test fun feedingLookupsOneAtATimeBuildsTheSameIndex() {
        val lookups = listOf(
            lookup(2_000, "late.example"),                 // out of answer-time order
            lookup(1_000, DOMAIN, rcode = 2),              // failed: names nothing
            lookup(1_500, "orphan.example").copy(uid = -1), // no app: names nothing
            lookup(900, "early.example"),
            lookup(900, "early.example")
        )
        val listed = DomainNames(lookups)
        val streamed = DomainNames.Collector().also { collector -> lookups.forEach(collector::add) }.build()
        for (connectedAt in listOf(800L, 1_200L, 1_800L, 2_100L, 3_000L)) {
            assertEquals("at $connectedAt", listed.domainOf(UID, ADDRESS, connectedAt), streamed.domainOf(UID, ADDRESS, connectedAt))
        }
        assertEquals("early.example", streamed.domainOf(UID, ADDRESS, 1_200))
        assertEquals("late.example", streamed.domainOf(UID, ADDRESS, 2_100))
    }

    @Test fun aBuiltIndexIsASnapshotThatLaterLookupsDoNotChange() {
        val collector = DomainNames.Collector()
        collector.add(lookup(1_000, "early.example"))
        val built = collector.build()
        collector.add(lookup(1_500, "late.example"))
        val rebuilt = collector.build()
        // Extending the collector (as the report's incremental DNS cache does) leaves the index it
        // already handed out as it was.
        assertEquals("early.example", built.domainOf(UID, ADDRESS, 2_000))
        assertEquals("late.example", rebuilt.domainOf(UID, ADDRESS, 2_000))
    }

    private companion object {
        const val UID = 10_123
        const val DOMAIN = "example.com"
        const val ADDRESS = "93.184.216.34"
    }
}
