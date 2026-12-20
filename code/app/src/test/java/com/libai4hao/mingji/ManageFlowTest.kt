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
import com.libai4hao.mingji.data.AppBackups
import com.libai4hao.mingji.data.ManageAction
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.MonitoringPreferences
import com.libai4hao.mingji.data.PackageFacts
import com.libai4hao.mingji.probe.IProbeService
import com.libai4hao.mingji.probe.ProbeClient
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * The management flow through the controller with a fake monitor: what is sent, in what order, and
 * what the audit row says when the change succeeds, fails before reaching the monitor, or loses its
 * answer and has to be settled by reading the package state back (ADR 0002 / ADR 0005).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManageFlowTest {
    private val pkg = "com.example.chat"
    private val context get() = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var store: MingjiStore
    private lateinit var controller: MonitorController

    @Before fun installPackageAndBuildController() {
        val pm = context.packageManager
        val app = ApplicationInfo().apply {
            packageName = pkg
            uid = 10123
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

        val log = PairingLog(File(context.filesDir, "logs/adb.log"))
        val pairing = AirModePairingManager(context, scope, AirModeNotificationController(context, log), log)
        val networkAdb = NetworkAdb(context, scope, log)
        val probe = ProbeClient(context)
        val rules = AccessRules.load(context)
        val monitoring = MonitoringPreferences(context)
        store = MingjiStore(context, monitoring.exclusions)
        val access = Access(context)
        controller = MonitorController(context, scope, pairing, networkAdb, probe, rules, store, access, monitoring,
            probeService = { service })
    }

    private var service: IProbeService? = null

    @After fun close() {
        scope.cancel()
        store.close()
    }

    private fun fakeService(onManage: (String, String) -> String?, onState: (String, Boolean) -> String? = { _, _ -> null }): IProbeService =
        Proxy.newProxyInstance(IProbeService::class.java.classLoader, arrayOf(IProbeService::class.java),
            object : InvocationHandler {
                override fun invoke(proxy: Any?, method: Method, args: Array<out Any?>?): Any? = when (method.name) {
                    "managePackage" -> onManage(args!![0] as String, args[1] as String)
                    "packageState" -> onState(args!![0] as String, args[1] as Boolean)
                    "toString" -> "FakeProbeService"
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    else -> when (method.returnType) {
                        Boolean::class.javaPrimitiveType -> false
                        Int::class.javaPrimitiveType -> 0
                        Long::class.javaPrimitiveType -> 0L
                        else -> null
                    }
                }
            }) as IProbeService

    @Test fun aDisableCallsTheMonitorOnceAndRecordsTheAuditRow() = runBlocking {
        val calls = mutableListOf<String>()
        service = fakeService(onManage = { action, _ ->
            calls += action
            """{"ok":true,"output":"Package $pkg new state: disabled-user","running":false}"""
        })
        val result = controller.manage(pkg, ManageAction.DISABLE)
        assertEquals(MonitorController.ManageStatus.DISABLED, result.status)
        assertEquals(false, result.running)
        assertEquals(listOf("disable"), calls)
        val row = store.managementLog(0, Long.MAX_VALUE).single()
        assertEquals("disable", row.action)
        assertEquals("disable", row.requested)
        assertTrue(row.ok)
        assertEquals("DISABLED", row.result)
        assertEquals("shell", row.identity)
        assertEquals("user", row.scope)
        assertEquals(false, row.keepData)
        assertEquals(false, row.resetUpdates)
        assertTrue(row.detail!!.contains("disabled-user"))
    }

    @Test fun anUninstallWhoseBackupCannotBeMadeNeverReachesTheMonitorAndIsAudited() = runBlocking {
        val calls = mutableListOf<String>()
        service = fakeService(onManage = { action, _ -> calls += action; """{"ok":true}""" })
        val result = controller.manage(pkg, ManageAction.UNINSTALL)
        assertEquals(MonitorController.ManageStatus.BACKUP_NOT_CREATED, result.status)
        assertTrue(calls.isEmpty())
        val row = store.managementLog(0, Long.MAX_VALUE).single()
        assertEquals("uninstall", row.action)
        assertEquals("uninstall", row.requested)
        assertFalse(row.ok)
        assertEquals("BACKUP_NOT_CREATED", row.result)
        assertNull(row.identity)
        // Uninstalling a user app clears its data; the audit row must not claim otherwise.
        assertEquals(false, row.keepData)
        val backups = File(context.getExternalFilesDir(null), "backups/$pkg")
        assertFalse(backups.exists())
    }

    @Test fun aLostAnswerThatTookEffectIsUnverifiedNotDone() = runBlocking {
        var stateReads = 0
        service = fakeService(
            onManage = { _, _ -> throw IllegalStateException("monitor died") },
            onState = { _, checkRunning ->
                stateReads++
                assertFalse(checkRunning)
                """{"installed":true,"enabled":false,"suspended":false}"""
            }
        )
        val result = controller.manage(pkg, ManageAction.DISABLE)
        assertEquals(MonitorController.ManageStatus.UNVERIFIED, result.status)
        assertEquals(1, stateReads)
        val row = store.managementLog(0, Long.MAX_VALUE).single()
        assertEquals("disable", row.action)
        assertFalse(row.ok)
        assertEquals("UNVERIFIED", row.result)
        assertEquals("shell", row.identity)
    }

    @Test fun aLostAnswerThatChangedNothingIsAuditedAsFailed() = runBlocking {
        var stateReads = 0
        service = fakeService(
            onManage = { _, _ -> throw IllegalStateException("monitor died") },
            onState = { _, _ ->
                stateReads++
                """{"installed":true,"enabled":true,"suspended":false}"""
            }
        )
        val result = controller.manage(pkg, ManageAction.DISABLE)
        assertEquals(MonitorController.ManageStatus.FAILED, result.status)
        assertEquals(1, stateReads)
        val row = store.managementLog(0, Long.MAX_VALUE).single()
        assertFalse(row.ok)
        assertEquals("FAILED", row.result)
        assertEquals("disable", row.action)
        assertEquals("shell", row.identity)
    }

    @Test fun anUnreadableStateAfterALostAnswerIsUnverified() = runBlocking {
        service = fakeService(
            onManage = { _, _ -> throw IllegalStateException("monitor died") },
            onState = { _, _ -> throw IllegalStateException("no monitor") }
        )
        val result = controller.manage(pkg, ManageAction.DISABLE)
        assertEquals(MonitorController.ManageStatus.UNVERIFIED, result.status)
        assertEquals("UNVERIFIED", store.managementLog(0, Long.MAX_VALUE).single().result)
    }

    @Test fun aMissingMonitorLeavesTheChangeUnstartedAndAuditedAsNoMonitor() = runBlocking {
        service = null
        val result = controller.manage(pkg, ManageAction.DISABLE)
        assertEquals(MonitorController.ManageStatus.NO_MONITOR, result.status)
        val row = store.managementLog(0, Long.MAX_VALUE).single()
        assertEquals("disable", row.action)
        assertEquals("disable", row.requested)
        assertFalse(row.ok)
        assertEquals("NO_MONITOR", row.result)
        assertNull(row.identity)
    }

    @Test fun anActionNotOfferedForTheAppIsRefusedWithoutReachingTheMonitor() = runBlocking {
        val calls = mutableListOf<String>()
        service = fakeService(onManage = { action, _ -> calls += action; """{"ok":true}""" })
        // A user-installed app may be disabled or uninstalled; removing a preinstalled app for this user is not offered.
        val result = controller.manage(pkg, ManageAction.REMOVE)
        assertEquals(MonitorController.ManageStatus.FAILED, result.status)
        assertTrue(calls.isEmpty())
        val row = store.managementLog(0, Long.MAX_VALUE).single()
        assertEquals("remove", row.action)
        assertEquals("remove", row.requested)
        assertFalse(row.ok)
        assertEquals("FAILED", row.result)
        assertNull(row.identity)
        // Removing a preinstalled app for this user keeps its data.
        assertEquals(true, row.keepData)
    }

    @Test fun aSlowChangeThatTookEffectIsRecordedOnceAsDoneNotBusy() = runBlocking {
        // The monitor takes longer to answer than the wait for the lock lasts. The change did run
        // and did take effect: it must be reported and audited as such, exactly once.
        val flow = manageFlow(lock = Mutex(), lockTimeoutMs = 100, service = fakeService(onManage = { _, _ ->
            Thread.sleep(400)
            """{"ok":true,"output":"Package $pkg new state: disabled-user","running":false}"""
        }))
        val result = flow.manage(pkg, ManageAction.DISABLE)
        assertEquals(MonitorController.ManageStatus.DISABLED, result.status)
        val rows = store.managementLog(0, Long.MAX_VALUE)
        assertEquals(1, rows.size)
        assertEquals("DISABLED", rows.single().result)
        assertTrue(rows.single().ok)
    }

    @Test fun aChangeThatCannotGetTheLockInTimeIsBusyAndNeverReachesTheMonitor() = runBlocking {
        val lock = Mutex()
        lock.lock()
        var calls = 0
        val flow = manageFlow(lock = lock, lockTimeoutMs = 50, service = fakeService(onManage = { _, _ ->
            calls++
            """{"ok":true,"output":"Package $pkg new state: disabled-user","running":false}"""
        }))
        val result = flow.manage(pkg, ManageAction.DISABLE)
        assertEquals(MonitorController.ManageStatus.BUSY, result.status)
        assertEquals(0, calls)
        val row = store.managementLog(0, Long.MAX_VALUE).single()
        assertEquals("BUSY", row.result)
        assertFalse(row.ok)
        assertNull(row.identity)
        // Once the holder is done, the next change goes through and gets its own audit row.
        lock.unlock()
        val next = flow.manage(pkg, ManageAction.DISABLE)
        assertEquals(MonitorController.ManageStatus.DISABLED, next.status)
        assertEquals(1, calls)
        assertEquals(2, store.managementLog(0, Long.MAX_VALUE).size)
    }

    private fun manageFlow(lock: Mutex, lockTimeoutMs: Long, service: IProbeService) = MonitorManageFlow(
        context = context,
        store = store,
        access = Access(context),
        backups = AppBackups(context),
        lock = lock,
        lockTimeoutMs = lockTimeoutMs,
        managed = { name ->
            if (name != pkg) null else MonitorController.Managed(
                pkg = pkg,
                facts = PackageFacts(pkg = pkg, uid = 10123, preinstalled = false, persistent = false,
                    sharedUser = null, installed = true, disabled = false),
                refusal = null,
                actions = listOf(ManageAction.DISABLE, ManageAction.UNINSTALL)
            )
        },
        ensureMonitor = { service },
        shellPackages = { emptyList() },
        invalidateCatalog = {},
        appsChanged = {},
        refresh = {}
    )
}