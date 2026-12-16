// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading `dumpsys package`: what an app asked for, what it holds, and how its user state reads. */
class PackageDumpTest {
    private val dump = """
        Packages:
          Package [com.example.app] (a1b2c3d4):
            userId=10123
            pkgFlags=[ HAS_CODE ALLOW_CLEAR_USER_DATA ]
            sharedUser=null
            codePath=/data/app/~~x/com.example.app-y
            firstInstallTime=2026-01-02 03:04:05
            requested permissions:
              android.permission.CAMERA
              android.permission.READ_CONTACTS
              android.permission.CAMERA
            install permissions:
              android.permission.INTERNET: granted=true
            User 0: ceDataInode=1 installed=true hidden=false suspended=true enabled=0
              runtime permissions:
                android.permission.CAMERA: granted=true, flags=[ USER_SET ]
              suspendingPackage=<0>com.android.shell
            User 10: ceDataInode=2 installed=false hidden=false suspended=false enabled=0
          Package [com.other.app] (e5f6):
            userId=10124
            User 0: ceDataInode=3 installed=true hidden=false suspended=false enabled=3
    """.trimIndent() + "\n"

    @Test fun thePermissionsAnAppHoldsAreReadForItsUser() {
        val permissions = checkNotNull(PackageDump.permissions(dump, "com.example.app", 10_123, 0))
        // The list is what it asked for, once each, and the grants are what is in effect.
        assertEquals(listOf("android.permission.CAMERA", "android.permission.READ_CONTACTS"), permissions.requested)
        assertEquals(setOf("android.permission.INTERNET"), permissions.installed.keys)
        assertEquals(setOf("USER_SET"), permissions.runtime.getValue("android.permission.CAMERA").flags)
        assertTrue(permissions.runtime.getValue("android.permission.CAMERA").allowed)
    }

    @Test fun aUserWithoutThePackageHasNoPermissionsToShow() {
        assertNull(PackageDump.permissions(dump, "com.example.app", 10_123, 10))
        assertNull(PackageDump.permissions(dump, "com.missing.app", 10_999, 0))
    }

    @Test fun installTimeFlagsAndTheUsersStateAreRead() {
        val parsed = PackageDump.parse(dump, user = 0)
        assertTrue(parsed.firstInstall.containsKey("com.example.app"))
        val entry = checkNotNull(parsed.packages["com.example.app"])
        assertEquals(10_123, entry.appId)
        assertEquals(true, entry.hasCode)
        assertEquals(false, entry.persistent)
        val state = checkNotNull(parsed.userStates["com.example.app"])
        assertTrue(state.installed)
        assertEquals(true, state.suspended)
        // Android names the suspender with the user in front on some builds.
        assertTrue(state.suspendedByShell)
        assertFalse(state.disabledByUser)
    }

    @Test fun anotherUsersStateIsNotTakenForOurs() {
        val parsed = PackageDump.parse(dump, user = 10)
        assertFalse(parsed.userStates.getValue("com.example.app").installed)
        assertFalse(parsed.userStates.containsKey("com.other.app"))
    }

    @Test fun aUserDisabledAppSaysSo() {
        val parsed = PackageDump.parse(dump, user = 0)
        assertEquals(3, parsed.userStates.getValue("com.other.app").enabled)
        assertTrue(parsed.userStates.getValue("com.other.app").disabledByUser)
    }

    @Test fun aRunningProcessOfThisUserIsSeen() {
        val processes = """
            ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)
              *APP* UID 10123 ProcessRecord{abc 4242:com.example.app/u0a123}
              *APP* UID 10200 ProcessRecord{def 4343:com.other.app/u0a200}
        """.trimIndent() + "\n"
        assertEquals(true, PackageDump.processRunning(processes, user = 0))
        assertEquals(false, PackageDump.processRunning(processes, user = 10))
    }

    @Test fun aDumpWithoutTheProcessSectionSaysNothing() {
        assertNull(PackageDump.processRunning("Packages:\n  Package [com.example.app] (a1):\n", user = 0))
    }
}
