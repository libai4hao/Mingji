// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

/**
 * Whether the foreground service should be started again without asking the user: the choice was
 * left on, no service is active (including a service whose VPN tunnel is safely paused), and the
 * system's consent still stands. Asking for consent requires a screen shown while the app is open.
 */
internal object DomainResume {

    fun should(enabled: Boolean, serviceActive: Boolean, consentPending: Boolean): Boolean =
        enabled && !serviceActive && !consentPending
}
