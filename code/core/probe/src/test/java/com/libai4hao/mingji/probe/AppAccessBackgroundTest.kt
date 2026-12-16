// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Reading the battery-optimization whitelist and naming a standby bucket decides what the background
 * page offers and what it puts back.
 */
class AppAccessBackgroundTest {
    @Test fun aUsersExemptionIsToldFromThePhonesOwn() {
        val dump = "system,com.android.shell,2000\nuser,com.tencent.mm,10350\n"

        assertEquals(AppAccess.BATTERY_SYSTEM, AppAccess.batteryState(dump, "com.android.shell"))
        assertEquals(AppAccess.BATTERY_USER, AppAccess.batteryState(dump, "com.tencent.mm"))
        assertEquals(AppAccess.BATTERY_NONE, AppAccess.batteryState(dump, "com.other.app"))
    }

    @Test fun aSystemRowAnywhereMakesTheExemptionThePhones() {
        // Some builds list both a system and a user row; the phone's own list wins, and only it may change it.
        val dump = "user,com.tencent.mm,10350\nsystem,com.tencent.mm,10350\n"

        assertEquals(AppAccess.BATTERY_SYSTEM, AppAccess.batteryState(dump, "com.tencent.mm"))
    }

    @Test fun anEmptyOrOddDumpExemptsNobody() {
        assertEquals(AppAccess.BATTERY_NONE, AppAccess.batteryState("", "com.tencent.mm"))
        assertEquals(AppAccess.BATTERY_NONE, AppAccess.batteryState("no rows here\n", "com.tencent.mm"))
    }

    @Test fun aRecordedBucketIsNamedBackToTheSystem() {
        assertEquals("active", AppAccess.bucketName(10))
        assertEquals("working_set", AppAccess.bucketName(20))
        assertEquals("frequent", AppAccess.bucketName(30))
        assertEquals("rare", AppAccess.bucketName(40))
        // An unknown record restores the ordinary bucket rather than leaving the app restricted.
        assertEquals("active", AppAccess.bucketName(-1))
        assertEquals("active", AppAccess.bucketName(45))
    }
}
