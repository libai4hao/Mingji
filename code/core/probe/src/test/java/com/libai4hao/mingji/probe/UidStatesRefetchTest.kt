// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the cached process list is read again: by age, and for an absent uid only after a pause. */
class UidStatesRefetchTest {
    @Test fun aKnownUidUsesTheCacheUntilItIsOld() {
        assertFalse(UidStates.refetchDue(now = 10_000, takenAt = 9_000, uidKnown = true, missRetryAt = 0))
    }

    @Test fun aKnownUidLooksAgainOnceTheCacheIsOld() {
        assertTrue(UidStates.refetchDue(now = 12_001, takenAt = 10_000, uidKnown = true, missRetryAt = 0))
    }

    @Test fun anAbsentUidWaitsOutItsRetryPause() {
        assertFalse(UidStates.refetchDue(now = 10_200, takenAt = 10_000, uidKnown = false, missRetryAt = 10_500))
    }

    @Test fun anAbsentUidLooksAgainAfterTheRetryPause() {
        assertTrue(UidStates.refetchDue(now = 10_500, takenAt = 10_000, uidKnown = false, missRetryAt = 10_500))
    }
}