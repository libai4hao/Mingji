// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.ybblab.jiumi.update

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a release manifest must say before any of it is trusted: the contract between the publishing
 * script and the app, checked with no network and no phone.
 */
class ReleaseManifestTest {
    private fun manifest(
        tag: String = "v0.7.2",
        version: String = "0.7.2",
        apk: String = "jiumi-0.7.2.apk",
        size: Long = 1_048_576L,
        sha: String = SHA,
        packageName: String = PACKAGE,
        en: String = "Notes",
        zh: String = "更新说明",
        pages: String = ""
    ): String {
        val pagesField = if (pages.isBlank()) "" else ", \"download_pages\": $pages"
        return """
        {
          "tag": "$tag",
          "version_name": "$version",
          "apk": "$apk",
          "size_bytes": $size,
          "sha256": "$sha",
          "package": "$packageName",
          "release_notes": { "en": "$en", "zh": "$zh" }$pagesField
        }
        """.trimIndent()
    }

    private fun parse(json: String = manifest(), current: String = "0.7.1") =
        ReleaseManifest.parse(json, REPOSITORY, PACKAGE, current)

    @Test fun aCompleteManifestIsAccepted() {
        val release = parse()
        assertEquals("v0.7.2", release.tag)
        assertEquals("0.7.2", release.versionName)
        assertEquals("jiumi-0.7.2.apk", release.apkName)
        assertEquals(1_048_576L, release.sizeBytes)
        assertEquals("https://github.com/$REPOSITORY/releases/download/v0.7.2/jiumi-0.7.2.apk", release.apkUrl)
        assertEquals("Notes", release.notes["en"])
        assertEquals("更新说明", release.notes["zh"])
    }

    @Test fun theDigestIsComparedInLowerCase() {
        assertEquals(SHA.lowercase(), parse(manifest(sha = SHA.uppercase())).sha256)
        assertEquals(SHA.lowercase(), parse(manifest()).sha256)
    }

    @Test fun aTagThatNamesAnotherVersionIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(tag = "v0.7.3")) }
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(tag = "0.7.2")) }
        // The version is bare: the tag carries the "v", so a second one is a mismatch.
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(tag = "v0.7.2", version = "v0.7.2")) }
        // Not SemVer, or padded with spaces, is not a version this app can compare.
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(tag = "v0.7", version = "0.7")) }
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(version = "0.7.2 ")) }
    }

    @Test fun aReleaseForAnotherPackageIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(packageName = "com.other.app")) }
        // The installed version is checked too: without one nothing can be compared.
        assertThrows(IllegalArgumentException::class.java) { parse(current = "0.7") }
    }

    @Test fun anApkMustBeAnAssetNameOfThatRelease() {
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(apk = "../../jiumi-0.7.2.apk")) }
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(apk = "jiumi-0.7.2.apk?raw=1")) }
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(apk = "release.json")) }
    }

    @Test fun anImplausibleSizeOrDigestIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(size = 0L)) }
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(sha = SHA.take(63))) }
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(sha = SHA.take(63) + "g")) }
    }

    @Test fun bothLanguagesNotesAreRequired() {
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(zh = "")) }
        assertThrows(IllegalArgumentException::class.java) { parse(manifest(en = "  ")) }
    }

    @Test fun aFieldLeftOutIsRejectedAsAWhole() {
        assertThrows(JSONException::class.java) {
            parse(manifest().replace(Regex("\"sha256\": \"[^\"]*\",?"), ""))
        }
    }

    @Test fun theManifestCarriesThePagesForAHandDownload() {
        val release = parse(manifest(pages = """[{"id":"lanzou","name":"蓝奏云","url":"https://libai4hao.lanzoub.com/ihcnW4jt5kve"}]"""))
        assertEquals(listOf("lanzou"), release.pages.map { it.id })
        assertEquals("libai4hao.lanzoub.com", release.pages.single().host)
    }

    @Test fun anUnusablePageIsLeftOutWithoutFailingTheManifest() {
        val release = parse(manifest(pages = """[{"id":"lanzou","name":"蓝奏云","url":"http://old.example/a"},"""
            + """{"id":"ok","name":"备用","url":"https://ok.example/a"}]"""))
        assertEquals(listOf("ok"), release.pages.map { it.id })
    }

    @Test fun aManifestWithoutPagesStillParses() {
        assertTrue(parse().pages.isEmpty())
    }

    @Test fun notesFallBackToEnglish() {        val release = parse()
        assertEquals("更新说明", release.notesFor("zh-CN"))
        assertEquals("更新说明", release.notesFor("zh-Hans-CN"))
        assertEquals("Notes", release.notesFor("en-US"))
        assertEquals("Notes", release.notesFor("de-DE"))
    }

    private companion object {
        const val REPOSITORY = "owner/repo"
        const val PACKAGE = "com.ybblab.jiumi"
        const val SHA = "3f786850e387550fdab836ed7e6dc881de23001b3f0b1f4c8e6a5e5f0e1d2c3b"
    }
}
