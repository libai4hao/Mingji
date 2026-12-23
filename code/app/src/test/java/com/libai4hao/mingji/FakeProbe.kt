// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.probe.IProbeService
import com.libai4hao.mingji.probe.ProbeProtocol
import java.lang.reflect.Proxy

/**
 * Scriptable monitor for controller flow tests. It answers the probe calls the controller makes,
 * records every call in order, and leaves everything not scripted at an empty, harmless answer.
 */
class FakeProbe {
    /** Written by whichever thread the controller calls on; read while background refreshes run. */
    val calls: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

    var managePackage: (action: String, pkg: String, identity: String, keepData: Boolean, resetUpdates: Boolean) -> String? =
        { _, _, _, _, _ -> """{"ok":true,"output":"done","running":false}""" }
    var packageState: (pkg: String, checkRunning: Boolean) -> String? =
        { _, _ -> """{"installed":true,"enabled":1,"suspended":false,"running":false}""" }
    var readEvents: (epoch: Long, after: Long, limit: Int) -> String? = { _, _, _ ->
        """{"epoch":1,"last":0,"more":false,"events":[]}"""
    }
    var readDiscreteHistory: (from: Long, offset: Int, limit: Int) -> String? = { _, _, _ ->
        """{"events":[],"next":0,"more":false}"""
    }
    var readHistoricalOps: (since: Long, skip: Int, limit: Int) -> String? = { _, _, _ ->
        """{"slots":[],"more":false}"""
    }
    var locationProviders: () -> String? = { "[]" }
    var footprint: () -> String? = { "" }
    var capabilities: () -> String? = { DEFAULT_CAPABILITIES }
    var finishRecording: () -> Boolean = { true }
    var configure: (String) -> Unit = {}
    var shutdown: () -> Unit = {}

    val service: IProbeService = Proxy.newProxyInstance(
        IProbeService::class.java.classLoader, arrayOf(IProbeService::class.java)
    ) { proxy, method, args ->
        when (method.name) {
            "managePackage" -> {
                val action = args[0] as String
                val pkg = args[1] as String
                calls += "managePackage($action,$pkg)"
                managePackage(action, pkg, args[2] as String, args[3] as Boolean, args[4] as Boolean)
            }
            "packageState" -> {
                val pkg = args[0] as String
                val checkRunning = args[1] as Boolean
                calls += "packageState($pkg,$checkRunning)"
                packageState(pkg, checkRunning)
            }
            "readEvents" -> {
                val (epoch, after, limit) = Triple(args[0] as Long, args[1] as Long, args[2] as Int)
                calls += "readEvents($epoch,$after)"
                readEvents(epoch, after, limit)
            }
            "readDiscreteHistory" -> {
                val (from, offset, limit) = Triple(args[0] as Long, args[1] as Int, args[2] as Int)
                calls += "readDiscreteHistory($offset)"
                readDiscreteHistory(from, offset, limit)
            }
            "readHistoricalOps" -> {
                val (since, skip, limit) = Triple(args[0] as Long, args[1] as Int, args[2] as Int)
                calls += "readHistoricalOps($skip)"
                readHistoricalOps(since, skip, limit)
            }
            "locationProviders" -> {
                calls += "locationProviders"
                locationProviders()
            }
            "footprint" -> {
                calls += "footprint"
                footprint()
            }
            "capabilities" -> capabilities()
            "finishRecording" -> {
                calls += "finishRecording"
                finishRecording()
            }
            "configure" -> {
                calls += "configure"
                configure(args[0] as String)
                Unit
            }
            "shutdown" -> {
                calls += "shutdown"
                shutdown()
                Unit
            }
            "protocolVersion" -> ProbeProtocol.VERSION
            "toString" -> "FakeProbe"
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.firstOrNull()
            else -> {
                calls += method.name
                when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        }
    } as IProbeService

    companion object {
        /** A phone where every source works and the full profile is chosen. */
        const val DEFAULT_CAPABILITIES =
            """{"sdk":34,"access":{"noted":"watch","active":"watch"},"tracer":{"perfetto":true,"callsWanted":true,""" +
                """"callsOn":true,"packetsWanted":true,"packetsOn":true,"packetSource":true},""" +
                """"connections":{"enabled":true,"intervalMs":5000,"readable":true},"processStarts":true}"""
    }
}