// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpectationTest {
    private val a = AppKey(10_100, "a.map")
    private val b = AppKey(10_101, "b.mail")
    private val uidOnly = AppKey(10_102, null)

    @Test
    fun aMarkedAppLeavesTheRaisedListAndIsKeptApartByPackage() {
        val raw = listOf(Attention("frequent", listOf(a, b, uidOnly)))
        val split = SplitAttention.of(raw, setOf("a.map" to "frequent"))

        assertEquals(listOf(Attention("frequent", listOf(b, uidOnly))), split.raised)
        assertEquals(listOf(Attention("frequent", listOf(a))), split.expected)
        // The raw list is not changed: records and rankings keep every app.
        assertEquals(3, raw.single().apps.size)
    }

    @Test
    fun anItemAllOfWhoseAppsAreMarkedLeavesTheRaisedListEntirely() {
        val split = SplitAttention.of(listOf(Attention("background", listOf(a)), Attention("frequent", listOf(a, b))),
            setOf("a.map" to "background", "a.map" to "frequent"))

        assertEquals(listOf(Attention("frequent", listOf(b))), split.raised)
        assertEquals(listOf("background" to listOf(a), "frequent" to listOf(a)).map { Attention(it.first, it.second) },
            split.expected)
        assertTrue(SplitAttention.of(listOf(Attention("background", listOf(a))), setOf("a.map" to "background")).raised.isEmpty())
    }

    @Test
    fun anotherItemOrAnotherPackageIsNeverMarked() {
        val split = SplitAttention.of(listOf(Attention("frequent", listOf(a, b))), setOf("a.map" to "background", "b.mail" to "background"))
        assertEquals(1, split.raised.size)
        assertTrue(split.expected.isEmpty())
    }

    @Test
    fun theActionIdTurnsCamelCaseIntoTheResourceName() {
        assertEquals("permission_off", com.libai4hao.mingji.ui.actionId("permissionOff"))
        assertEquals("bucket_restrict", com.libai4hao.mingji.ui.actionId("bucketRestrict"))
        assertEquals("disable", com.libai4hao.mingji.ui.actionId("disable"))
    }
}