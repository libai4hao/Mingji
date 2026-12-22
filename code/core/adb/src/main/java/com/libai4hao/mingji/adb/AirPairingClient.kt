// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import android.net.ssl.SSLSockets
import android.os.Build
import moe.shizuku.manager.adb.PairingContext
import org.conscrypt.Conscrypt
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket

/**
 * Implements the ADB wireless pairing protocol:
 * TLS handshake → TLS keying material export → SPAKE2 exchange → PeerInfo exchange
 */
internal class AirPairingClient(
    private val endpoint: InetSocketAddress,
    private val pairCode: String,
    private val adbKey: AirAdbKey,
    private val heldByApp: (Socket) -> Boolean = { false },
    private val onStage: (String) -> Unit
) : Closeable {

    companion object {
        private const val SPAKE2_MSG: Byte = 0
        private const val PEER_INFO: Byte = 1
        private const val KEYING_MATERIAL_LABEL = "adb-label\u0000"
        private const val KEYING_MATERIAL_LENGTH = 64
        private const val CONNECT_TIMEOUT_MS = 3_000
        private const val READ_TIMEOUT_MS = 8_000
        // The platform export API starts at Android 12. Keep this provider private to Android 11 pairing.
        private val android11Provider by lazy { Conscrypt.newProvider() }
    }

    private lateinit var inputStream: DataInputStream
    private lateinit var outputStream: DataOutputStream
    private val socket = Socket()
    private var pairingContext: PairingContext? = null

    override fun close() = socket.close()

    fun pair(): Boolean = use {
        onStage("tls_context")
        val sslContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) adbKey.sslContext
            else adbKey.createSslContext(android11Provider)
        onStage("tcp")
        try {
            socket.tcpNoDelay = true
            socket.connect(endpoint, CONNECT_TIMEOUT_MS)
        } catch (error: IOException) {
            throw PairingEndpointException(error)
        }
        // Before anything of the pairing is sent: a port held by an app is not the system's pairing
        // service, and the code must not reach it.
        if (heldByApp(socket)) {
            throw PairingEndpointException(IOException("The pairing port is held by an app, not by the system"))
        }
        onStage("tls_handshake")
        val tlsSocket = try {
            sslContext.socketFactory.createSocket(socket, endpoint.address.hostAddress, endpoint.port, true) as SSLSocket
        } catch (error: IOException) {
            throw PairingEndpointException(error)
        }
        tlsSocket.use pairing@{ tls ->
            try {
                tls.soTimeout = READ_TIMEOUT_MS
                tls.startHandshake()
            } catch (error: IOException) {
                throw PairingEndpointException(error)
            }
            try {
                onStage("tls_export")
                setupTlsConnection(tls)
                onStage("spake2")
                if (!doExchangeMsgs()) return@pairing false
                onStage("peer_info")
                doExchangePeerInfo()
            } finally {
                pairingContext?.destroy()
            }
        }
    }

    private fun setupTlsConnection(sslSocket: SSLSocket) {
        inputStream = DataInputStream(sslSocket.inputStream)
        outputStream = DataOutputStream(sslSocket.outputStream)

        val codeBytes = pairCode.toByteArray(Charsets.UTF_8)
        val keyingMaterial = exportKeyingMaterial(sslSocket)
        val password = codeBytes + keyingMaterial

        pairingContext = PairingContext.create(password)
            ?: throw IllegalStateException("Failed to create SPAKE2 PairingContext")
    }

    private fun doExchangeMsgs(): Boolean {
        val ctx = pairingContext ?: return false
        writePacket(SPAKE2_MSG, ctx.msg)
        val (type, payload) = readPacket() ?: return false
        if (type != SPAKE2_MSG) return false
        return ctx.initCipher(payload)
    }

    private fun doExchangePeerInfo(): Boolean {
        val ctx = pairingContext ?: return false
        val encrypted = ctx.encrypt(pairingPeerInfo(adbKey.publicKeyBytes)) ?: return false
        writePacket(PEER_INFO, encrypted)

        val (type, payload) = readPacket() ?: return false
        if (type != PEER_INFO) return false
        val decrypted = ctx.decrypt(payload) ?: return false
        return isPairingPeerInfo(decrypted)
    }

    private fun writePacket(type: Byte, payload: ByteArray) {
        val header = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN)
        header.put(HEADER_VERSION)
        header.put(type)
        header.putInt(payload.size)
        outputStream.write(header.array())
        outputStream.write(payload)
        outputStream.flush()
    }

    private fun readPacket(): Pair<Byte, ByteArray>? {
        val headerBuf = ByteArray(6)
        inputStream.readFully(headerBuf)
        val (type, size) = pairingPacket(headerBuf) ?: return null
        val payload = ByteArray(size)
        inputStream.readFully(payload)
        return Pair(type, payload)
    }

    @Throws(IOException::class)
    private fun exportKeyingMaterial(socket: SSLSocket): ByteArray {
        val material = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SSLSockets.exportKeyingMaterial(socket, KEYING_MATERIAL_LABEL, null, KEYING_MATERIAL_LENGTH)
        } else {
            Conscrypt.exportKeyingMaterial(socket, KEYING_MATERIAL_LABEL, null, KEYING_MATERIAL_LENGTH)
        }
        return material ?: throw IOException("TLS keying material unavailable")
    }
}

internal class PairingEndpointException(cause: IOException) : IOException("Pairing endpoint unavailable", cause)

/** The type and length a pairing packet's six-byte header names, or null when it is not one. */
internal fun pairingPacket(header: ByteArray): Pair<Byte, Int>? {
    if (header.size < 6) return null
    val buf = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
    val version = buf.get()
    val type = buf.get()
    val size = buf.getInt()
    if (version != HEADER_VERSION || size <= 0 || size > MAX_PAIRING_PAYLOAD) return null
    return type to size
}

/** The peer-info body: the key type byte, then the public key, zero-filled to the packet's size. */
internal fun pairingPeerInfo(publicKeyBytes: ByteArray): ByteArray {
    val peerInfo = ByteArray(PEER_INFO_SIZE)
    peerInfo[0] = ADB_RSA_PUB_KEY
    System.arraycopy(publicKeyBytes, 0, peerInfo, 1, minOf(publicKeyBytes.size, PEER_DATA_SIZE))
    return peerInfo
}

/**
 * True for a decrypted peer-info body this client can use: the size the protocol fixes, the key
 * type it knows, and a key that is actually there. A body of the right length alone says nothing
 * about what the other side sent.
 */
internal fun isPairingPeerInfo(decrypted: ByteArray): Boolean =
    decrypted.size == PEER_INFO_SIZE &&
        decrypted[0] == ADB_RSA_PUB_KEY &&
        decrypted.copyOfRange(1, PEER_INFO_SIZE).any { it != 0.toByte() }

private const val HEADER_VERSION: Byte = 1
private const val PEER_INFO_SIZE = 8192
private const val PEER_DATA_SIZE = 8191
private const val ADB_RSA_PUB_KEY: Byte = 0
/** The protocol has no larger packet: a peer that asks for one is not the system's pairing server. */
private const val MAX_PAIRING_PAYLOAD = 16384
