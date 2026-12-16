// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Test

/** Both answers the special-access read parses are package names, one per line, with or without a prefix. */
class PackageLinesTest {
    @Test
    fun aQueryOpAnswerIsOneNamePerLine() {
        val lines = AppAccess.packageLines("com.a.overlay\ncom.b.overlay\n")

        assertEquals(listOf("com.a.overlay", "com.b.overlay"), lines)
    }

    @Test
    fun aPackageListAnswerDropsThePrefixAndWhatFollows() {
        val lines = AppAccess.packageLines("package:com.a.settings uid:10001\npackage:com.b.usage\n")

        assertEquals(listOf("com.a.settings", "com.b.usage"), lines)
    }

    @Test
    fun anEmptyAnswerIsNoApps() {
        assertEquals(emptyList<String>(), AppAccess.packageLines(""))
        assertEquals(emptyList<String>(), AppAccess.packageLines("\n\n"))
    }

    @Test
    fun aRepeatedNameIsListedOnce() {
        val lines = AppAccess.packageLines("com.a\ncom.a\n")

        assertEquals(listOf("com.a"), lines)
    }
}
