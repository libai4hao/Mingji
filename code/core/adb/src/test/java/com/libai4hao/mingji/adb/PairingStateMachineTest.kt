// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import com.libai4hao.mingji.adb.AirModePairingManager.PairingState
import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pairing state machine's rules, away from the sockets they usually run on: when a reconnect may
 * start, when a code counts, when leaving the code pad cancels an attempt, why an attempt ended.
 */
class PairingStateMachineTest {
    // reconnect

    @Test
    fun anUnpairedPhoneCannotReconnect() {
        assertEquals(
            ReconnectDecision.NOT_PAIRED,
            reconnect(previouslyPaired = false, shellReady = false, state = PairingState.IDLE,
                wifiAvailable = true, hasLocalAdbPort = false)
        )
    }

    @Test
    fun aLiveShellIsAlreadyConnected() {
        assertEquals(
            ReconnectDecision.ALREADY_CONNECTED,
            reconnect(previouslyPaired = true, shellReady = true, state = PairingState.CONNECTED,
                wifiAvailable = false, hasLocalAdbPort = false)
        )
    }

    @Test
    fun anAttemptAlreadyRunningIsLeftAlone() {
        // Reconnecting mid-attempt must not reset Wi-Fi, so the running attempt answers instead.
        assertEquals(
            ReconnectDecision.CONNECTING,
            reconnect(previouslyPaired = true, shellReady = false, state = PairingState.CONNECTING,
                wifiAvailable = false, hasLocalAdbPort = false)
        )
    }

    @Test
    fun aShellStateWithoutALiveShellIsBusy() {
        assertEquals(
            ReconnectDecision.BUSY,
            reconnect(previouslyPaired = true, shellReady = false, state = PairingState.CONNECTED,
                wifiAvailable = true, hasLocalAdbPort = false)
        )
    }

    @Test
    fun pairingStatesAreBusyToo() {
        assertEquals(
            ReconnectDecision.BUSY,
            reconnect(previouslyPaired = true, shellReady = false, state = PairingState.DISCOVERING,
                wifiAvailable = true, hasLocalAdbPort = false)
        )
    }

    @Test
    fun noWifiWithoutALocalPortCannotReconnect() {
        assertEquals(
            ReconnectDecision.WIFI_UNAVAILABLE,
            reconnect(previouslyPaired = true, shellReady = false, state = PairingState.IDLE,
                wifiAvailable = false, hasLocalAdbPort = false)
        )
    }

    @Test
    fun theLocalPortReconnectsWithoutWifi() {
        assertEquals(
            ReconnectDecision.START,
            reconnect(previouslyPaired = true, shellReady = false, state = PairingState.IDLE,
                wifiAvailable = false, hasLocalAdbPort = true)
        )
    }

    @Test
    fun anUnknownTransportIsWorthAnAttempt() {
        // Nothing has reported Wi-Fi either way at process startup; only a known absence blocks.
        assertEquals(
            ReconnectDecision.START,
            reconnect(previouslyPaired = true, shellReady = false, state = PairingState.IDLE,
                wifiAvailable = null, hasLocalAdbPort = false)
        )
    }

    // codes from the pairing notification

    @Test
    fun aCodeForAnotherSessionIsStale() {
        assertEquals(
            PairingInputGate.STALE_SESSION,
            gate(notificationInput = true, sessionMatches = false, queuedCodePresent = false,
                state = PairingState.AWAITING_CODE, input = "123456", previouslyPaired = false)
        )
    }

    @Test
    fun anInAppCodePadNeverReadsNotificationInput() {
        assertEquals(
            PairingInputGate.STALE_SESSION,
            gate(notificationInput = false, sessionMatches = true, queuedCodePresent = false,
                state = PairingState.AWAITING_CODE, input = "123456", previouslyPaired = false)
        )
    }

    @Test
    fun aCodeAlreadyQueuedIsNotTakenTwice() {
        assertEquals(
            PairingInputGate.ALREADY_IN_PROGRESS,
            gate(notificationInput = true, sessionMatches = true, queuedCodePresent = true,
                state = PairingState.DISCOVERING, input = "123456", previouslyPaired = false)
        )
    }

    @Test
    fun pairingAndLaterStatesIgnoreNewCodes() {
        for (state in listOf(PairingState.PAIRING, PairingState.CONNECTING, PairingState.CONNECTED)) {
            assertEquals(
                PairingInputGate.ALREADY_IN_PROGRESS,
                gate(notificationInput = true, sessionMatches = true, queuedCodePresent = false,
                    state = state, input = "123456", previouslyPaired = true)
            )
        }
    }

