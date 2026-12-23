// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.ProbeProtocol
import org.json.JSONArray
import org.json.JSONObject

/**
 * What this phone and the configuration in effect let the monitor see, as one snapshot written to
 * monitor_event under [STATE]. It says which sources are available and which were chosen, not
 * whether they happened to work this second: a watcher that falls behind is a collection gap in the
 * session's health. The app builds it from what the monitor reports
 * (IProbeService.capabilities) plus the app's own knowledge of domain recording.
 */
object Capability {
    enum class Status(val id: String) { OK("ok"), DEGRADED("degraded"), OFF("off"), UNAVAILABLE("unavailable"), UNKNOWN("unknown") }

    /** One source, in the vocabulary the UI and the export use (cap_<id with dots as underscores>). */
    data class Item(val id: String, val status: Status)

    /** The items in the order they are shown. */
    val ITEMS = listOf(
        "access.noted", "access.active", "system.history", "system.counts",
        "trace.calls", "trace.packets", "connections", "process.starts", "dns"
    )

    const val STATE = ProbeProtocol.CAPABILITY

    /** Resource name of an item's label ("cap_" + id with dots as underscores). */
    fun labelId(id: String): String = id.replace('.', '_')

    /** Resource name of a status's label. */
    fun statusId(status: Status): String = status.id

    data class Report(val items: List<Item>) {
        fun status(id: String): Status = items.firstOrNull { it.id == id }?.status ?: Status.UNKNOWN
        fun count(status: Status): Int = items.count { it.status == status }
        val ok: Int get() = count(Status.OK)
        val degraded: Int get() = count(Status.DEGRADED)
        val off: Int get() = count(Status.OFF)
        val unavailable: Int get() = count(Status.UNAVAILABLE)

        fun toJson(): String = JSONObject()
            .put("items", JSONArray().also { arr ->
                for (i in items) arr.put(JSONObject().put("id", i.id).put("status", i.status.id))
            })
            .toString()

        companion object {
            /** Reads a snapshot; items missing from [text] read as [Status.UNKNOWN]. Null when unreadable. */
            fun parse(text: String?): Report? {
                if (text.isNullOrBlank()) return null
                return runCatching {
                    val arr = JSONObject(text).optJSONArray("items") ?: return null
                    val states = HashMap<String, Status>()
                    for (i in 0 until arr.length()) {
                        val row = arr.optJSONObject(i) ?: continue
                        val id = row.optString("id")
                        val status = Status.entries.firstOrNull { it.id == row.optString("status") } ?: continue
                        if (id in ITEMS) states[id] = status
                    }
                    if (states.isEmpty()) null else Report(ITEMS.map { Item(it, states[it] ?: Status.UNKNOWN) })
                }.getOrNull()
            }
        }
    }

    /** Domain recording as the app's own [com.libai4hao.mingji.dns.DomainCapture] state flows tell it. */
    data class Domains(
        val recording: Boolean = false,
        val running: Boolean = false,
        val paused: Boolean = false,
        val waitingForNetwork: Boolean = false,
        val vpnOther: Boolean = false
    )

    /** Builds the snapshot from the monitor's JSON (null: no monitor) and the domain state, if the app has one. */
    fun report(probe: JSONObject?, domains: Domains?): Report {
        val access = probe?.optJSONObject("access")
        val tracer = probe?.optJSONObject("tracer")
        val connections = probe?.optJSONObject("connections")
        val sdk = probe?.optInt("sdk") ?: 0
        val perfetto = tracer?.optBoolean("perfetto") == true
        val callsWanted = tracer?.optBoolean("callsWanted") == true
        val callsOn = tracer?.optBoolean("callsOn") == true
        val packetsWanted = tracer?.optBoolean("packetsWanted") == true
        val packetsOn = tracer?.optBoolean("packetsOn") == true
        val packetSource = tracer?.optBoolean("packetSource") == true

        fun accessMode(name: String): Status = when (if (probe == null) null else access?.optString(name) ?: "none") {
            "watch" -> Status.OK
            "poll" -> Status.DEGRADED
            "none" -> Status.OFF
            else -> Status.UNKNOWN
        }
        val statuses = mapOf(
            // System listeners are what the monitor asks for; a fallback polls AppOps at an interval,
            // so the same access can be seen late or folded into another.
            "access.noted" to accessMode("noted"),
            "access.active" to accessMode("active"),
            // The system's own per-access history exists from Android 12; the long-term counts from 11.
            "system.history" to when {
                probe == null -> Status.UNKNOWN
                sdk >= 31 -> Status.OK
                else -> Status.UNAVAILABLE
            },
            "system.counts" to if (probe == null) Status.UNKNOWN else Status.OK,
            "trace.calls" to when {
                probe == null -> Status.UNKNOWN
                !perfetto -> Status.UNAVAILABLE
                !callsWanted -> Status.OFF
                callsOn -> Status.OK
                else -> Status.DEGRADED
            },
            "trace.packets" to when {
                probe == null -> Status.UNKNOWN
                sdk < 34 || !packetSource -> Status.UNAVAILABLE
                !packetsWanted -> Status.OFF
                packetsOn -> Status.OK
                else -> Status.DEGRADED
            },
            "connections" to when {
                probe == null -> Status.UNKNOWN
                connections?.optBoolean("readable") != true -> Status.UNAVAILABLE
                connections.optBoolean("enabled") -> Status.OK
                else -> Status.OFF
            },
            "process.starts" to when {
                probe == null -> Status.UNKNOWN
                probe.optBoolean("processStarts") -> Status.OK
                else -> Status.UNAVAILABLE
            },
            "dns" to when {
                domains == null -> Status.UNKNOWN
                !domains.recording -> Status.OFF
                domains.paused || domains.waitingForNetwork -> Status.DEGRADED
                domains.running -> Status.OK
                else -> Status.UNAVAILABLE
            }
        )
        return Report(ITEMS.map { Item(it, statuses[it] ?: Status.UNKNOWN) })
    }
}