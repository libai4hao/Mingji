// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AppProfileTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun onlyALibraryPathIsReadAsAnArchitectureAndAName() {
        assertEquals("arm64-v8a/libfoo.so", AppProfile.libraryEntry("lib/arm64-v8a/libfoo.so"))
        assertEquals("armeabi-v7a/libbar_baz.so", AppProfile.libraryEntry("lib/armeabi-v7a/libbar_baz.so"))
        assertNull(AppProfile.libraryEntry("assets/libfoo.so"))
        assertNull(AppProfile.libraryEntry("lib/arm64-v8a/sub/libfoo.so"))
        assertNull(AppProfile.libraryEntry("lib/libfoo.so"))
        assertNull(AppProfile.libraryEntry("lib/arm64-v8a/libfoo.txt"))
    }

    @Test
    fun theLibrariesOfEverySplitAreListedSortedAndWithoutDuplicates() {
        val base = folder.newFile("base.apk")
        val split = folder.newFile("split_config.arm64_v8a.apk")
        for ((file, names) in listOf(
            base to listOf("lib/arm64-v8a/libz.so", "lib/arm64-v8a/liba.so", "classes.dex"),
            split to listOf("lib/arm64-v8a/liba.so", "lib/armeabi-v7a/libm.so")
        )) {
            ZipOutputStream(file.outputStream()).use { zip ->
                names.forEach { name -> zip.putNextEntry(ZipEntry(name)); zip.closeEntry() }
            }
        }

        assertEquals(listOf("arm64-v8a/liba.so", "arm64-v8a/libz.so", "armeabi-v7a/libm.so"),
            AppProfile.nativeLibraries(listOf(base.path, split.path), null))
    }

    @Test
    fun theExtractedCopiesStandInWhenTheApksCannotBeOpened() {
        val dir = folder.newFolder("lib", "arm64")
        File(dir, "libfoo.so").writeText("")
        File(dir, "notes.txt").writeText("")

        assertEquals(listOf("arm64/libfoo.so"), AppProfile.nativeLibraries(listOf("/missing/base.apk"), dir.path))
        assertNull(AppProfile.nativeLibraries(listOf("/missing/base.apk"), null))
    }
}
