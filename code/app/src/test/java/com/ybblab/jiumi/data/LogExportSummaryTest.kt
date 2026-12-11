// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.ybblab.jiumi.data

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

    private fun report(vararg apps: AppSummary) = Report(
        from = 0, groups = emptyList(), apps = apps.toList(),
        groupOf = mapOf("cat_contacts" to "group_personal"))

    private fun md(app: AppSummary = summary(), only: AppKey? = key, about: List<Pair<String, String>> = emptyList()) =
        LogExport.summary(report(app), 0, 60_000, { "微信" }, only = only, about = about)

    @Test
    fun aRecordOfOneAppNamesItAndCountsWhatTheRecordHolds() {
        val text = md(summary(accesses = 12, calls = 5, denied = 2, background = 3, destinations = 1,
            traffic = NetworkUsage.Traffic(rx = 4096, tx = 2048, background = 0)))

        assertTrue(text.startsWith("# Jiumi record summary"))
        assertTrue(text.contains("- App: 微信 (com.tencent.mm, uid 10350)"))
        assertTrue(text.contains("| 微信 | com.tencent.mm | 10350 | third_party | 12 | 5 | 2 | 3 | 1 | 2048 | 4096 | group_personal/cat_contacts |"))
    }

    @Test
    fun bytesTheSystemDidNotCountAreLeftEmptyRatherThanZero() {
        val text = md()

        assertTrue(text.contains("| 微信 | com.tencent.mm | 10350 | third_party | 0 | 0 | 0 | 0 | 0 |  |  | group_personal/cat_contacts |"))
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
}
