// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * The ways one app may be limited, each through a control Android already offers: the firewall for
 * its network, its standby bucket for background work, and three app ops for waking, notifying and
 * drawing over other apps. Nothing here is a new power; it is the same writes the pages already make,
 * read together so a person can see them in one place and put any of them back.
 */
enum class Restriction {
    NETWORK, BACKGROUND, WAKE, NOTIFICATION, OVERLAY;

    /** The app op that decides this one, or null for the two that are not app ops. */
    val op: String? get() = when (this) {
        NETWORK, BACKGROUND -> null
        WAKE -> "WAKE_LOCK"
        NOTIFICATION -> "POST_NOTIFICATION"
        OVERLAY -> "SYSTEM_ALERT_WINDOW"
    }

    /** The action that limits this one; [undo] takes it back. */
    val limit: String get() = when (this) {
        NETWORK -> "networkDeny"
        BACKGROUND -> "bucketRestrict"
        WAKE, NOTIFICATION, OVERLAY -> "opDeny"
    }

    val undo: String get() = when (this) {
        NETWORK -> "networkAllow"
        BACKGROUND -> "bucketRestore"
        WAKE, NOTIFICATION, OVERLAY -> "opAllow"
    }
}

/**
 * What the system says about one restriction. RESTRICTED means it is in effect, whether it was set
 * here ([RestrictionReading.owned]) or elsewhere; LOCKED means it is decided elsewhere and cannot
 * be lifted here (a UID-wide mode, another user's rule); UNPERMITTED means this phone let us read
 * it but refuses to let us change it; UNSUPPORTED means this phone does not answer for it at all.
 */
enum class RestrictionState { AVAILABLE, RESTRICTED, LOCKED, UNSUPPORTED, UNKNOWN, UNPERMITTED }

/** One restriction's state; [owned] says whether lifting it is ours to do. */
data class RestrictionReading(val state: RestrictionState, val owned: Boolean = false) {
    val canLimit: Boolean get() = state == RestrictionState.AVAILABLE
    val canUndo: Boolean get() = state == RestrictionState.RESTRICTED && owned
}

/**
 * Reads the three answers the monitor gives — the three app ops, the firewall rule, the standby
 * bucket — into one reading per restriction. Each keeps its own rule, so a state set elsewhere is
 * shown as locked rather than offered as a switch.
 */
object Restrictions {
    private const val BUCKET_RESTRICTED = 45

    fun of(ops: JSONObject?, network: JSONObject?, background: JSONObject?): Map<Restriction, RestrictionReading> {
        val out = LinkedHashMap<Restriction, RestrictionReading>()
        for (item in Restriction.entries) {
            out[item] = when (item) {
                Restriction.NETWORK -> networkReading(network)
                Restriction.BACKGROUND -> backgroundReading(background)
                else -> opReading(ops, item)
            }
        }
        return out
    }

    /** How many restrictions are in effect and were set from here. */
    fun restricted(items: Map<Restriction, RestrictionReading>): Int =
        items.values.count { it.state == RestrictionState.RESTRICTED }

    private fun opReading(ops: JSONObject?, item: Restriction): RestrictionReading {
        if (ops == null || ops.optString("lock").isNotEmpty()) return RestrictionReading(RestrictionState.UNKNOWN)
        // The phone reads these but refuses to change them: not ours to flip, so say it is not permitted.
        if (!ops.optBoolean("writable", true)) return RestrictionReading(RestrictionState.UNPERMITTED)
        val row = opRow(ops.optJSONArray("ops"), item.op) ?: return RestrictionReading(RestrictionState.UNSUPPORTED)
        if (!row.has("allowed") || row.isNull("allowed")) return RestrictionReading(RestrictionState.UNSUPPORTED)
        // A mode that is not this app's to change is reported as locked, not as a switch to flip.
        if (row.optString("lock").isNotEmpty()) return RestrictionReading(RestrictionState.LOCKED)
        return if (row.optBoolean("allowed")) RestrictionReading(RestrictionState.AVAILABLE)
        else RestrictionReading(RestrictionState.RESTRICTED, owned = true)
    }

    private fun networkReading(network: JSONObject?): RestrictionReading {
        if (network == null) return RestrictionReading(RestrictionState.UNKNOWN)
        return when {
            network.optString("lock") == "unsupported" -> RestrictionReading(RestrictionState.UNSUPPORTED)
            network.optString("lock").isNotEmpty() -> RestrictionReading(RestrictionState.UNKNOWN)
            network.opt("allowed") == false -> RestrictionReading(RestrictionState.RESTRICTED,
                owned = network.optBoolean("owned"))
            network.opt("allowed") == true -> RestrictionReading(RestrictionState.AVAILABLE)
            else -> RestrictionReading(RestrictionState.UNKNOWN)
        }
    }

    private fun backgroundReading(background: JSONObject?): RestrictionReading {
        if (background == null || background.optString("lock").isNotEmpty()) return RestrictionReading(RestrictionState.UNKNOWN)
        if (!background.has("bucket") || background.isNull("bucket")) return RestrictionReading(RestrictionState.UNKNOWN)
        val bucket = background.optInt("bucket")
        return when {
            bucket == BUCKET_RESTRICTED -> RestrictionReading(RestrictionState.RESTRICTED,
                owned = background.optBoolean("bucketOwned"))
            bucket in 10..40 -> RestrictionReading(RestrictionState.AVAILABLE)
            else -> RestrictionReading(RestrictionState.LOCKED)
        }
    }

    private fun opRow(rows: JSONArray?, op: String?): JSONObject? {
        if (rows == null || op == null) return null
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            if (row.optString("op") == op) return row
        }
        return null
    }
}