    @Test
    fun aMissingFieldIsReportedAsMissing() {
        assertEquals(
            PairingInputGate.REJECTED_INPUT,
            gate(notificationInput = true, sessionMatches = true, queuedCodePresent = false,
                state = PairingState.AWAITING_CODE, input = null, previouslyPaired = false)
        )
        assertEquals(AirPairingFailure.NOTIFICATION_INPUT_MISSING, pairingInputFailure(null))
    }

    @Test
    fun aCodeThatIsNotSixDigitsIsRejected() {
        assertEquals(
            PairingInputGate.REJECTED_INPUT,
            gate(notificationInput = true, sessionMatches = true, queuedCodePresent = false,
                state = PairingState.AWAITING_CODE, input = "12345", previouslyPaired = false)
        )
        assertEquals(AirPairingFailure.INVALID_PAIRING_CODE, pairingInputFailure("12345"))
        assertEquals(AirPairingFailure.INVALID_PAIRING_CODE, pairingInputFailure(""))
    }

    @Test
    fun surroundingSpacesDoNotChangeACode() {
        assertEquals(PairingInputGate.ACCEPTED,
            gate(notificationInput = true, sessionMatches = true, queuedCodePresent = false,
                state = PairingState.AWAITING_CODE, input = " 123456 ", previouslyPaired = false))
        assertNull(pairingInputFailure(" 123456 "))
    }

    @Test
    fun anAnswerFromIdleBeforeAnyPairingRestoresTheSession() {
        assertEquals(
            PairingInputGate.RESTORED_SESSION,
            gate(notificationInput = true, sessionMatches = true, queuedCodePresent = false,
                state = PairingState.IDLE, input = "123456", previouslyPaired = false)
        )
    }

    @Test
    fun anAnswerFromIdleOnAPairedPhoneIsAcceptedHere() {
        // The state rules refuse it later; this gate only decides who may speak.
        assertEquals(
            PairingInputGate.ACCEPTED,
            gate(notificationInput = true, sessionMatches = true, queuedCodePresent = false,
                state = PairingState.IDLE, input = "123456", previouslyPaired = true)
        )
    }

    // leaving the in-app code pad

    @Test
    fun leavingTheCodePadEndsASearchItStarted() {
        assertTrue(stopsWithInAppPad(notificationInput = false, queuedCodePresent = false, state = PairingState.DISCOVERING))
        assertTrue(stopsWithInAppPad(notificationInput = false, queuedCodePresent = false, state = PairingState.AWAITING_CODE))
    }

    @Test
    fun leavingTheCodePadKeepsASubmittedCode() {
        assertFalse(stopsWithInAppPad(notificationInput = false, queuedCodePresent = true, state = PairingState.PAIRING))
        assertFalse(stopsWithInAppPad(notificationInput = false, queuedCodePresent = true, state = PairingState.DISCOVERING))
    }

    @Test
    fun leavingTheCodePadDoesNotEndNotificationPairing() {
        assertFalse(stopsWithInAppPad(notificationInput = true, queuedCodePresent = false, state = PairingState.AWAITING_CODE))
    }

    // how a pairing attempt ends

    @Test
    fun anAcceptedCodeEndsTheAttemptWell() {
        assertEquals(PairingEnding.Accepted, pairingEnding(succeeded = true, error = null, stage = "handshake", rediscoverOnEndpointFailure = true))
    }

    @Test
    fun aDiscoveredEndpointThatIsNotAPairingServiceIsRediscovered() {
        assertEquals(
            PairingEnding.Rediscover,
            pairingEnding(succeeded = false, error = PairingEndpointException(IOException("closed")), stage = "tcp", rediscoverOnEndpointFailure = true)
        )
    }

    @Test
    fun anEndpointFailureWithoutRediscoveryFallsBackToItsStage() {
        assertEquals(
            PairingEnding.Failed(AirPairingFailure.PAIRING_CONNECTION_FAILED),
            pairingEnding(succeeded = false, error = PairingEndpointException(IOException("closed")), stage = "tcp", rediscoverOnEndpointFailure = false)
        )
    }

