// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** When several sources publish a manifest, the newest version wins, not the first one read. */
class UpdateSourceSelectionTest {
    private fun release(version: String) = ReleaseInfo(
        tag = "v$version",
        versionName = version,
        apkUrl = "https://example.com/app.apk",
        apkName = "app.apk",
        sizeBytes = 100,
        sha256 = "a".repeat(64),
        notes = emptyMap()
    )

    @Test fun pickNewestRelease_returnsTheNewestCandidate() {
        val oldest = "https://old" to release("1.0.0")
        val newest = "https://new" to release("1.2.0")
        val middle = "https://mid" to release("1.1.0")
        val picked = pickNewestRelease(listOf(oldest, middle, newest))
        assertEquals("1.2.0", picked?.second?.versionName)
        assertEquals("https://new", picked?.first)
    }

    @Test fun pickNewestRelease_singleCandidate() {
        val only = "https://only" to release("2.0.0")
        assertEquals("https://only", pickNewestRelease(listOf(only))?.first)
    }

    @Test fun pickNewestRelease_emptyReturnsNull() {
        assertNull(pickNewestRelease(emptyList()))
    }

    @Test fun staleUpdateFiles_keepsTheTarget() {
        val target = File("updates/app.apk")
        val staleA = File("updates/old.apk")
        val staleB = File("updates/notes.txt")
        val stale = staleUpdateFiles(listOf(target, staleA, staleB), target)
        assertEquals(setOf(staleA, staleB), stale.toSet())
    }

    @Test fun staleUpdateFiles_targetAbsentKeepsAll() {
        val target = File("updates/app.apk")
        val files = listOf(File("updates/old1.apk"), File("updates/old2.apk"))
        assertEquals(files.toSet(), staleUpdateFiles(files, target).toSet())
    }
}
