// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When domain recording is set up again on its own: after a restart or an update, and whenever the
 * app comes back to the screen.
 */
class DomainResumeTest {

    @Test fun aChoiceLeftOnIsSetUpAgain() {
        assertTrue(DomainResume.should(enabled = true, serviceActive = false, consentPending = false))
    }

    @Test fun aChoiceTurnedOffStaysOff() {
        assertFalse(DomainResume.should(enabled = false, serviceActive = false, consentPending = false))
    }

    @Test fun anActiveServiceIsNotStartedTwice() {
        assertFalse(DomainResume.should(enabled = true, serviceActive = true, consentPending = false))
    }

    @Test fun revokedConsentIsNotAskedForInTheBackground() {
        // The system's consent screen can only be shown in the app, so a boot or update waits.
        assertFalse(DomainResume.should(enabled = true, serviceActive = false, consentPending = true))
    }
}
