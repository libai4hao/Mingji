// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Test

class ProbeTokensTest {
    @Test
    fun firstLaunchUsesOnlyTheFreshToken() {
        val launched = ProbeTokens.from(null, null).launched("fresh")
        assertEquals(listOf("fresh"), launched.candidates())
        assertEquals(ProbeTokens("fresh", "fresh"), launched.accepted("fresh"))
    }

    @Test
    fun aFailedLaunchKeepsThePreviousMonitorAccepted() {
        val active = ProbeTokens.from("old", "old")
        val pending = active.launched("fresh")
        assertEquals(listOf("fresh", "old"), pending.candidates())
        // The old monitor answers because the new command never ran: keep the pending config token.
        val stillOld = pending.accepted("old")
        assertEquals(ProbeTokens("fresh", "old"), stillOld)
        assertEquals(listOf("fresh", "old"), stillOld.candidates())
        // Once the new monitor answers, the old token is dropped.
        val accepted = stillOld.accepted("fresh")
        assertEquals(ProbeTokens("fresh", "fresh"), accepted)
        assertEquals(listOf("fresh"), accepted.candidates())
    }

    @Test
    fun recordsWithoutAnActiveTokenKeepTheCurrentTokenUsable() {
        val migrated = ProbeTokens.from("legacy", null)
        assertEquals(listOf("legacy"), migrated.candidates())
        assertEquals(ProbeTokens("fresh", "legacy"), migrated.launched("fresh"))
    }
}
