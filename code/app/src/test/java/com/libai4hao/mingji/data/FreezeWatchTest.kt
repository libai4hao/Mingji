// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreezeWatchTest {
    private val frozen = MingjiStore.UserAction(1_000L, 10_001, "com.example.app", ManageAction.DISABLE.id)
    private val running = ShellPackage("com.example.app", 10_001, system = false, enabledSetting = 1, installed = true)

    private var clock = 0L
    private var freezesAgain = true
    private var freezes = 0
    private var recordsReads = 0
    private var packagesReads = 0
    private var staleMarks = 0
    private var unconfirmedUnfreezeAt: Long? = null
    private val events = ArrayList<Triple<Int, String, MingjiStore.PackageEvent>>()
    private val audited = ArrayList<MingjiStore.UserAction>()

    private fun watch(
        records: List<MingjiStore.UserAction> = listOf(frozen),
        current: List<ShellPackage> = listOf(running),
        auto: Boolean = true,
        canFreeze: Boolean = true,
        unconfirmedAt: Long? = unconfirmedUnfreezeAt
    ) = FreezeWatch(
        lock = Mutex(),
        records = { recordsReads++; records },
        packages = { packagesReads++; current },
        autoRefreeze = { auto },
        canFreeze = { canFreeze },
        unconfirmedUnfreezeAt = { unconfirmedAt },
        shellListStale = { staleMarks++ },
        record = { _, uid, pkg, event -> events += Triple(uid, pkg, event) },
        audit = { audited += it },
        now = { clock }
    )

    private suspend fun FreezeWatch.run() = check {
        freezes++
        if (freezesAgain) FreezeWatch.Refreeze(ok = true, result = "DISABLED", identity = "shell", detail = "done")
        else FreezeWatch.Refreeze(ok = false, result = "NOT_APPLIED", identity = "shell", detail = "pm refused")
    }

    @Test fun aLapseIsRecordedOnceThenRefrozen() = runBlocking {
        val lapsed = watch().run()
        assertEquals(1, lapsed.size)
        assertEquals("com.example.app", lapsed.single().pkg)
        assertEquals(Triple(10_001, "com.example.app", MingjiStore.PackageEvent.LAPSED), events.first())
        assertEquals(MingjiStore.PackageEvent.REFROZEN, events.last().third)
        assertEquals(1, staleMarks)
    }

    @Test fun aSuccessfulRefreezeIsAuditedAsAnAutomaticAction() = runBlocking {
        watch().run()
        val row = audited.single()
        assertEquals("com.example.app", row.pkg)
        assertEquals(10_001, row.uid)
        assertEquals(ManageAction.DISABLE.id, row.action)
        assertEquals(ManageAction.DISABLE.id, row.requested)
        assertEquals("DISABLED", row.result)
        assertEquals("shell", row.identity)
        assertEquals(Management.SCOPE_USER, row.scope)
        assertEquals("done", row.detail)
        assertTrue(row.ok)
        assertEquals(false, row.keepData)
        assertEquals(false, row.resetUpdates)
        assertTrue(row.auto)
    }

    @Test fun itDoesNotLookAgainBeforeFiveMinutes() = runBlocking {
        val w = watch()
        w.run()
        clock = FreezeWatch.EVERY_MS - 1
        assertTrue(w.run().isEmpty())
        assertEquals(1, recordsReads)
        assertEquals(1, packagesReads)
    }

    @Test fun itLooksAgainAtFiveMinutes() = runBlocking {
        val w = watch()
        w.run()
        clock = FreezeWatch.EVERY_MS
        assertEquals(1, w.run().size)
        assertEquals(2, recordsReads)
        assertEquals(2, packagesReads)
    }

    @Test fun aLapseIsWrittenEvenWithoutRefreezing() = runBlocking {
        watch(auto = false).run()
        assertEquals(listOf(MingjiStore.PackageEvent.LAPSED), events.map { it.third })
        assertEquals(0, freezes)
        assertTrue(audited.isEmpty())
    }

    @Test fun noRefreezeForAnAppThatMayNotBeFrozen() = runBlocking {
        watch(canFreeze = false).run()
        assertEquals(listOf(MingjiStore.PackageEvent.LAPSED), events.map { it.third })
        assertEquals(0, freezes)
        assertTrue(audited.isEmpty())
    }

    @Test fun aFailedRefreezeIsAuditedButNotRecordedAsRefrozen() = runBlocking {
        freezesAgain = false
        watch().run()
        assertEquals(listOf(MingjiStore.PackageEvent.LAPSED), events.map { it.third })
        assertEquals(1, freezes)
        val row = audited.single()
        assertFalse(row.ok)
        assertEquals("NOT_APPLIED", row.result)
        assertEquals("shell", row.identity)
        assertEquals("pm refused", row.detail)
        assertEquals(ManageAction.DISABLE.id, row.action)
        assertTrue(row.auto)
    }

    @Test fun anUnconfirmedUnfreezeAfterTheFreezeStopsTheAutomaticRefreeze() = runBlocking {
        // The user unfroze the app; the answer was lost, so the timeline still ends in a freeze.
        watch(unconfirmedAt = 2_000L).run()
        assertEquals(listOf(MingjiStore.PackageEvent.LAPSED), events.map { it.third })
        assertEquals(0, freezes)
        assertTrue(audited.isEmpty())
        assertEquals(1, staleMarks)
    }

    @Test fun anUnconfirmedUnfreezeBeforeTheLatestFreezeDoesNotStopTheRefreeze() = runBlocking {
        // The user froze the app again after that uncertain unfreeze, so freezing it is what they asked.
        watch(unconfirmedAt = 500L).run()
        assertEquals(1, freezes)
        assertEquals(MingjiStore.PackageEvent.REFROZEN, events.last().third)
        assertEquals(1, audited.size)
    }

    @Test fun nothingIsSaidAboutAnAppTheMonitorDidNotRead() = runBlocking {
        watch(current = emptyList()).run()
        assertTrue(events.isEmpty())
        assertEquals(0, freezes)
        assertEquals(0, staleMarks)
    }

    @Test fun withoutAFreezeInTheRecordTheListIsNotRead() = runBlocking {
        val records = listOf(MingjiStore.UserAction(1_000L, 10_001, "com.example.app", ManageAction.ENABLE.id))
        assertTrue(watch(records = records).run().isEmpty())
        assertEquals(1, recordsReads)
        assertEquals(0, packagesReads)
    }
}