    @Test
    fun aReadThatTimedOutIsAlwaysATimeout() {
        assertEquals(
            PairingEnding.Failed(AirPairingFailure.PAIRING_TIMEOUT),
            pairingEnding(succeeded = false, error = SocketTimeoutException("read"), stage = "local_key", rediscoverOnEndpointFailure = true)
        )
        assertEquals(
            PairingEnding.Failed(AirPairingFailure.PAIRING_TIMEOUT),
            pairingEnding(succeeded = false, error = IOException("wrapped", SocketTimeoutException("read")), stage = "handshake", rediscoverOnEndpointFailure = true)
        )
    }

    @Test
    fun anUnusableKeyOutranksTheStage() {
        assertEquals(
            PairingEnding.Failed(AirPairingFailure.PAIRING_KEY_UNAVAILABLE),
            pairingEnding(succeeded = false, error = InvalidAdbPrivateKeyException("load"), stage = "tcp", rediscoverOnEndpointFailure = false)
        )
    }

    @Test
    fun aFailureWhileLoadingTheKeyNamesTheKey() {
        assertEquals(
            PairingEnding.Failed(AirPairingFailure.PAIRING_KEY_UNAVAILABLE),
            pairingEnding(succeeded = false, error = IOException("io"), stage = "local_key", rediscoverOnEndpointFailure = false)
        )
    }

    @Test
    fun noResultAtAllIsARejection() {
        assertEquals(
            PairingEnding.Failed(AirPairingFailure.PAIRING_REJECTED),
            pairingEnding(succeeded = false, error = null, stage = "handshake", rediscoverOnEndpointFailure = true)
        )
    }

    @Test
    fun anythingElseIsAHandshakeFailure() {
        assertEquals(
            PairingEnding.Failed(AirPairingFailure.PAIRING_HANDSHAKE_FAILED),
            pairingEnding(succeeded = false, error = IOException("peer reset"), stage = "handshake", rediscoverOnEndpointFailure = true)
        )
    }

    // how a connect attempt ends

    @Test
    fun aRejectedKeyAsksForPairingAgain() {
        assertEquals(
            ConnectEnding.PAIRING_REQUIRED,
            connectEnding(rejectedSource = "mdns_lan", wirelessEnabled = false, turnedOn = false, endpointFound = true)
        )
    }

    @Test
    fun aListenerThatNeverAnnouncedItselfMeansWirelessDebuggingIsOff() {
        assertEquals(
            ConnectEnding.WIRELESS_DEBUGGING_OFF,
            connectEnding(rejectedSource = null, wirelessEnabled = false, turnedOn = false, endpointFound = false)
        )
    }

    @Test
    fun aSwitchTurnedOnDuringTheAttemptIsNotReportedOff() {
        assertEquals(
            ConnectEnding.ENDPOINT_NOT_FOUND,
            connectEnding(rejectedSource = null, wirelessEnabled = false, turnedOn = true, endpointFound = false)
        )
    }

    @Test
    fun anUnknownSwitchAndSilenceMeansNoEndpoint() {
        assertEquals(
            ConnectEnding.ENDPOINT_NOT_FOUND,
            connectEnding(rejectedSource = null, wirelessEnabled = null, turnedOn = false, endpointFound = false)
        )
    }

    @Test
    fun anAnnouncedEndpointThatWouldNotTakeTheKeyIsUnreachable() {
        assertEquals(
            ConnectEnding.ENDPOINTS_UNREACHABLE,
            connectEnding(rejectedSource = null, wirelessEnabled = true, turnedOn = false, endpointFound = true)
        )
    }

    // abandoned attempts

    @Test
    fun onlyTheRunningAttemptSpeaksForItself() {
        assertTrue(isCurrentAttempt(generation = 7, currentGeneration = 7, state = PairingState.CONNECTING))
        assertFalse(isCurrentAttempt(generation = 6, currentGeneration = 7, state = PairingState.CONNECTING))
        // A stop bumps the generation and leaves CONNECTING; either alone is enough to ignore it.
        assertFalse(isCurrentAttempt(generation = 7, currentGeneration = 7, state = PairingState.IDLE))
    }

    private fun reconnect(
        previouslyPaired: Boolean,
        shellReady: Boolean,
        state: PairingState,
        wifiAvailable: Boolean?,
        hasLocalAdbPort: Boolean
    ) = reconnectDecision(previouslyPaired, shellReady, state, wifiAvailable, hasLocalAdbPort)

    private fun gate(
        notificationInput: Boolean,
        sessionMatches: Boolean,
        queuedCodePresent: Boolean,
        state: PairingState,
        input: String?,
        previouslyPaired: Boolean
    ) = pairingInputGate(notificationInput, sessionMatches, queuedCodePresent, state, input, previouslyPaired)
}
