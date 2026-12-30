// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.libai4hao.mingji.access.Access
import com.libai4hao.mingji.adb.AirModeNotificationController
import com.libai4hao.mingji.adb.AirModePairingManager
import com.libai4hao.mingji.adb.NetworkAdb
import com.libai4hao.mingji.adb.PairingLog
import com.libai4hao.mingji.data.AccessRules
import com.libai4hao.mingji.data.ManageAction
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.MonitoringPreferences
import com.libai4hao.mingji.probe.IProbeService
import com.libai4hao.mingji.probe.ProbeClient
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Controller flows against a fake monitor and an in-memory fake storage: what gets pulled and saved,
 * in what order a session opens and ends, how live refresh gates its rebuilds, and how a management
 * action is sent once and audited without a database or a probe process.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MonitorFlowTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val pkg = "com.example.chat"
    private val uid = 10123
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val storage = FakeMingjiStorage()
    private val fakeProbe = FakeProbe()
    private val probeState = MutableStateFlow<IProbeService?>(null)
    private lateinit var controller: MonitorController

    @Before fun setUp() {
        val log = PairingLog(File(context.filesDir, "logs/adb.log"))
        val pairing = AirModePairingManager(context, scope, AirModeNotificationController(context, log), log)
        val networkAdb = NetworkAdb(context, scope, log)
        val probe = ProbeClient(context)
        val rules = AccessRules.load(context)
        val monitoring = MonitoringPreferences(context)
        val access = Access(context)
        controller = MonitorController(context, scope, pairing, networkAdb, probe, rules, storage, access, monitoring,
            probeState = probeState)
    }

    @After fun tearDown() {
        scope.cancel()
    }

    private suspend fun await(what: String, condition: suspend () -> Boolean) {
        try {
            withTimeout(15_000) { while (!condition()) delay(10) }
        } catch (error: Throwable) {
            throw AssertionError("timed out waiting for $what", error)
        }
    }

    private fun eventPage(events: List<JSONObject>, last: Long, epoch: Long = 1L, more: Boolean = false) =
        JSONObject().put("epoch", epoch).put("last", last).put("more", more).put("events", JSONArray(events)).toString()

    private fun accessEvent(seq: Long, t: Long = System.currentTimeMillis()) = JSONObject()
        .put("seq", seq).put("t", t).put("kind", "access").put("op", "android:fine_location")
        .put("uid", uid).put("pkg", pkg).put("count", 1).put("state", "top").put("screen", true)
        .put("result", 0).put("flags", 0)

    private fun installPackage() {
        val pm = context.packageManager
        val app = ApplicationInfo().apply {
            packageName = pkg
            uid = this@MonitorFlowTest.uid
            enabled = true
            flags = ApplicationInfo.FLAG_INSTALLED or ApplicationInfo.FLAG_HAS_CODE
        }
        val info = PackageInfo().apply {
            packageName = pkg
            applicationInfo = app
            firstInstallTime = System.currentTimeMillis()
            longVersionCode = 1
        }
        shadowOf(pm).installPackage(info)
    }

    @Test fun refreshStoresMonitorEventsAndBuildsTheReportFromStorage() = runBlocking {
        val now = System.currentTimeMillis()
        storage.startSession(now - 60_000)
        fakeProbe.readEvents = { _, _, _ -> eventPage(listOf(accessEvent(1, now)), last = 1) }
        probeState.value = fakeProbe.service

        controller.refresh()

        await("event stored and report built") {
            storage.accessRows.size == 1 && controller.state.value.ledger?.apps?.any { it.key.pkg == pkg } == true &&
                controller.state.value.running
        }
        assertEquals(1L, storage.metaValues["event_seq"])
        assertEquals("live", storage.accessRows.single().source)
        assertEquals("android:fine_location", storage.accessRows.single().op)
        val access = controller.state.value.ledger!!.apps.first { it.key.pkg == pkg }
        assertEquals(1, access.accesses)
        assertTrue(fakeProbe.calls.indexOf("configure") in 0 until fakeProbe.calls.indexOf("readEvents(0,0)"))
    }

    @Test fun aGapInTheSpoolIsRecordedBeforeTheCursorMoves() = runBlocking {
        storage.metaValues["event_epoch"] = 1L
        storage.metaValues["event_seq"] = 2L
        val now = System.currentTimeMillis()
        fakeProbe.readEvents = { _, _, _ -> eventPage(listOf(accessEvent(4, now)), last = 4) }
        probeState.value = fakeProbe.service

        controller.refresh()

        await("cursor advanced past the gap") { storage.metaValues["event_seq"] == 4L }
        // The same refresh also writes the capability snapshot; the lost note is the one this test is about.
        val lost = storage.monitorEvents.single { it.state == "lost" }
        assertEquals("lost", lost.state)
        assertEquals("1", lost.reason)
        val journal = storage.journal
        assertTrue(journal.indexOf("insertAccess(live)") < journal.indexOf("insertMonitorEvent(lost)"))
        assertTrue(journal.indexOf("insertMonitorEvent(lost)") < journal.indexOf("setMeta(event_seq)"))
    }

    @Test fun startingWithARunningMonitorOpensExactlyOneSession() = runBlocking {
        probeState.value = fakeProbe.service

        controller.startMonitor()
        await("first session opened") {
            storage.sessionRows.size == 1 && controller.state.value.busy == null &&
                controller.state.value.session?.running == true
        }
        assertNull(storage.sessionRows.single().end)

        controller.startMonitor()
        delay(200)
        assertEquals(1, storage.sessionRows.size)
        assertEquals(listOf("startSession(1)"), storage.journal.filter { it.startsWith("startSession") })
        assertTrue(fakeProbe.calls.none { it.contains("managePackage") })
    }

    @Test fun stoppingFlushesTheTailEndsTheSessionAndClearsRunning() = runBlocking {
        probeState.value = fakeProbe.service
        controller.startMonitor()
        await("session opened") { storage.sessionRows.size == 1 && controller.state.value.busy == null }
        fakeProbe.finishRecording = { false }
        fakeProbe.shutdown = { probeState.value = null }

        controller.stopMonitor()

        await("session ended and monitor cleared") {
            storage.sessionRows.single().end != null && controller.state.value.busy == null
        }
        assertEquals(null, controller.state.value.problem)
        await("not running") { !controller.state.value.running }
        val tail = fakeProbe.calls.indexOf("finishRecording")
        val shutdown = fakeProbe.calls.indexOf("shutdown")
        assertTrue(tail >= 0 && shutdown > tail)
        assertTrue(storage.journal.any { it.startsWith("endSession(1)") })
    }

    @Test fun liveRefreshPullsAndRebuildsWhenNothingIsScrolling() = runBlocking {
        val now = System.currentTimeMillis()
        storage.startSession(now - 60_000)
        fakeProbe.readEvents = { _, _, _ -> eventPage(listOf(accessEvent(1, now)), last = 1) }
        probeState.value = fakeProbe.service

        // The refresh that cleared the service transition may still hold the sync lock when the
        // first call lands, which makes it a no-op; keep asking until the access is pulled and shown.
        await("live report built") {
            controller.refreshLive()
            storage.accessRows.size == 1 &&
                controller.state.value.ledger?.apps?.firstOrNull { it.key.pkg == pkg }?.accesses == 1
        }
    }

    @Test fun liveRefreshDefersItsRebuildWhileScrollingAndRefreshCatchesUpAfter() = runBlocking {
        val now = System.currentTimeMillis()
        storage.startSession(now - 60_000)
        fakeProbe.readEvents = { _, _, _ -> eventPage(listOf(accessEvent(1, now)), last = 1) }
        probeState.value = fakeProbe.service
        await("first access in the report") {
            // The refresh that cleared the service transition may still hold the sync lock when the
            // first call lands, which makes it a no-op; keep asking until the access is pulled.
            controller.refreshLive()
            controller.state.value.ledger?.apps?.firstOrNull { it.key.pkg == pkg }?.accesses == 1
        }

        var deliverSecond = false
        fakeProbe.readEvents = { _, after, _ ->
            if (after == 1L && deliverSecond) eventPage(listOf(accessEvent(2, now - 1_000)), last = 2)
            else eventPage(emptyList(), last = after)
        }
        // Connecting the probe also starts a couple of one-off refreshes on the controller's scope.
        // Let them finish (with nothing new to pull) before testing the scrolling gate, or one can
        // pick up the second event and rebuild outside the live-refresh path.
        var reads = fakeProbe.calls.count { it == "readEvents(1,1)" }
        var quiet = 0
        await("refreshes after connecting settle") {
            val seen = fakeProbe.calls.count { it == "readEvents(1,1)" }
            if (seen == reads) quiet++ else { reads = seen; quiet = 0 }
            delay(50)
            quiet >= 10
        }
        val owner = Any()
        controller.timelineScrolling(owner, true)
        deliverSecond = true
        await("second event pulled into storage") {
            // The previous live refresh may still be releasing the sync lock.
            controller.refreshLive()
            storage.accessRows.size == 2
        }
        assertEquals(1, controller.state.value.ledger!!.apps.first { it.key.pkg == pkg }.accesses)

        controller.timelineScrolling(owner, false)
        await("report rebuilt with both accesses") {
            // The refresh is launched on the controller's scope; ask again while it starts under load.
            controller.refresh()
            controller.state.value.ledger?.apps?.firstOrNull { it.key.pkg == pkg }?.accesses == 2
        }
    }

    @Test fun theLiveCardKeepsItsFiguresWhileAnotherRangeStaysOnScreen() = runBlocking {
        val now = System.currentTimeMillis()
        storage.startSession(now - 120_000)
        fun storedAccess(t: Long, who: Int = uid, name: String = pkg) =
            MingjiStore.Access(t, t, "android:fine_location", who, name, null, 1, "top", true, 0, false, "live")
        storage.accessRows += storedAccess(now - 90_000)

        // No monitor connected: a refresh just rebuilds from the store.
        controller.setRange(MonitorController.Range.WEEK)
        await("week report and the open session's card built") {
            val state = controller.state.value
            state.shownRange == MonitorController.Range.WEEK && state.liveApps == 1 &&
                state.ledger?.apps?.firstOrNull { it.key.pkg == pkg }?.accesses == 1
        }

        // Another app's record arrives while a range other than the session is on screen: the range's
        // own report is rebuilt, while the card reuses the session report built under a minute ago.
        val otherPkg = "com.example.other"
        storage.accessRows += storedAccess(now - 30_000, uid + 1, otherPkg)
        controller.refresh()
        await("week report rebuilt") {
            controller.state.value.ledger?.apps?.firstOrNull { it.key.pkg == otherPkg }?.accesses == 1
        }
        assertEquals(MonitorController.Range.WEEK, controller.state.value.shownRange)
        assertEquals(1, controller.state.value.liveApps)

        // Moving to the session range shows the fresh session report at once and refreshes the cache.
        controller.setRange(MonitorController.Range.SESSION)
        await("session range on show with fresh figures") {
            val state = controller.state.value
            state.shownRange == MonitorController.Range.SESSION && state.liveApps == 2 &&
                state.ledger?.apps?.firstOrNull { it.key.pkg == otherPkg }?.accesses == 1
        }
    }

    @Test fun refreshWithNothingNewDoesNotRebuild() = runBlocking {
        val now = System.currentTimeMillis()
        storage.startSession(now - 60_000)
        fakeProbe.readEvents = { _, after, _ -> eventPage(emptyList(), last = after) }
        probeState.value = fakeProbe.service
        await("first report built") { controller.state.value.summary != null }
        // Connecting the probe also starts a couple of one-off refreshes on the controller's scope.
        var reads = fakeProbe.calls.count { it.startsWith("readEvents") }
        var quiet = 0
        await("initial refreshes settle") {
            val seen = fakeProbe.calls.count { it.startsWith("readEvents") }
            if (seen == reads) quiet++ else { reads = seen; quiet = 0 }
            delay(50)
            quiet >= 10
        }
        val before = controller.state.value.ledger
        controller.refresh()
        await("refresh pulled from the spool") { fakeProbe.calls.count { it.startsWith("readEvents") } > reads }
        delay(150)
        assertTrue(before === controller.state.value.ledger)
    }

    @Test fun rangeSwitchShowsStoredReportBeforeSyncAndCoalescesTaps() = runBlocking {
        val now = System.currentTimeMillis()
        storage.startSession(now - 60_000)
        storage.accessRows += MingjiStore.Access(
            now - 30_000, now - 30_000, "android:fine_location", uid, pkg, null, 1, "top", true, 0, false, "live"
        )
        fakeProbe.readEvents = { _, after, _ -> eventPage(emptyList(), last = after) }
        probeState.value = fakeProbe.service
        await("stored report built") { controller.state.value.ledger?.apps?.any { it.key.pkg == pkg } == true }
        var reads = fakeProbe.calls.count { it.startsWith("readEvents") }
        var quiet = 0
        await("initial refreshes settle") {
            val seen = fakeProbe.calls.count { it.startsWith("readEvents") }
            if (seen == reads) quiet++ else { reads = seen; quiet = 0 }
            delay(50)
            quiet >= 10
        }

        val readsBefore = fakeProbe.calls.count { it.startsWith("readEvents") }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fakeProbe.readEvents = { _, after, _ ->
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            eventPage(emptyList(), last = after)
        }
        controller.setRange(MonitorController.Range.WEEK)
        assertTrue("range change reached the spool sync", entered.await(10, TimeUnit.SECONDS))
        // The stored report was built and shown before the background sync was waited on.
        await("week report shown while sync is held") {
            val state = controller.state.value
            state.range == MonitorController.Range.WEEK && state.shownRange == MonitorController.Range.WEEK &&
                state.ledger?.apps?.any { it.key.pkg == pkg } == true
        }

        // Taps while the sync is blocked replace one another instead of queueing more refreshes.
        controller.setRange(MonitorController.Range.MONTH)
        controller.setRange(MonitorController.Range.TODAY)
        release.countDown()
        await("latest range shown from the store") {
            val state = controller.state.value
            state.range == MonitorController.Range.TODAY && state.shownRange == MonitorController.Range.TODAY
        }
        delay(250)
        assertEquals(readsBefore + 1, fakeProbe.calls.count { it.startsWith("readEvents") })
    }

    @Test fun aDisableWithFakeStorageSendsOneCommandAndAuditsIt() = runBlocking {
        installPackage()
        fakeProbe.managePackage = { action, _, _, _, _ ->
            """{"ok":true,"output":"Package $pkg new state: disabled-user","running":false}"""
        }
        probeState.value = fakeProbe.service

        val result = controller.manage(pkg, ManageAction.DISABLE)

        assertEquals(MonitorController.ManageStatus.DISABLED, result.status)
        assertEquals(listOf("managePackage(disable,$pkg)"), fakeProbe.calls.filter { it.startsWith("managePackage") })
        val row = storage.userActionRows.single()
        assertEquals("disable", row.action)
        assertEquals("disable", row.requested)
        assertTrue(row.ok)
        assertEquals("DISABLED", row.result)
        assertEquals("shell", row.identity)
        assertTrue(row.detail!!.contains("disabled-user"))
        assertEquals(listOf("insertUserAction(disable)"), storage.journal.filter { it.startsWith("insertUserAction") })
        assertNotNull(controller.state.value)
    }
}