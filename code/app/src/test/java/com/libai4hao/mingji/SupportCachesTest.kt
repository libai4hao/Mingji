// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.LogEntry
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.PackageOwners
import com.libai4hao.mingji.data.SystemShare
import com.libai4hao.mingji.data.SystemSlot
import com.libai4hao.mingji.data.TimelineItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SupportCachesTest {
    @Test fun systemShareGivesTheSameExtrasForUnorderedEntries() {
        val key = AppKey(1, "com.example.app")
        val slot = SystemSlot(0L, 1_000L, key, "location", 10, 2)
        fun entry(t: Long, count: Int) = LogEntry(key, TimelineItem.AccessItem(
            MingjiStore.Access(t, t, "android:fine_location", 1, key.pkg, null, count, "fg", true, 0, false, "live"),
            "location", emptyList()
        ))
        val sorted = listOf(entry(100, 2), entry(300, 3))
        val unsorted = listOf(entry(300, 3), entry(100, 2))
        assertEquals(SystemShare.extras(sorted, listOf(slot), 0L, 1_000L),
            SystemShare.extras(unsorted, listOf(slot), 0L, 1_000L))
    }

    @Test fun packageOwnersReusesTheCombinedListWhileBothInputsStayTheSame() {
        val pm = RuntimeEnvironment.getApplication().packageManager
        val catalog = listOf("com.example.catalog")
        val owners = PackageOwners(pm, { uid -> if (uid == 12345) catalog else emptyList() }, clock = { 0L })
        val first = owners.packagesOf(12345)
        val second = owners.packagesOf(12345)
        assertSame(first, second)
        assertTrue(first.containsAll(catalog))
    }
}