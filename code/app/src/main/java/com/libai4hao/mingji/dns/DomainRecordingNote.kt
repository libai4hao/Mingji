// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

/** Which note the settings row shows under "Record domains", in priority order. */
internal enum class DomainRecordingNote {
    REFUSED, OTHER_VPN, PRIVATE_DNS_PAUSED, WAITING_NETWORK, FAILED, STOPPED, DEFAULT
}

internal fun domainRecordingNote(
    refused: Boolean,
    enabled: Boolean,
    running: Boolean,
    failed: Boolean,
    privateDnsPaused: Boolean,
    waitingForNetwork: Boolean,
    vpnPresent: Boolean
): DomainRecordingNote = when {
    refused -> DomainRecordingNote.REFUSED
    // Not this app's own VPN: another app's holds the phone's one VPN slot.
    !running && vpnPresent -> DomainRecordingNote.OTHER_VPN
    enabled && privateDnsPaused -> DomainRecordingNote.PRIVATE_DNS_PAUSED
    enabled && waitingForNetwork -> DomainRecordingNote.WAITING_NETWORK
    enabled && !running && failed -> DomainRecordingNote.FAILED
    enabled && !running -> DomainRecordingNote.STOPPED
    else -> DomainRecordingNote.DEFAULT
}