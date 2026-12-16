// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.MonitorController.AppState
import com.libai4hao.mingji.MonitorController.ListedApp
import com.libai4hao.mingji.R

internal enum class AppSort(val label: Int) {
    NAME(R.string.apps_sort_name),
    NEWEST(R.string.apps_sort_newest),
    OLDEST(R.string.apps_sort_oldest)
}

internal enum class AppList(val label: Int, val timeLabel: Int, private val state: AppState?) {
    ALL(R.string.apps_filter_all, R.string.apps_installed_at, null),
    DISABLED(R.string.apps_filter_disabled, R.string.apps_disabled_at, AppState.DISABLED),
    DELETED(R.string.state_deleted, R.string.apps_deleted_at, AppState.DELETED);

    fun includes(app: ListedApp): Boolean = state == null || app.state == state

    fun timeOf(app: ListedApp): Long? = if (this == ALL) app.installedAt else app.stateChangedAt

    fun orderByTime(sort: AppSort): Comparator<Pair<ListedApp, String>> {
        val timeOrder = nullsLast(if (sort == AppSort.NEWEST) reverseOrder<Long>() else naturalOrder())
        return compareBy<Pair<ListedApp, String>, Long?>(timeOrder) { timeOf(it.first) }.then(appNameOrder)
    }
}

internal val appNameOrder = compareBy<Pair<ListedApp, String>>({ it.second.lowercase() }, { it.first.pkg })

/** Only the latest matching, verified action supplies a timestamp for the current state. */
internal fun recordedAppChangeTime(state: AppState, uid: Int, since: Long?, record: MingjiStore.UserAction?): Long? {
    if (record == null || record.uid != uid || record.t <= 0 || (since != null && record.t < since)) return null
    val matches = when (state) {
        AppState.DISABLED -> record.action == ManageAction.DISABLE.id || record.action == MingjiStore.PackageEvent.REFROZEN.id
        AppState.DELETED -> record.action == ManageAction.REMOVE.id || record.action == ManageAction.UNINSTALL.id
        else -> false
    }
    return record.t.takeIf { matches }
}
