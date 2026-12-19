// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.access.Access
import com.libai4hao.mingji.adb.AirModeNotificationController
import com.libai4hao.mingji.adb.AirModePairingManager
import com.libai4hao.mingji.adb.NetworkAdb
import com.libai4hao.mingji.adb.PairingLog
import com.libai4hao.mingji.data.AccessRules
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.MonitoringPreferences
import com.libai4hao.mingji.probe.ProbeClient
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Building the controller is what the first screen waits on, and its initialisers start the collectors:
 * a crash there takes the whole app down before anything is shown. This only builds it and lets it go.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MonitorControllerConstructionTest {
    @Test
    fun buildingTheControllerWithItsRealDependenciesDoesNotThrow() {
        val context = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val log = PairingLog(File(context.filesDir, "logs/adb.log"))
            val pairing = AirModePairingManager(context, scope, AirModeNotificationController(context, log), log)
            val networkAdb = NetworkAdb(context, scope, log)
            val probe = ProbeClient(context)
            val rules = AccessRules.load(context)
            val monitoring = MonitoringPreferences(context)
            val store = MingjiStore(context, monitoring.exclusions)
            val access = Access(context)
            MonitorController(context, scope, pairing, networkAdb, probe, rules, store, access, monitoring)
        } finally {
            scope.cancel()
        }
    }
}