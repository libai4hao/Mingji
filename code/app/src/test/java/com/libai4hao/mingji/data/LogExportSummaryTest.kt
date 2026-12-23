// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogExportSummaryTest {
    private val key = AppKey(10_350, "com.tencent.mm")

    private fun summary(
        accesses: Int = 0, calls: Int = 0, denied: Int = 0, background: Int = 0, destinations: Int = 0,
        traffic: NetworkUsage.Traffic? = null) = AppSummary(
        key = key, accesses = accesses, calls = calls, categories = listOf("cat_contacts"), last = 0,
        background = background, denied = denied, destinations = destinations, traffic = traffic)

    private fun report(vararg apps: AppSummary, timeline: List<LogEntry> = emptyList()) = Report(
        from = 0, groups = emptyList(), apps = apps.toList(), timeline = timeline,
        groupOf = mapOf("cat_contacts" to "group_personal"))

    private fun md(app: AppSummary = summary(), only: AppKey? = key, about: List<Pair<String, String>> = emptyList(),
                   timeline: List<LogEntry> = emptyList(), starts: List<MingjiStore.ProcessStart> = emptyList()) =
        LogExport.summary(report(app, timeline = timeline), 0, 60_000, { "微信" }, only = only, about = about,
            starts = starts)

    private fun start(t: Long, process: String = "com.tencent.mm", reason: String = "provider",
                      component: String = "com.tencent.mm/.S") =
        MingjiStore.ProcessStart(t, pid = 1, uid = 10_350, process = process, reason = reason, component = component)

    private fun access(t: Long, category: String, count: Int = 1, denied: Boolean = false) = TimelineItem.AccessItem(
        MingjiStore.Access(t, t, "android:read_contacts", 10_350, "com.tencent.mm", null, count, "fg", true,
            if (denied) 1 else 0, false, "appops"), category)

    @Test
    fun aRecordOfOneAppNamesItAndCountsWhatTheRecordHolds() {
        val text = md(summary(accesses = 12, calls = 5, denied = 2, background = 3, destinations = 1,
            traffic = NetworkUsage.Traffic(rx = 4096, tx = 2048, background = 0)))

        assertTrue(text.startsWith("# Mingji record summary"))
        assertTrue(text.contains("- App: 微信 (com.tencent.mm, uid 10350)"))
        assertTrue(text.contains("| 微信 | com.tencent.mm | 10350 | third_party | 12 | 5 | 2 | 3 | 0 | 1 | 2048 | 4096 | group_personal/cat_contacts |"))
    }

    @Test
    fun bytesTheSystemDidNotCountAreLeftEmptyRatherThanZero() {
        val text = md()

        assertTrue(text.contains("| 微信 | com.tencent.mm | 10350 | third_party | 0 | 0 | 0 | 0 | 0 | 0 |  |  | group_personal/cat_contacts |"))
    }

    @Test
    fun theAppProfileIsListedApartFromTheRecord() {
        val text = md(about = listOf("version" to "8.0.80 (3220)", "target_sdk" to "34"))

        assertTrue(text.contains("## App profile"))
        assertTrue(text.contains("As the phone reports it, not a record of what the app did."))
        assertTrue(text.contains("- version: 8.0.80 (3220)"))
        assertTrue(text.contains("- target_sdk: 34"))
    }

    @Test
    fun aWholePhoneRecordHasNoAppLineAndNoProfile() {
        val text = md(only = null)

        assertTrue(!text.contains("- App: "))
        assertTrue(!text.contains("## App profile"))
    }

    @Test
    fun anExportFromTheBeginningSaysHowFarItReachesInsteadOfANullStart() {
        val text = md()

        assertTrue(!text.contains("null"))
        assertTrue(text.contains("- Window: every record kept, up to "))
    }

    @Test
    fun aNameWithAPipeIsEscapedSoTheTableKeepsItsColumns() {
        val text = LogExport.summary(report(summary()), 0, 60_000, { "微信|Beta" }, only = key)

        assertTrue(text.contains("| 微信\\|Beta | com.tencent.mm |"))
    }

    @Test
    fun aKindWithAPipeIsEscapedSoTheTableKeepsItsColumns() {
        val text = LogExport.summary(
            Report(from = 0, groups = emptyList(), apps = listOf(summary()),
                timeline = listOf(LogEntry(key, access(1_000, "cat|contacts"))),
                groupOf = mapOf("cat|contacts" to "group|personal")),
            0, 60_000, { "微信" }, only = key)

        assertTrue(text.contains("| group\\|personal | cat\\|contacts | 1 | 0 |"))
    }

    @Test
    fun aReasonWithAPipeOrALineBreakIsEscapedSoTheStartsTableKeepsItsColumns() {
        val text = LogExport.summary(report(summary()), 0, 60_000, { "微信|Beta" }, only = key,
            starts = listOf(start(1_000, reason = "broadcast|x", component = "com.tencent.mm/.B\ny")))

        assertTrue(text.contains("| 微信\\|Beta | broadcast\\|x | com.tencent.mm/.B y | 1 |"))
    }

    @Test
    fun theAboutLinesCarryTheFiguresTheSystemReports() {
        val profile = AppProfile(
            pkg = "com.tencent.mm", versionName = "8.0.80", versionCode = 3220, targetSdk = 34, minSdk = 24,
            installedAt = 1_000, updatedAt = 2_000, apkBytes = 300_000_000, splits = 2, sharedUserId = null,
            sharedUidPeers = emptyList(), cleartextTraffic = true, debuggable = false, signers = listOf("AA:BB"),
            sameSigner = emptyList(), nativeLibraries = listOf("arm64-v8a/liba.so"), requestedPermissions = emptyList(),
            components = listOf(AppProfile.Component(AppProfile.Kind.SERVICE, ".S", exported = false, enabled = true)))

        val lines = LogExport.about(profile).toMap()

        assertEquals("8.0.80 (3220)", lines["version"])
        assertEquals("34", lines["target_sdk"])
        assertEquals("300000000", lines["apk_bytes"])
        assertEquals("2", lines["splits"])
        assertEquals("AA:BB", lines["signing_sha256"])
        assertEquals("1", lines["native_libraries"])
        assertEquals("1", lines["components"])
        assertEquals(false, lines.containsKey("shared_user_id"))
    }

    @Test
    fun anAppTheSystemCouldNotReadStillGetsTheRecord() {
        val text = md(about = LogExport.about(null))

        assertTrue(text.contains("| 微信 | com.tencent.mm |"))
        assertTrue(!text.contains("## App profile"))
    }

    @Test
    fun theStartsTableCountsThemPerAppAndNamesTheReason() {
        val text = md(starts = listOf(start(1_000), start(2_000),
            start(3_000, reason = "broadcast", component = "com.tencent.mm/.B")))

        assertTrue(text.contains("## Process starts by reason"))
        assertTrue(text.contains("| 微信 | provider | com.tencent.mm/.S | 2 |"))
        assertTrue(text.contains("| 微信 | broadcast | com.tencent.mm/.B | 1 |"))
        assertTrue(text.indexOf("| 2 |") < text.indexOf("| 1 |"))
    }

    @Test
    fun aStartTheSystemDidNotExplainIsListedWithADash() {
        val text = md(starts = listOf(start(1_000, reason = "", component = "")))

        assertTrue(text.contains("| 微信 | - | - | 1 |"))
    }

    @Test
    fun theStartsColumnCountsWhatTheTableThenLists() {
        val text = md(summary(accesses = 1), starts = listOf(start(1_000), start(2_000), start(3_000)))

        assertTrue(text.contains("| 1 | 0 | 0 | 0 | 3 |"))
    }

    @Test
    fun noStartsNoTable() {
        assertTrue(!md().contains("## Process starts by reason"))
    }

    @Test
    fun theSummarySaysHowFirmlyEachPartOfTheRecordStands() {
        val text = md(summary(accesses = 3))

        assertTrue(text.contains("## How these numbers were seen"))
        assertTrue(text.contains("| raw/accesses.csv | reported |"))
        assertTrue(text.contains("| raw/connections.csv | inferred |"))
        assertTrue(text.contains("| overview counts | partial |"))
        assertTrue(text.contains("Unobserved: the system keeps no signal, so the record cannot show it."))
    }

    @Test
    fun oneAppsExportSaysHowOftenItReadEachKindOfData() {
        val text = md(timeline = listOf(LogEntry(key, access(1_000, "cat_contacts", count = 3)),
            LogEntry(key, access(2_000, "cat_contacts", count = 2, denied = true)),
            LogEntry(key, access(3_000, "cat_location", count = 1))))

        assertTrue(text.contains("## Behavior by kind of data"))
        assertTrue(text.contains("| group_personal | cat_contacts | 3 | 2 | "))
        assertTrue(text.indexOf("cat_contacts") < text.indexOf("cat_location"))
    }

    @Test
    fun aWholePhoneRecordKeepsThePerAppTableAmountsOut() {
        val text = md(only = null, timeline = listOf(LogEntry(key, access(1_000, "cat_contacts"))),
            starts = listOf(start(1_000)))

        assertTrue(!text.contains("## Behavior by kind of data"))
        assertTrue(text.contains("## Process starts by reason"))
    }

    @Test
    fun theSummaryListsWhatThePhoneCouldSeeAtTheLatestCheck() {
        val report = Capability.Report(Capability.ITEMS.map { id ->
            Capability.Item(id, if (id == "trace.packets") Capability.Status.UNAVAILABLE else Capability.Status.OK)
        })
        val names = mapOf(
            "cap_trace_packets" to "Per-connection bytes", "capstatus_unavailable" to "Unavailable",
            "cap_access_noted" to "Access records", "capstatus_ok" to "Normal"
        )
        val section = LogExport.capabilitySection(report) { prefix, id -> names[prefix + id] }

        assertTrue(section.contains("## What this phone could see (latest snapshot)"))
        assertTrue(section.contains("| Per-connection bytes | Unavailable |"))
        assertTrue(section.contains("| Access records | Normal |"))
        // An id without a name of its own is shown as itself rather than dropped.
        assertTrue(section.contains("| dns |"))
    }

    @Test
    fun aRecordWithNoCapabilitySnapshotSaysSo() {
        val section = LogExport.capabilitySection(null) { _, _ -> null }

        assertTrue(section.contains("## What this phone could see (latest snapshot)"))
        assertTrue(section.contains("No capability snapshot was recorded"))
    }

    @Test
    fun theCapabilitySectionSitsBeforeTheTotalsTableAndAfterHowNumbersWereSeen() {
        val report = Capability.Report(Capability.ITEMS.map { Capability.Item(it, Capability.Status.OK) })
        val text = LogExport.summary(report(summary()), 0, 60_000, { "微信" }, only = key, about = emptyList(),
            starts = emptyList(), capability = LogExport.capabilitySection(report) { prefix, id -> "$prefix$id" })

        assertTrue(text.indexOf("## How these numbers were seen") < text.indexOf("## What this phone could see"))
        assertTrue(text.indexOf("## What this phone could see") < text.indexOf("| app | package | uid |"))
    }

    @Test
    fun theAfterChangeSectionShowsCountsAndOnlyGivesAVerdictWithCoverage() {
        val rule = EffectsRules.Rule(EffectsRules.Measure.ACCESS, false)
        val change = MingjiStore.UserAction(1_000L, 10_100, "a.b", "permissionOff", ok = true, result = "DONE",
            detail = "android.permission.CAMERA")
        val seen = AfterAction.Effect(AppKey(10_100, "a.b"), change, rule, "camera", AfterAction.Status.OBSERVED,
            AfterAction.Verdict.ABSENT, AfterAction.Tally(total = 12), AfterAction.Tally(), 86_400_000L, 172_800_000L, false)
        val thin = AfterAction.Effect(AppKey(10_100, "a.b"), change, rule, "camera", AfterAction.Status.NEED_MORE,
            AfterAction.Verdict.NONE, AfterAction.Tally(total = 12), AfterAction.Tally(total = 3), 86_400_000L, 3_600_000L, true)
        val section = LogExport.effectsSection(listOf(seen, thin), { "微信" }) { prefix, id -> prefix + id }

        assertTrue(section.contains("## What came after a change"))
        assertTrue(section.contains("| 微信 | manage_done_permissionOff | camera | not observed afterwards | 12 | 0 | 24 / 48 | - |"))
        assertTrue(section.contains("| need more coverage to say | 12 | 3 | 24 / 1 | partial:"))
        // Nothing in effect: no section at all.
        assertEquals("", LogExport.effectsSection(emptyList(), { "微信" }) { _, _ -> null })
    }
}
