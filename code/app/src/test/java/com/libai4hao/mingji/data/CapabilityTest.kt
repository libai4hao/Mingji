// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What a capability snapshot says from the monitor's raw answer: which sources the system listens
 * to, which fall back to polling, which this Android version or ROM lacks, and which the chosen
 * profile leaves off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CapabilityTest {
    private fun probe(
        sdk: Int = 34,
        noted: String = "watch",
        active: String = "watch",
        perfetto: Boolean = true,
        callsWanted: Boolean = true,
        callsOn: Boolean = true,
        packetsWanted: Boolean = true,
        packetsOn: Boolean = true,
        packetSource: Boolean = true,
        connEnabled: Boolean = true,
        connReadable: Boolean = true,
        processStarts: Boolean = true
    ): JSONObject = JSONObject()
        .put("sdk", sdk)
        .put("access", JSONObject().put("noted", noted).put("active", active))
        .put("tracer", JSONObject()
            .put("perfetto", perfetto).put("callsWanted", callsWanted).put("callsOn", callsOn)
            .put("packetsWanted", packetsWanted).put("packetsOn", packetsOn).put("packetSource", packetSource))
        .put("connections", JSONObject().put("enabled", connEnabled).put("intervalMs", 5000).put("readable", connReadable))
        .put("processStarts", processStarts)

    private val recording = Capability.Domains(recording = true, running = true)

    @Test fun aPhoneWhereEverySourceWorksIsAllNormal() {
        val report = Capability.report(probe(), recording)
        assertEquals(Capability.Status.OK, report.status("access.noted"))
        assertEquals(Capability.Status.OK, report.status("access.active"))
        assertEquals(Capability.Status.OK, report.status("system.history"))
        assertEquals(Capability.Status.OK, report.status("system.counts"))
        assertEquals(Capability.Status.OK, report.status("trace.calls"))
        assertEquals(Capability.Status.OK, report.status("trace.packets"))
        assertEquals(Capability.Status.OK, report.status("connections"))
        assertEquals(Capability.Status.OK, report.status("process.starts"))
        assertEquals(Capability.Status.OK, report.status("dns"))
        assertEquals(Capability.ITEMS.size, report.ok)
        assertEquals(0, report.degraded + report.off + report.unavailable)
    }

    @Test fun aListenerThatFallsBackToPollingIsDegraded() {
        val report = Capability.report(probe(noted = "poll", active = "watch"), recording)
        assertEquals(Capability.Status.DEGRADED, report.status("access.noted"))
        assertEquals(Capability.Status.OK, report.status("access.active"))
        assertEquals(1, report.degraded)
    }

    @Test fun noWatchedOperationsIsOffNotUnavailable() {
        val report = Capability.report(probe(noted = "none", active = "none"), recording)
        assertEquals(Capability.Status.OFF, report.status("access.noted"))
        assertEquals(Capability.Status.OFF, report.status("access.active"))
    }

    @Test fun androidElevenLacksTheAccessHistory() {
        val report = Capability.report(probe(sdk = 30, packetSource = false, packetsOn = false), recording)
        assertEquals(Capability.Status.UNAVAILABLE, report.status("system.history"))
        assertEquals(Capability.Status.OK, report.status("system.counts"))
        // Packet byte counts need Android 14's data source, whatever the profile asks for.
        assertEquals(Capability.Status.UNAVAILABLE, report.status("trace.packets"))
    }

    @Test fun androidThirteenHasTheHistoryButNoPacketSource() {
        val report = Capability.report(probe(sdk = 33, packetSource = false, packetsOn = false), recording)
        assertEquals(Capability.Status.OK, report.status("system.history"))
        assertEquals(Capability.Status.UNAVAILABLE, report.status("trace.packets"))
    }

    @Test fun aRomWithoutThePacketDataSourceShowsUnavailable() {
        val report = Capability.report(probe(sdk = 34, packetSource = false, packetsOn = false), recording)
        assertEquals(Capability.Status.UNAVAILABLE, report.status("trace.packets"))
    }

    @Test fun packetSourcePresentButProfileOffIsOff() {
        val report = Capability.report(probe(packetsWanted = false, packetsOn = false), recording)
        assertEquals(Capability.Status.OFF, report.status("trace.packets"))
    }

    @Test fun packetSourcePresentWantedButNotRunningIsDegraded() {
        val report = Capability.report(probe(packetsWanted = true, packetsOn = false), recording)
        assertEquals(Capability.Status.DEGRADED, report.status("trace.packets"))
    }

    @Test fun withoutPerfettoCallTracingIsUnavailableAndOffWhenNotChosen() {
        val missing = Capability.report(probe(perfetto = false, callsOn = false), recording)
        assertEquals(Capability.Status.UNAVAILABLE, missing.status("trace.calls"))
        val off = Capability.report(probe(callsWanted = false, callsOn = false), recording)
        assertEquals(Capability.Status.OFF, off.status("trace.calls"))
        val broken = Capability.report(probe(callsWanted = true, callsOn = false), recording)
        assertEquals(Capability.Status.DEGRADED, broken.status("trace.calls"))
    }

    @Test fun connectionsAreUnavailableWhenTheTableCannotBeRead() {
        val report = Capability.report(probe(connReadable = false), recording)
        assertEquals(Capability.Status.UNAVAILABLE, report.status("connections"))
    }

    @Test fun connectionsOffWhenTheProfileDoesNotReadThem() {
        val report = Capability.report(probe(connEnabled = false), recording)
        assertEquals(Capability.Status.OFF, report.status("connections"))
    }

    @Test fun aDeadProcessStartReaderIsUnavailable() {
        val report = Capability.report(probe(processStarts = false), recording)
        assertEquals(Capability.Status.UNAVAILABLE, report.status("process.starts"))
    }

    @Test fun domainRecordingStatesFollowWhatTheVpnCanDo() {
        assertEquals(Capability.Status.OFF, Capability.report(probe(), Capability.Domains(recording = false)).status("dns"))
        assertEquals(Capability.Status.DEGRADED, Capability.report(probe(), Capability.Domains(recording = true, running = true, paused = true)).status("dns"))
        assertEquals(Capability.Status.DEGRADED, Capability.report(probe(), Capability.Domains(recording = true, running = true, waitingForNetwork = true)).status("dns"))
        assertEquals(Capability.Status.UNAVAILABLE, Capability.report(probe(), Capability.Domains(recording = true, running = false, vpnOther = true)).status("dns"))
        assertEquals(Capability.Status.UNAVAILABLE, Capability.report(probe(), Capability.Domains(recording = true, running = false)).status("dns"))
        assertEquals(Capability.Status.UNKNOWN, Capability.report(probe(), null).status("dns"))
    }

    @Test fun withoutAMonitorEverySourceIsUnknown() {
        val report = Capability.report(null, null)
        assertEquals(Capability.ITEMS.size, report.count(Capability.Status.UNKNOWN))
    }

    @Test fun aSnapshotRoundTripsAndMissingItemsReadAsUnknown() {
        val report = Capability.report(probe(noted = "poll"), Capability.Domains(recording = false))
        val parsed = Capability.Report.parse(report.toJson())
        assertEquals(report.items, parsed?.items)

        val partial = Capability.Report.parse("""{"items":[{"id":"trace.calls","status":"off"}]}""")
        assertEquals(Capability.Status.OFF, partial?.status("trace.calls"))
        assertEquals(Capability.Status.UNKNOWN, partial?.status("dns"))
        assertNull(Capability.Report.parse("not json"))
        assertNull(Capability.Report.parse("""{"items":[]}"""))
    }
}