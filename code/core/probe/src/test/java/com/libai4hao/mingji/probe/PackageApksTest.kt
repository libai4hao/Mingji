// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The token an installation's APKs answer to, and what selecting one of them accepts. */
class PackageApksTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun write(vararg names: String): List<File> {
        val dir = folder.newFolder()
        return names.map { name -> File(dir, name).apply { writeText(name) } }
    }

    private fun set(files: List<File>, updated: Long = UPDATED): ApkSet =
        ApkSet(PKG, UID, INSTALLED, updated, 42L, files)

    private fun token(set: ApkSet): String = JSONObject(set.describe()).getString("token")

    @Test
    fun oneFileListAnswersTheSameTokenForTheSameInstallation() {
        val files = write("base.apk")
        assertEquals(token(set(files)), token(set(files)))
    }

    @Test
    fun anotherInstallationAnswersAnotherToken() {
        val files = write("base.apk")
        assertNotEquals(token(set(files, updated = UPDATED + 1)), token(set(files)))
    }

    @Test
    fun aFileThatChangedSinceTheListingAnswersAnotherToken() {
        val files = write("base.apk")
        val before = token(set(files))
        files.first().writeText("base.apk, grown")
        assertNotEquals(before, token(set(files)))
    }

    @Test
    fun theListedNameIsReturnedForItsIndexAndToken() {
        val set = set(write("base.apk", "split_config.arm64_v8a.apk"))
        assertEquals("base.apk", set.select(0, token(set)).name)
        assertEquals("split_config.arm64_v8a.apk", set.select(1, token(set)).name)
    }

    @Test
    fun anIndexOutOfRangeOrAnotherTokenIsRefused() {
        val set = set(write("base.apk"))
        assertNull(runCatching { set.select(1, token(set)) }.getOrNull())
        assertNull(runCatching { set.select(0, "not-the-token") }.getOrNull())
    }

    @Test
    fun theDescriptionNamesTheFilesAndTheirSizes() {
        val json = JSONObject(set(write("base.apk", "split.apk")).describe())
        val names = json.getJSONArray("names").let { array ->
            (0 until array.length()).map { index -> array.getString(index) }
        }
        assertEquals(listOf("base.apk", "split.apk"), names)
        assertEquals(names.size, json.getJSONArray("sizes").length())
        assertEquals(42L, json.getLong("versionCode"))
    }

    private companion object {
        const val PKG = "com.example.chat"
        const val UID = 10_123
        const val INSTALLED = 1_700_000_000_000L
        const val UPDATED = 1_700_000_100_000L
    }
}
