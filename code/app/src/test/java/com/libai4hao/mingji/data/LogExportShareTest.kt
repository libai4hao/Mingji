// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.FakeMingjiStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class LogExportShareTest {
    private val t0 = 1_700_000_000_000L
    private val pkg = "com.example.chat"

    private class Entry(val name: String, val text: String)

    private fun zip(store: FakeMingjiStorage, diagnostics: Map<String, ByteArray>, mode: ExportMode,
                    only: AppKey? = null): List<Entry> {
        val out = ByteArrayOutputStream()
        LogExport(store, { it.pkg ?: "UID" }, { _, _ -> null }).writeZip(
            out, t0 - 1_000, t0 + 1_000, Report(t0, emptyList(), emptyList()), emptyList(), "README",
            diagnostics, only = only, profile = null, capability = null, effects = emptyList(), mode = mode
        )
        val entries = mutableListOf<Entry>()
        ZipInputStream(out.toByteArray().inputStream()).use { zin ->
            while (true) {
                val entry = zin.nextEntry ?: break
                entries += Entry(entry.name, zin.readBytes().toString(Charsets.UTF_8))
            }
        }
        return entries
    }

    private fun store(): FakeMingjiStorage = FakeMingjiStorage().apply {
        accessRows += MingjiStore.Access(t0, t0, "android:read_contacts", 10123, pkg, null, 2, "top", true, 0, false, "appops")
        connectionRows += MingjiStore.Connection(t0, t0, 10123, "tcp", "198.51.100.7", 443, 3, "bg", false, 10, 20, 5)
        lookupRows += MingjiStore.Lookup(t0, t0, 10123, "secret.example.com", 1, listOf("93.184.216.34"), 0, 2)
        userActionRows += MingjiStore.UserAction(t0, 10123, pkg, "permissionOff", ok = true, result = "DONE",
            identity = "shell", detail = "android.permission.CAMERA")
        expectationRows += MingjiStore.Expectation(pkg, "frequent", t0)
        noteRows += MingjiStore.UpdateNote(pkg, 12, 13, t0, listOf("android.permission.RECORD_AUDIO"), t0)
    }

    private val diagnostics = mapOf(
        "pairing.log" to "PORT 37000 loopback".toByteArray(),
        "monitor.txt" to "Redmi secret model".toByteArray(),
        "pairing-state.txt" to "state: PAIRED".toByteArray(),
        "monitor-summary.txt" to "running: true".toByteArray()
    )

    @Test
    fun theArchiveKeepsDomainsAddressesDetailAndRawDiagnostics() {
        val entries = zip(store(), diagnostics, ExportMode.ARCHIVE).associate { it.name to it.text }
        assertTrue(entries.getValue("raw/dns.csv").contains("secret.example.com"))
        assertTrue(entries.getValue("raw/dns.csv").contains("93.184.216.34"))
        assertTrue(entries.getValue("raw/connections.csv").contains("198.51.100.7"))
        assertTrue(entries.getValue("raw/user_actions.csv").contains("android.permission.CAMERA"))
        assertTrue(entries.getValue("diagnostics/pairing.log").contains("37000"))
        assertTrue(entries.containsKey("diagnostics/monitor.txt"))
    }

    @Test
    fun theShareableCopyCarriesNoneOfTheSensitiveValuesAnywhere() {
        val entries = zip(store(), diagnostics, ExportMode.SHAREABLE)
        val byName = entries.associate { it.name to it.text }
        val all = entries.joinToString("\n") { it.text }
        for (needle in listOf("secret.example.com", "93.184.216.34", "198.51.100.7", "android.permission.CAMERA",
            "37000", "Redmi", "loopback", "PORT")) {
            assertFalse("shareable copy leaked $needle", all.contains(needle))
        }
        assertFalse(byName.containsKey("diagnostics/pairing.log"))
        assertFalse(byName.containsKey("diagnostics/monitor.txt"))
        assertTrue(byName.containsKey("diagnostics/pairing-state.txt"))
        assertTrue(byName.containsKey("diagnostics/monitor-summary.txt"))
        // The counts, outcomes and non-identifying columns stay readable.
        assertTrue(byName.getValue("raw/dns.csv").contains("(redacted)"))
        assertTrue(byName.getValue("raw/connections.csv").contains("443"))
        assertTrue(byName.getValue("raw/user_actions.csv").contains("permissionOff"))
        assertTrue(byName.getValue("raw/accesses.csv").contains("read_contacts"))
        assertTrue(byName.containsKey("raw/expectations.csv"))
        assertTrue(byName.containsKey("raw/app_updates.csv"))
    }

    @Test
    fun dailyTotalsCarryTheSystemColumnsAndDayCoverageIsExported() {
        val day = DailyAgg.dayOf(t0)
        val store = store().apply {
            dailyRows += DailyAgg.Row(day, 10123, pkg, "contacts", 5, 0, 4, t0, systemCount = 4, systemBackground = 3)
            coverageRows += DayCoverage.Row(day, 3_600_000, 1_800_000, 0, 125_000, 1, 2, 3, t0)
        }
        for (mode in ExportMode.entries) {
            val byName = zip(store, emptyMap(), mode).associate { it.name to it.text }
            val counts = byName.getValue("raw/daily_counts.csv")
            assertTrue(counts.lines().first().endsWith("last_time,system_count,system_background"))
            val total = counts.lines().first { it.startsWith(day) }.split(",")
            assertEquals(listOf("5", "0", "4"), total.subList(4, 7))
            assertEquals(listOf("4", "3"), total.subList(8, 10))
            val coverage = byName.getValue("raw/day_coverage.csv")
            assertTrue(coverage.lines().first().endsWith("calls_gap_ms,trace_gaps,proc_gaps,lost_events,computed_at,rule_version"))
            val covered = coverage.lines().first { it.startsWith(day) }.split(",")
            assertEquals(listOf("3600000", "1800000", "0", "125000", "1", "2", "3"), covered.subList(1, 8))
            assertEquals("2", covered.last())
        }
    }

    @Test
    fun theUpdateSectionListsVersionsAndNewlyDeclaredPermissions() {
        val section = LogExport.updatesSection(listOf(MingjiStore.UpdateNote(pkg, 12, 13, t0, listOf("android.permission.RECORD_AUDIO"), t0))) { "微信" }
        assertTrue(section.contains("## App updates in this window"))
        assertTrue(section.contains("| 微信 | com.example.chat | 12 | 13 |"))
        assertTrue(section.contains("android.permission.RECORD_AUDIO"))
        assertEquals("", LogExport.updatesSection(emptyList()) { "微信" })
    }

    @Test
    fun expectationsAndUpdatesAreExportedInBothCopies() {
        for (mode in ExportMode.entries) {
            val byName = zip(store(), emptyMap(), mode).associate { it.name to it.text }
            assertEquals(1, byName.getValue("raw/expectations.csv").lines().count { it.contains("frequent") })
            assertTrue(byName.getValue("raw/app_updates.csv").contains("android.permission.RECORD_AUDIO"))
        }
    }

    @Test
    fun singleAppExportKeepsUpdateNotesAndExpectationsToThatApp() {
        val other = "com.example.other"
        val store = store().apply {
            noteRows += MingjiStore.UpdateNote(other, 1, 2, t0, listOf("android.permission.CAMERA"), t0)
            expectationRows += MingjiStore.Expectation(other, "frequent", t0)
        }
        val byName = zip(store, emptyMap(), ExportMode.ARCHIVE, only = AppKey(10123, pkg)).associate { it.name to it.text }
        assertTrue(byName.getValue("raw/app_updates.csv").contains(pkg))
        assertFalse(byName.getValue("raw/app_updates.csv").contains(other))
        assertTrue(byName.getValue("raw/expectations.csv").contains(pkg))
        assertFalse(byName.getValue("raw/expectations.csv").contains(other))
    }
}