// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The firewall choices kept across a reboot: what is written, what is read back, and when to restore. */
class NetworkPolicyTest {
    private fun app(pkg: String = PKG, installedAt: Long = 1_700_000_000_000, boot: Int = 4) =
        ManagedNetworkApp(pkg, UID, installedAt, boot)

    @Test fun aPolicySurvivesBeingWrittenAndRead() {
        val policy = NetworkPolicy(restoreEnabledAtBoot = 7, apps = mapOf(PKG to app()), imported = true)
        val back = NetworkPolicy.decode(policy.encode())
        assertEquals(7, back.restoreEnabledAtBoot)
        assertEquals(policy.apps, back.apps)
        assertTrue(back.imported)
    }

    @Test fun nothingSavedReadsAsAnEmptyPolicy() {
        assertEquals(NetworkPolicy(), NetworkPolicy.decode(null))
        assertEquals(NetworkPolicy(), NetworkPolicy.decode("not json"))
        assertEquals(NetworkPolicy(), NetworkPolicy.decode("""{"apps":[]}"""))
        // A saved boot of -1 was never a boot.
        assertNull(NetworkPolicy.decode("""{"restoreEnabledAtBoot":-1}""").restoreEnabledAtBoot)
    }

    @Test fun aRowWithoutWhatItTakesToVerifyIsDropped() {
        val rows = JSONArray()
            .put(JSONObject().put("pkg", PKG).put("uid", UID).put("installedAt", 5L).put("blocked", true).put("verifiedBoot", 2))
            .put(JSONObject().put("pkg", "").put("uid", UID).put("installedAt", 5L).put("blocked", true).put("verifiedBoot", 2))
            .put(JSONObject().put("pkg", PG).put("uid", UID).put("installedAt", 5L).put("blocked", false).put("verifiedBoot", 2))
            .put(JSONObject().put("pkg", "com.b").put("uid", UID).put("installedAt", 0L).put("blocked", true).put("verifiedBoot", 2))
        val apps = NetworkPolicy.decodeApps(rows)
        assertEquals(setOf(PKG), apps.keys)
        assertEquals(2, apps.getValue(PKG).verifiedBoot)
    }

    @Test fun aRestrictionIsAddedAndLifted() {
        val blocked = NetworkPolicy().withRestriction(app(), blocked = true)
        assertEquals(setOf(PKG), blocked.apps.keys)
        val lifted = blocked.withRestriction(app(), blocked = false)
        assertTrue(lifted.apps.isEmpty())
    }

    @Test fun liftingARestrictionAlsoClearsItsFailure() {
        val failed = NetworkPolicy(apps = mapOf(PKG to app()), restoreFailures = setOf(PKG))
        val lifted = failed.withRestriction(app(), blocked = false)
        assertTrue(lifted.restoreFailures.isEmpty())
        // Blocking again starts clean too.
        assertTrue(failed.withRestriction(app(), blocked = true).restoreFailures.isEmpty())
    }

    @Test fun aRestrictionIsRestoredOnlyAfterTheBootItWasMadeIn() {
        val policy = NetworkPolicy(restoreEnabledAtBoot = 7, apps = mapOf(PKG to app(boot = 7)))
        assertTrue(policy.shouldRestore(app(boot = 7), boot = 8))
        // Already restored in this boot: nothing to do.
        assertFalse(policy.shouldRestore(app(boot = 8), boot = 8))
        // Turned on at this very boot: nothing older to restore.
        assertFalse(NetworkPolicy(restoreEnabledAtBoot = 8).shouldRestore(app(boot = 7), boot = 8))
        // Never turned on.
        assertFalse(NetworkPolicy().shouldRestore(app(boot = 7), boot = 8))
    }

    private companion object {
        const val PKG = "com.example.app"
        const val PG = "com.example.empty"
        const val UID = 10_123
    }
}
