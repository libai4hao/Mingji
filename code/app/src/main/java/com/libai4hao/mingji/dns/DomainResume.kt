// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

/**
 * Whether domain recording is set up again without asking the user: the choice was left on, nothing
 * is running now, and the system's consent still stands. The last part matters, because asking for
 * consent means showing a screen, which only happens when the user is in the app.
 */
internal object DomainResume {

    fun should(enabled: Boolean, running: Boolean, consentPending: Boolean): Boolean =
        enabled && !running && !consentPending
}
