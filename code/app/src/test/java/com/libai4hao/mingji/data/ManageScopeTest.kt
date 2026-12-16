// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What a change is recorded as. A whole-phone removal the phone narrowed to one user must not be read
 * back later as the change the whole phone saw: the restore entry and the page both hang on it.
 */
class ManageScopeTest {
    @Test
    fun wholePhoneRemovalNarrowedToOneUserIsRecordedAsThisUsers() {
        assertEquals(
            ManageAction.REMOVE.id,
            Management.recordedAction(ManageAction.REMOVE_SYSTEM, Management.SCOPE_USER)
        )
    }

    @Test
    fun wholePhoneRemovalThatReachedTheWholePhoneIsRecordedAsItself() {
        assertEquals(
            ManageAction.REMOVE_SYSTEM.id,
            Management.recordedAction(ManageAction.REMOVE_SYSTEM, null)
        )
    }

    @Test
    fun anotherActionKeepsItsOwnRecordWhateverTheScopeSays() {
        assertEquals(
            ManageAction.DISABLE.id,
            Management.recordedAction(ManageAction.DISABLE, Management.SCOPE_USER)
        )
        assertEquals(
            ManageAction.REMOVE.id,
            Management.recordedAction(ManageAction.REMOVE, Management.SCOPE_USER)
        )
    }

    @Test
    fun scopeAndIdentityAreRecordedForTheAuditLog() {
        assertEquals(Management.SCOPE_USER, Management.recordedScope(ManageAction.DISABLE, null))
        assertEquals(Management.SCOPE_USER, Management.recordedScope(ManageAction.REMOVE_SYSTEM, Management.SCOPE_USER))
        assertEquals(Management.SCOPE_PHONE, Management.recordedScope(ManageAction.REMOVE_SYSTEM, null))
        assertEquals(Management.IDENTITY_ROOT, Management.recordedIdentity(root = true))
        assertEquals(Management.IDENTITY_SHELL, Management.recordedIdentity(root = false))
    }
}
