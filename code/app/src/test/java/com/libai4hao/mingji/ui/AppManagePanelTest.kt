// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.ManageAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The confirmation's impact card says the same thing as the action it confirms. */
class AppManagePanelTest {
    @Test fun removingAPreinstalledAppForThisUserKeepsDataAndCanBeRestored() {
        assertEquals(
            ImpactCopy(R.string.impact_data_kept, R.string.impact_recovery_restore),
            impactCopy(ManageAction.REMOVE)
        )
    }

    @Test fun uninstallingAUserAppClearsDataAndNeedsAReinstall() {
        assertEquals(
            ImpactCopy(R.string.impact_data_cleared, R.string.impact_recovery_reinstall),
            impactCopy(ManageAction.UNINSTALL)
        )
    }

    @Test fun disablingKeepsDataAndCanBeReEnabledHere() {
        assertEquals(
            ImpactCopy(R.string.impact_data_kept, R.string.impact_recovery_disable),
            impactCopy(ManageAction.DISABLE)
        )
    }

    @Test fun removingForAllUsersClearsDataAndCannotBeUndoneHere() {
        assertEquals(
            ImpactCopy(R.string.impact_data_cleared, R.string.impact_recovery_none),
            impactCopy(ManageAction.REMOVE_SYSTEM)
        )
    }

    @Test fun undoActionsDoNotShowTheImpactCard() {
        listOf(ManageAction.ENABLE, ManageAction.UNSUSPEND, ManageAction.RESTORE, ManageAction.REINSTALL)
            .forEach { assertNull(it.name, impactCopy(it)) }
    }
}