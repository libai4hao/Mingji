// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.MonitorController.AppState
import com.libai4hao.mingji.MonitorController.ListedApp
import com.libai4hao.mingji.data.MingjiStore.UserAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Sorting an app list by time: which timestamp a list uses, and where an app without one goes. */
class AppListOrderTest {
    private val UID = 10_123
    private fun app(pkg: String, state: AppState? = AppState.ACTIVE, installed: Long? = null,
                    changed: Long? = null) =
        ListedApp(pkg, UID, state, installedAt = installed, stateChangedAt = changed)

    private fun named(list: List<ListedApp>) = list.map { it to it.pkg }

    @Test fun eachListReadsItsOwnTime() {
        val listed = app("a", installed = 10, changed = 20)
        assertEquals(10L, AppList.ALL.timeOf(listed))
        assertEquals(20L, AppList.DISABLED.timeOf(listed))
        assertEquals(20L, AppList.DELETED.timeOf(listed))
    }

    @Test fun newestFirstPutsUnknownTimesLast() {
        val ordered = named(listOf(app("old", installed = 10), app("unknown"), app("new", installed = 30)))
            .sortedWith(AppList.ALL.orderByTime(AppSort.NEWEST)).map { it.second }
        assertEquals(listOf("new", "old", "unknown"), ordered)
    }

    @Test fun oldestFirstPutsUnknownTimesLast() {
        val ordered = named(listOf(app("unknown"), app("new", installed = 30), app("old", installed = 10)))
            .sortedWith(AppList.ALL.orderByTime(AppSort.OLDEST)).map { it.second }
        assertEquals(listOf("old", "new", "unknown"), ordered)
    }

    @Test fun aChangeTimeComesFromAVerifiedActionForThatApp() {
        val disable = UserAction(50, UID, "a", ManageAction.DISABLE.id)
        assertEquals(50L, recordedAppChangeTime(AppState.DISABLED, UID, null, disable))
        // An action recorded before the app was installed, or for another app, says nothing about it.
        assertNull(recordedAppChangeTime(AppState.DISABLED, UID, 60, disable))
        assertNull(recordedAppChangeTime(AppState.DISABLED, UID + 1, null, disable))
        assertNull(recordedAppChangeTime(AppState.ACTIVE, UID, null, disable))
    }

    @Test fun anUninstallTimeAlsoComesFromRemovingAPreinstalledApp() {
        val removed = UserAction(70, UID, "a", ManageAction.REMOVE.id)
        assertEquals(70L, recordedAppChangeTime(AppState.DELETED, UID, null, removed))
    }
}
