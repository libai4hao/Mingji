// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** How the three answers the monitor gives read as one state per restriction. */
class RestrictionsTest {
    private fun ops(vararg rows: JSONObject?, lock: String = "") =
        JSONObject().put("lock", lock).put("ops", JSONArray(rows.toList()))

    private fun row(op: String, allowed: Boolean?, lock: String = "") =
        JSONObject().put("op", op).put("allowed", allowed).put("lock", lock)

    private fun network(allowed: Boolean, owned: Boolean, lock: String = "") =
        JSONObject().put("allowed", allowed).put("owned", owned).put("lock", lock)

    private fun background(bucket: Int?, owned: Boolean, lock: String = "") =
        JSONObject().put("bucket", bucket).put("bucketOwned", owned).put("lock", lock)

    @Test
    fun anOpThisAppMayLimitReadsAsAvailable() {
        val items = Restrictions.of(ops(row("WAKE_LOCK", true)), network(true, false), background(30, false))
        assertEquals(RestrictionState.AVAILABLE, items[Restriction.WAKE]?.state)
        assertEquals(true, items[Restriction.WAKE]?.canLimit)
    }

    @Test
    fun anOpThisAppTurnedOffReadsAsRestrictedAndCanBePutBack() {
        val items = Restrictions.of(ops(row("POST_NOTIFICATION", false)), network(true, false), background(30, false))
        assertEquals(RestrictionState.RESTRICTED, items[Restriction.NOTIFICATION]?.state)
        assertEquals(true, items[Restriction.NOTIFICATION]?.canUndo)
    }

    @Test
    fun anOpDecidedElsewhereReadsAsLocked() {
        val items = Restrictions.of(ops(row("SYSTEM_ALERT_WINDOW", false, lock = "external")),
            network(true, false), background(30, false))
        assertEquals(RestrictionState.LOCKED, items[Restriction.OVERLAY]?.state)
        assertEquals(false, items[Restriction.OVERLAY]?.canUndo)
    }

    @Test
    fun anOpThePhoneLetsUsReadButNotChangeReadsAsUnpermitted() {
        val items = Restrictions.of(ops(row("POST_NOTIFICATION", true)).put("writable", false),
            network(true, false), background(30, false))
        assertEquals(RestrictionState.UNPERMITTED, items[Restriction.NOTIFICATION]?.state)
        assertEquals(false, items[Restriction.NOTIFICATION]?.canLimit)
    }

    @Test
    fun anOpThePhoneDoesNotAnswerReadsAsUnsupported() {
        val items = Restrictions.of(ops(row("WAKE_LOCK", true)), network(true, false), background(30, false))
        assertEquals(RestrictionState.UNSUPPORTED, items[Restriction.NOTIFICATION]?.state)
    }

    @Test
    fun anOpsAnswerThatDidNotArriveLeavesTheThreeUnknown() {
        val items = Restrictions.of(ops(row("WAKE_LOCK", true), lock = "monitor"), network(true, false), background(30, false))
        assertEquals(RestrictionState.UNKNOWN, items[Restriction.WAKE]?.state)
        assertEquals(RestrictionState.UNKNOWN, items[Restriction.NOTIFICATION]?.state)
    }

    @Test
    fun aNetworkLimitSetHereCanBePutBackAndOneSetElsewhereCannot() {
        val mine = Restrictions.of(ops(), network(false, true), background(30, false))
        assertEquals(RestrictionState.RESTRICTED, mine[Restriction.NETWORK]?.state)
        assertEquals(true, mine[Restriction.NETWORK]?.canUndo)

        val theirs = Restrictions.of(ops(), network(false, false), background(30, false))
        assertEquals(RestrictionState.RESTRICTED, theirs[Restriction.NETWORK]?.state)
        assertEquals(false, theirs[Restriction.NETWORK]?.canUndo)
    }

    @Test
    fun aFirewallThePhoneDoesNotOfferReadsAsUnsupported() {
        val items = Restrictions.of(ops(), network(true, false, lock = "unsupported"), background(30, false))
        assertEquals(RestrictionState.UNSUPPORTED, items[Restriction.NETWORK]?.state)
    }

    @Test
    fun theBucketSaysWhetherBackgroundWorkIsLimitedHere() {
        val restricted = Restrictions.of(ops(), network(true, false), background(45, owned = true))
        assertEquals(RestrictionState.RESTRICTED, restricted[Restriction.BACKGROUND]?.state)
        assertEquals(true, restricted[Restriction.BACKGROUND]?.canUndo)

        val theirs = Restrictions.of(ops(), network(true, false), background(45, owned = false))
        assertEquals(RestrictionState.RESTRICTED, theirs[Restriction.BACKGROUND]?.state)
        assertEquals(false, theirs[Restriction.BACKGROUND]?.canUndo)

        val active = Restrictions.of(ops(), network(true, false), background(10, owned = false))
        assertEquals(RestrictionState.AVAILABLE, active[Restriction.BACKGROUND]?.state)

        val never = Restrictions.of(ops(), network(true, false), background(50, owned = false))
        assertEquals(RestrictionState.LOCKED, never[Restriction.BACKGROUND]?.state)

        val unread = Restrictions.of(ops(), network(true, false), null)
        assertEquals(RestrictionState.UNKNOWN, unread[Restriction.BACKGROUND]?.state)
    }

    @Test
    fun theCountCoversOnlyWhatIsInEffect() {
        val items = Restrictions.of(ops(row("WAKE_LOCK", false), row("POST_NOTIFICATION", true)),
            network(false, true), background(30, false))
        assertEquals(2, Restrictions.restricted(items))
    }

    @Test
    fun eachRestrictionNamesTheActionAndTheOpBehindIt() {
        assertEquals("networkDeny", Restriction.NETWORK.limit)
        assertEquals("networkAllow", Restriction.NETWORK.undo)
        assertEquals("bucketRestrict", Restriction.BACKGROUND.limit)
        assertEquals("opDeny", Restriction.WAKE.limit)
        assertEquals("WAKE_LOCK", Restriction.WAKE.op)
        assertEquals("POST_NOTIFICATION", Restriction.NOTIFICATION.op)
        assertEquals("SYSTEM_ALERT_WINDOW", Restriction.OVERLAY.op)
    }
}
