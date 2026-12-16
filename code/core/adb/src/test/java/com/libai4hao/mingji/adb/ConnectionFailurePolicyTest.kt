// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import javax.net.ssl.SSLException

/** A rejected key is told apart from an unreachable endpoint, and TLS alerts are read by name. */
class ConnectionFailurePolicyTest {
    @Test fun anUnreachedEndpointIsNamedApartFromAMissingOne() {
        assertEquals(AirPairingFailure.ADB_ENDPOINT_UNREACHABLE, AirAdbConnectionFailurePolicy.endpointFailure(true))
        assertEquals(AirPairingFailure.ADB_ENDPOINT_NOT_FOUND, AirAdbConnectionFailurePolicy.endpointFailure(false))
    }

    @Test fun aJSSECertificateAlertIsAnAuthorizationRejection() {
        assertTrue(rejection("Received fatal alert: certificate_unknown"))
        assertTrue(rejection("Received fatal alert: bad_certificate"))
        assertTrue(rejection("Received fatal alert: access_denied"))
        assertTrue(rejection("Received fatal alert: certificate_required"))
    }

    @Test fun aConscryptReasonTokenIsRecognised() {
        assertTrue(rejection("tlsv13_alert_certificate_required"))
        assertTrue(rejection("tlsv1_certificate_required"))
        assertTrue(rejection("sslv3_alert_bad_certificate"))
    }

    @Test fun otherHandshakeFailuresAreNotAuthorizationRejections() {
        assertFalse(rejection("Received fatal alert: handshake_failure"))
        assertFalse(rejection("Received fatal alert: unrecognized_name"))
        assertFalse(rejection("Connection reset"))
        assertFalse(rejection(""))
    }

    @Test fun anAuthorizationExceptionIsFoundThroughItsCauses() {
        assertTrue(AirAdbConnectionFailurePolicy.requiresPairing(AirAdbAuthorizationException("rejected")))
        assertTrue(AirAdbConnectionFailurePolicy.requiresPairing(
            IOException("wrapper", AirAdbAuthorizationException("rejected")))
        )
        assertFalse(AirAdbConnectionFailurePolicy.requiresPairing(IOException("unreachable")))
    }

    private fun rejection(alert: String): Boolean =
        AirAdbConnectionFailurePolicy.isExplicitTlsAuthorizationRejection(SSLException(alert))
}
