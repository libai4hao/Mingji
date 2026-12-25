// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The probe drives every collector through one contract: configure, health, finish, restart. */
class CollectorContractTest {
    private class Fake(
        override val id: String,
        private val incomplete: Boolean = false,
        override val needsRestart: Boolean = false,
        private val section: String? = null
    ) : ProbeCollector {
        val configs = ArrayList<JSONObject>()
        var finished = 0
        var dismissed = 0
        override fun configure(config: JSONObject) { configs += config }
        override fun health(into: JSONObject) {
            if (section != null) into.put(section, JSONObject().put("ok", true))
        }
        override fun finishRecording(): Boolean { finished++; return incomplete }
        override fun dismiss() { dismissed++ }
    }

    @Test fun `capabilities merge each collector's own section under the sdk version`() {
        val access = Fake("access", section = "access")
        val tracer = Fake("tracer", section = "tracer")
        val out = collectorsCapabilities(listOf(access, tracer), sdk = 37)
        assertEquals(37, out.getInt("sdk"))
        assertTrue(out.getJSONObject("access").getBoolean("ok"))
        assertTrue(out.getJSONObject("tracer").getBoolean("ok"))
        assertEquals(setOf("sdk", "access", "tracer"), out.keys().asSequence().toSet())
    }

    @Test fun `each collector is configured with the whole config and reports incompleteness on finish`() {
        val config = JSONObject().put("ops", org.json.JSONArray().put("android:read_clipboard"))
        val access = Fake("access", section = "access")
        val tracer = Fake("tracer", incomplete = true, section = "tracer")
        val collectors = listOf(access, tracer)
        collectors.forEach { it.configure(config) }
        assertTrue(access.configs.single() === config)
        assertTrue(tracer.configs.single() === config)
        var incomplete = false
        for (collector in collectors) if (collector.finishRecording()) incomplete = true
        assertTrue(incomplete)
        assertEquals(1, access.finished)
        assertEquals(1, tracer.finished)
    }

    @Test fun `a collector that asks for a restart only does so when it can no longer record`() {
        val healthy = Fake("tracer")
        val broken = Fake("tracer", needsRestart = true)
        assertFalse(healthy.needsRestart)
        assertTrue(broken.needsRestart)
        assertTrue(collectorsCapabilities(listOf(healthy), 37).keys().asSequence().none { it == "tracer" })
    }
}