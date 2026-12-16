// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import com.libai4hao.mingji.adb.AirModePairingManager.PairingState
import java.net.SocketTimeoutException

/*
 * The pairing manager owns sockets, notifications and coroutines, so its state machine cannot run on
 * the JVM. Its rules can: each function here is a plain decision over the inputs the manager already
 * has, called from exactly one place there, and changing nothing on its own.
 */

/** What [AirModePairingManager.reconnect] should do before it touches discovery. */
internal enum class ReconnectDecision {
    START,
    ALREADY_CONNECTED,
    CONNECTING,
    BUSY,
    NOT_PAIRED,
    WIFI_UNAVAILABLE
}

internal fun reconnectDecision(
    previouslyPaired: Boolean,
    shellReady: Boolean,
    state: PairingState,
    wifiAvailable: Boolean?,
    hasLocalAdbPort: Boolean
): ReconnectDecision = when {
    !previouslyPaired -> ReconnectDecision.NOT_PAIRED
    shellReady -> ReconnectDecision.ALREADY_CONNECTED
    state == PairingState.CONNECTING -> ReconnectDecision.CONNECTING
    state != PairingState.IDLE -> ReconnectDecision.BUSY
    // The local channel does not ride on Wi-Fi, so it keeps a reconnect possible without it.
    wifiAvailable == false && !hasLocalAdbPort -> ReconnectDecision.WIFI_UNAVAILABLE
    else -> ReconnectDecision.START
}

/** What a code typed into the pairing notification says about the attempt it belongs to. */
internal enum class PairingInputGate {
    STALE_SESSION,
    ALREADY_IN_PROGRESS,
    REJECTED_INPUT,
    RESTORED_SESSION,
    ACCEPTED
}

internal fun pairingInputGate(
    notificationInput: Boolean,
    sessionMatches: Boolean,
    queuedCodePresent: Boolean,
    state: PairingState,
    input: String?,
    previouslyPaired: Boolean
): PairingInputGate = when {
    !notificationInput || !sessionMatches -> PairingInputGate.STALE_SESSION
    queuedCodePresent || state in BUSY_PAIRING_STATES -> PairingInputGate.ALREADY_IN_PROGRESS
    pairingInputFailure(input) != null -> PairingInputGate.REJECTED_INPUT
    // A dialog was answered before the app ever paired: the answer itself starts the attempt.
    state == PairingState.IDLE && !previouslyPaired -> PairingInputGate.RESTORED_SESSION
    else -> PairingInputGate.ACCEPTED
}

/** Why a code from the notification cannot be used, or null when it can. */
internal fun pairingInputFailure(input: String?): AirPairingFailure? = when {
    input == null -> AirPairingFailure.NOTIFICATION_INPUT_MISSING
    !isPairingCode(input.trim()) -> AirPairingFailure.INVALID_PAIRING_CODE
    else -> null
}

private val BUSY_PAIRING_STATES =
    setOf(PairingState.PAIRING, PairingState.CONNECTING, PairingState.CONNECTED)

/** Leaving the in-app code pad ends a search it started, but not a code already submitted. */
internal fun stopsWithInAppPad(
    notificationInput: Boolean,
    queuedCodePresent: Boolean,
    state: PairingState
): Boolean = !notificationInput && !queuedCodePresent &&
    state in setOf(PairingState.DISCOVERING, PairingState.AWAITING_CODE)

/** How a completed pairing attempt ends. */
internal sealed interface PairingEnding {
    /** The system accepted the code. */
    object Accepted : PairingEnding

    /** The endpoint that was found answered, but not as a pairing service: search again. */
    object Rediscover : PairingEnding

    data class Failed(val failure: AirPairingFailure) : PairingEnding
}

internal fun pairingEnding(
    succeeded: Boolean,
    error: Throwable?,
    stage: String,
    rediscoverOnEndpointFailure: Boolean
): PairingEnding = when {
    succeeded -> PairingEnding.Accepted
    error is PairingEndpointException && rediscoverOnEndpointFailure -> PairingEnding.Rediscover
    error == null -> PairingEnding.Failed(AirPairingFailure.PAIRING_REJECTED)
    // A read that timed out is a timeout wherever it happened, the key included.
    error is SocketTimeoutException || error.cause is SocketTimeoutException ->
        PairingEnding.Failed(AirPairingFailure.PAIRING_TIMEOUT)
    stage == "local_key" || error is InvalidAdbPrivateKeyException ->
        PairingEnding.Failed(AirPairingFailure.PAIRING_KEY_UNAVAILABLE)
    stage == "tcp" -> PairingEnding.Failed(AirPairingFailure.PAIRING_CONNECTION_FAILED)
    else -> PairingEnding.Failed(AirPairingFailure.PAIRING_HANDSHAKE_FAILED)
}

/** How a connect attempt ends when no endpoint accepted the key. */
internal enum class ConnectEnding {
    PAIRING_REQUIRED,
    WIRELESS_DEBUGGING_OFF,
    ENDPOINTS_UNREACHABLE,
    ENDPOINT_NOT_FOUND
}

internal fun connectEnding(
    rejectedSource: String?,
    wirelessEnabled: Boolean?,
    turnedOn: Boolean,
    endpointFound: Boolean
): ConnectEnding = when {
    rejectedSource != null -> ConnectEnding.PAIRING_REQUIRED
    // Nothing was tried: wireless debugging was reported off and stayed off.
    wirelessEnabled == false && !turnedOn && !endpointFound -> ConnectEnding.WIRELESS_DEBUGGING_OFF
    endpointFound -> ConnectEnding.ENDPOINTS_UNREACHABLE
    else -> ConnectEnding.ENDPOINT_NOT_FOUND
}

/** Whether a callback still speaks for the attempt that is running, rather than an abandoned one. */
internal fun isCurrentAttempt(generation: Long, currentGeneration: Long, state: PairingState): Boolean =
    generation == currentGeneration && state == PairingState.CONNECTING
