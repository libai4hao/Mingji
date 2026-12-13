// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.ybblab.jiumi.adb

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.nio.ByteBuffer
import java.util.Locale

internal class AirMdnsDiscovery(
    private val context: Context,
    private val appScope: CoroutineScope,
    private val serviceType: String,
    private val onResolved: (List<InetSocketAddress>) -> Unit,
    private val onDiagnostic: (String) -> Unit = {},
    private val loopbackOnly: Boolean = false,
    private val resolver: AirNsdResolver = AirNsdResolver(),
    private val onLocalServiceLost: (() -> Unit)? = null,
    private val onLocalPortFound: (() -> Unit)? = null
) {
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private val visibleServices = mutableSetOf<String>()
    private val localServices = mutableSetOf<String>()
    private inner class Discovery : NsdManager.DiscoveryListener {
        lateinit var manager: NsdManager
        @Volatile private var startFailed = false

        suspend fun listen() {
            // Both obtaining NsdManager and starting or stopping discovery can wait on system Binder.
            // Keep them off the UI thread and outside the locks used by pairing and its callbacks.
            try {
                manager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
                if (discovery !== this) return
                manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, this)
                try {
                    awaitCancellation()
                } finally {
                    if (!startFailed) runCatching { manager.stopServiceDiscovery(this) }
                        .onFailure { onDiagnostic("nsd_stop_exception service=$serviceType ${it.javaClass.simpleName}") }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                onDiagnostic("nsd_start_exception service=$serviceType ${error.javaClass.simpleName}")
            }
        }

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            startFailed = true
            onDiagnostic("nsd_start_failed service=$serviceType code=$errorCode")
        }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            onDiagnostic("nsd_stop_failed service=$serviceType code=$errorCode")
        }
        override fun onDiscoveryStarted(serviceType: String) {
            onDiagnostic("nsd_started service=$serviceType")
        }
        override fun onDiscoveryStopped(serviceType: String) {
            onDiagnostic("nsd_stopped service=$serviceType")
        }
        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            val lostLocalService = synchronized(this@AirMdnsDiscovery) {
                if (discovery !== this || onLocalServiceLost == null) return
                val name = serviceInfo.serviceName
                visibleServices.remove(name)
                resolveQueue.removeAll { it.serviceName == name }
                localServices.remove(name)
            }
            if (lostLocalService) onLocalServiceLost?.invoke()
        }
        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            synchronized(this@AirMdnsDiscovery) {
                if (discovery !== this) return
                if (onLocalServiceLost != null) visibleServices.add(serviceInfo.serviceName)
                onDiagnostic("service_found service=$serviceType")
                resolveQueue.addLast(serviceInfo)
                processQueue(this)
            }
        }
    }

    @Volatile private var discovery: Discovery? = null
    private var nsdJob: Job? = null
    private var resolveJob: Job? = null
    private var rawMdnsJob: Job? = null
    private var rawMdnsSocket: MulticastSocket? = null
    private val endpointProbes = mutableMapOf<Int, EndpointProbe>()

    private class EndpointProbe(val addresses: MutableSet<InetAddress>) {
        var job: Job? = null
    }
    @Synchronized
    fun start() {
        if (discovery != null) return
        val current = Discovery()
        discovery = current
        nsdJob = appScope.launch(Dispatchers.IO) { current.listen() }
        // Early connect discovery watches NSD for disappearance. The regular search also uses raw mDNS.
        if (onLocalServiceLost == null) startRawMdnsListener(current)
    }

    @Synchronized
    fun stop() {
        discovery = null
        resolveQueue.clear()
        visibleServices.clear()
        localServices.clear()
        nsdJob?.cancel()
        nsdJob = null
        resolveJob?.cancel()
        resolveJob = null
        rawMdnsJob?.cancel()
        rawMdnsJob = null
        rawMdnsSocket?.close()
        rawMdnsSocket = null
        endpointProbes.values.forEach { it.job?.cancel() }
        endpointProbes.clear()
    }

    private fun processQueue(current: Discovery) {
        if (resolveJob != null || discovery !== current) return
        val serviceInfo = resolveQueue.removeFirstOrNull() ?: return
        resolveJob = appScope.launch(Dispatchers.IO) {
            try {
                val resolved = resolver.resolve(current.manager, serviceInfo,
                    isCurrent = { discovery === current },
                    onDiagnostic = { onDiagnostic("$it service=$serviceType") }
                ) ?: return@launch
                val hosts = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    resolved.hostAddresses
                } else {
                    @Suppress("DEPRECATION")
                    listOfNotNull(resolved.host)
                }
                probeLocalEndpointsWhenReady(current, resolved.port, hosts, serviceInfo.serviceName)
            } finally {
                synchronized(this@AirMdnsDiscovery) {
                    if (discovery === current) {
                        resolveJob = null
                        processQueue(current)
                    }
                }
            }
        }
    }

    private fun notifyResolved(current: Discovery, endpoints: List<InetSocketAddress>) {
        if (endpoints.isEmpty()) return
        synchronized(this) {
            if (discovery !== current) return
            if (onLocalServiceLost == null) stop()
        }
        val addresses = endpoints.joinToString(",") { it.address.localAdbAddressKind() }
        onDiagnostic("resolved service=$serviceType addresses=$addresses port=${endpoints.first().port}")
        onResolved(endpoints)
    }

    private fun probeLocalEndpointsWhenReady(current: Discovery, port: Int, hosts: List<InetAddress>, serviceName: String? = null) {
        if (port !in 1..65535 || discovery !== current) return
        val addresses = localAdbCandidates(hosts, localWifiAddresses(context), loopbackOnly)
        if (addresses.isEmpty()) {
            onDiagnostic("resolved_no_local_address service=$serviceType")
            return
        }
        synchronized(this) {
            if (discovery !== current) return
            if (onLocalServiceLost != null) {
                if (serviceName == null || serviceName !in visibleServices) return
                localServices.add(serviceName)
            }
            onLocalPortFound?.invoke()
            endpointProbes[port]?.let {
                it.addresses.addAll(addresses)
                return
            }
            if (endpointProbes.size >= MAX_PENDING_PORTS) return
            val probe = EndpointProbe(addresses.toMutableSet())
            endpointProbes[port] = probe
            probe.job = appScope.launch(Dispatchers.IO) {
                try {
                    val allowConnectFallback = serviceType == "_adb-tls-connect._tcp"
                    repeat(ENDPOINT_READY_ATTEMPTS) { attempt ->
                        val candidates = synchronized(this@AirMdnsDiscovery) {
                            if (discovery !== current) return@launch
                            probe.addresses.map { InetSocketAddress(it, port) }
                        }
                        // Binding detects a local listener without opening a connection to the pairing server.
                        val outcomes = candidates.map { it to probeLocalPort(it) }
                        val ready = outcomes.filter { it.second == LocalPortProbe.OCCUPIED }.map { it.first }
                        if (ready.isNotEmpty()) {
                            notifyResolved(current, ready)
                            return@launch
                        }
                        // Only EADDRINUSE proves a listener; a refused bind (EACCES/EPERM) does not.
                        // It is still offered as an endpoint, since some ROMs deny binding the Wi-Fi
                        // address while adbd does listen there; check on a device before narrowing this.
                        val blocked = outcomes.filter { it.second == LocalPortProbe.BLOCKED }.map { it.first }
                        if (blocked.isNotEmpty()) {
                            onDiagnostic("endpoint_probe_blocked service=$serviceType port=$port")
                            notifyResolved(current, blocked)
                            return@launch
                        }
                        if (attempt == 0) onDiagnostic("endpoint_not_ready service=$serviceType port=$port")
                        delay(ENDPOINT_READY_RETRY_MS)
                    }
                    if (allowConnectFallback) {
                        val fallback = synchronized(this@AirMdnsDiscovery) {
                            if (discovery !== current) return@launch
                            probe.addresses.map { InetSocketAddress(it, port) }
                        }
                        if (fallback.isNotEmpty()) {
                            onDiagnostic("endpoint_probe_fallback service=$serviceType port=$port")
                            notifyResolved(current, fallback)
                            return@launch
                        }
                    }
                    onDiagnostic("endpoint_probe_exhausted service=$serviceType port=$port")
                } finally {
                    synchronized(this@AirMdnsDiscovery) { endpointProbes.remove(port, probe) }
                }
            }
        }
    }

    private fun startRawMdnsListener(current: Discovery) {
        rawMdnsJob = appScope.launch(Dispatchers.IO) {
            var socket: MulticastSocket? = null
            var multicastLock: WifiManager.MulticastLock? = null
            try {
                multicastLock = acquireMulticastLock()
                val group = InetAddress.getByName(MDNS_ADDR)
                socket = MulticastSocket(MDNS_PORT)
                synchronized(this@AirMdnsDiscovery) {
                    if (discovery !== current) return@launch
                    rawMdnsSocket = socket
                }
                socket.joinGroup(group)
                val buffer = ByteArray(RAW_MDNS_PACKET_SIZE)
                val packet = DatagramPacket(buffer, buffer.size)
                while (discovery === current) {
                    packet.length = buffer.size
                    socket.receive(packet)
                    val port = parseMdnsResponse(packet.data, packet.length)
                    if (port > 0) probeLocalEndpointsWhenReady(current, port, listOf(packet.address))
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                if (discovery === current) onDiagnostic(
                    "raw_listener_failed service=$serviceType ${error::class.java.simpleName}"
                )
            } finally {
                runCatching { socket?.close() }
                runCatching { multicastLock?.release() }
            }
        }
    }

    private fun acquireMulticastLock(): WifiManager.MulticastLock? {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        return wifiManager?.createMulticastLock("jiumi_mdns")?.apply {
            setReferenceCounted(false)
            runCatching { acquire() }
                .onFailure { error ->
                    onDiagnostic(
                        "multicast_lock_failed service=$serviceType ${error::class.java.simpleName}"
                    )
                }
        }
    }

    private fun probeLocalPort(endpoint: InetSocketAddress): LocalPortProbe {
        val family = if (endpoint.address is Inet4Address) OsConstants.AF_INET else OsConstants.AF_INET6
        return try {
            val socket = Os.socket(family, OsConstants.SOCK_STREAM, 0)
            try {
                Os.bind(socket, endpoint.address, endpoint.port)
                LocalPortProbe.UNOCCUPIED
            } finally {
                Os.close(socket)
            }
        } catch (error: ErrnoException) {
            classifyPortBindErrno(error.errno, OsConstants.EADDRINUSE, OsConstants.EACCES, OsConstants.EPERM)
        }
    }

    private fun parseMdnsResponse(data: ByteArray, length: Int): Int {
        if (length < DNS_HEADER_LENGTH) return -1
        val packet = data.copyOf(length)
        val buffer = ByteBuffer.wrap(packet)
        buffer.short
        val flags = buffer.short.toInt() and 0xffff
        if ((flags and DNS_RESPONSE_FLAG) == 0) return -1
        val questionCount = buffer.short.toInt() and 0xffff
        val answerCount = buffer.short.toInt() and 0xffff
        val authorityCount = buffer.short.toInt() and 0xffff
        val additionalCount = buffer.short.toInt() and 0xffff

        repeat(questionCount) {
            if (!skipDnsName(buffer) || buffer.remaining() < 4) return -1
            buffer.position(buffer.position() + 4)
        }

        val expectedSuffix = serviceType
            .lowercase(Locale.ROOT)
            .removeSuffix(".local")
            .let { "$it.local" }
        repeat(answerCount + authorityCount + additionalCount) {
            if (buffer.remaining() < 12) return -1
            val name = readDnsName(packet, buffer)?.lowercase(Locale.ROOT) ?: return -1
            if (buffer.remaining() < 10) return -1
            val type = buffer.short.toInt() and 0xffff
            buffer.short
            val ttl = buffer.int
            val dataLength = buffer.short.toInt() and 0xffff
            if (buffer.remaining() < dataLength) return -1
            val dataStart = buffer.position()
            if (type == DNS_TYPE_SRV && ttl != 0 && (name == expectedSuffix || name.endsWith(".$expectedSuffix")) && dataLength >= 6) {
                buffer.short
                buffer.short
                return buffer.short.toInt() and 0xffff
            }
            buffer.position(dataStart + dataLength)
        }
        return -1
    }

    private fun skipDnsName(buffer: ByteBuffer): Boolean {
        while (buffer.hasRemaining()) {
            val len = buffer.get().toInt() and 0xff
            when {
                len == 0 -> return true
                (len and DNS_POINTER_MASK) == DNS_POINTER_MASK -> {
                    if (!buffer.hasRemaining()) return false
                    buffer.get()
                    return true
                }
                (len and DNS_POINTER_MASK) != 0 -> return false
                buffer.remaining() < len -> return false
                else -> buffer.position(buffer.position() + len)
            }
        }
        return false
    }

    private fun readDnsName(data: ByteArray, buffer: ByteBuffer): String? {
        val labels = mutableListOf<String>()
        var offset = buffer.position()
        var jumped = false
        var jumpReturn = -1
        repeat(MAX_DNS_NAME_LABELS) {
            if (offset >= data.size) return null
            val len = data[offset].toInt() and 0xff
            when {
                len == 0 -> {
                    offset += 1
                    buffer.position(if (jumped && jumpReturn >= 0) jumpReturn else offset)
                    return labels.joinToString(".")
                }
                (len and DNS_POINTER_MASK) == DNS_POINTER_MASK -> {
                    if (offset + 1 >= data.size) return null
                    if (!jumped) jumpReturn = offset + 2
                    offset = ((len and DNS_POINTER_VALUE_MASK) shl 8) or (data[offset + 1].toInt() and 0xff)
                    jumped = true
                }
                (len and DNS_POINTER_MASK) != 0 -> return null
                else -> {
                    val start = offset + 1
                    val end = start + len
                    if (end > data.size) return null
                    labels += String(data, start, len, Charsets.UTF_8)
                    offset = end
                    if (!jumped) buffer.position(offset)
                }
            }
        }
        return null
    }

    private companion object {
        const val MDNS_ADDR = "224.0.0.251"
        const val MDNS_PORT = 5353
        const val DNS_HEADER_LENGTH = 12
        const val DNS_RESPONSE_FLAG = 0x8000
        const val DNS_POINTER_MASK = 0xc0
        const val DNS_POINTER_VALUE_MASK = 0x3f
        const val DNS_TYPE_SRV = 33
        const val MAX_DNS_NAME_LABELS = 64
        const val RAW_MDNS_PACKET_SIZE = 1500
        const val ENDPOINT_READY_ATTEMPTS = 20
        const val ENDPOINT_READY_RETRY_MS = 150L
        const val MAX_PENDING_PORTS = 8
    }
}

internal enum class LocalPortProbe { OCCUPIED, BLOCKED, UNOCCUPIED }

internal fun classifyPortBindErrno(errno: Int, eaddrinuse: Int, eacces: Int, eperm: Int): LocalPortProbe = when (errno) {
    eaddrinuse -> LocalPortProbe.OCCUPIED
    eacces, eperm -> LocalPortProbe.BLOCKED
    else -> LocalPortProbe.UNOCCUPIED
}

internal fun localWifiAddresses(context: Context): List<InetAddress> = runCatching {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    @Suppress("DEPRECATION") // The phone can have Wi-Fi even when it is not the default network.
    connectivity.allNetworks.flatMap { network ->
        val wifi = connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        if (wifi) connectivity.getLinkProperties(network)?.linkAddresses.orEmpty().map { it.address }
        else emptyList()
    }.distinct()
}.getOrDefault(emptyList())

internal fun localAdbCandidates(
    advertised: List<InetAddress>,
    wifi: List<InetAddress>,
    loopbackOnly: Boolean
): List<InetAddress> {
    val local = advertised.filter { it.isLoopbackAddress || it in wifi }
    if (local.isEmpty()) return emptyList()
    // Keep the existing IPv4 loopback path first. Retain the verified address and its IPv6 scope.
    val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    return if (loopbackOnly) listOf(loopback) else (listOf(loopback) + local).distinct()
}

internal fun InetAddress.localAdbAddressKind(): String = if (isLoopbackAddress) "loopback" else "wifi"

/**
 * Resolves discovered NSD services. Uses [NsdManager.registerServiceInfoCallback] on Android 14+
 * (which avoids legacy single-slot contention and delivers address updates), falling back to the
 * serialized [NsdManager.resolveService] path on Android 11–13 or if a ROM rejects the callback API.
 */
internal class AirNsdResolver {
    private val mutex = Mutex()

    suspend fun resolve(
        manager: NsdManager,
        service: NsdServiceInfo,
        isCurrent: () -> Boolean,
        onDiagnostic: (String) -> Unit
    ): NsdServiceInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val modern = resolveWithCallback(manager, service, isCurrent, onDiagnostic)
            if (modern.handled) return modern.service
        }
        return resolveLegacy(manager, service, isCurrent, onDiagnostic)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun resolveWithCallback(
        manager: NsdManager,
        service: NsdServiceInfo,
        isCurrent: () -> Boolean,
        onDiagnostic: (String) -> Unit
    ): CallbackOutcome {
        if (!isCurrent()) return CallbackOutcome(handled = true, service = null)
        val result = CompletableDeferred<NsdServiceInfo?>()
        var registered = false
        var registrationFailed = false
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                registrationFailed = true
                onDiagnostic("nsd_callback_reg_failed code=$errorCode")
                result.complete(null)
            }

            override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.port in 1..65535 && serviceInfo.hostAddresses.isNotEmpty()) {
                    result.complete(serviceInfo)
                }
            }

            override fun onServiceLost() {
                result.complete(null)
            }

            override fun onServiceInfoCallbackUnregistered() = Unit
        }
        return try {
            manager.registerServiceInfoCallback(service, { it.run() }, callback)
            registered = true
            val resolved = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { result.await() }
            if (!isCurrent()) return CallbackOutcome(handled = true, service = null)
            if (resolved == null && !result.isCompleted) onDiagnostic("nsd_resolve_timeout")
            CallbackOutcome(handled = !registrationFailed, service = resolved)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            onDiagnostic("nsd_callback_exception ${error.javaClass.simpleName}")
            CallbackOutcome(handled = false, service = null)
        } finally {
            if (registered) runCatching { manager.unregisterServiceInfoCallback(callback) }
        }
    }

    @Suppress("DEPRECATION") // Android 11–13 use ResolveListener.
    private suspend fun resolveLegacy(
        manager: NsdManager,
        service: NsdServiceInfo,
        isCurrent: () -> Boolean,
        onDiagnostic: (String) -> Unit
    ): NsdServiceInfo? = mutex.withLock {
        repeat(3) { attempt ->
            if (!isCurrent()) return@withLock null
            val result = CompletableDeferred<Resolution>()
            try {
                manager.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(service: NsdServiceInfo, errorCode: Int) {
                        result.complete(Resolution(errorCode = errorCode))
                    }

                    override fun onServiceResolved(service: NsdServiceInfo) {
                        result.complete(Resolution(service = service))
                    }
                })
            } catch (error: Exception) {
                onDiagnostic("nsd_resolve_exception ${error.javaClass.simpleName}")
                return@withLock null
            }
            val response = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { result.await() }
            if (!isCurrent()) return@withLock null
            if (response == null) {
                onDiagnostic("nsd_resolve_timeout")
                return@withLock null
            }
            response.service?.let { return@withLock it }
            onDiagnostic("nsd_resolve_failed code=${response.errorCode}")
            if (response.errorCode != NsdManager.FAILURE_ALREADY_ACTIVE || attempt == 2) return@withLock null
            delay(250L)
        }
        null
    }

    private data class CallbackOutcome(val handled: Boolean, val service: NsdServiceInfo?)
    private data class Resolution(val service: NsdServiceInfo? = null, val errorCode: Int? = null)

    private companion object {
        const val RESOLVE_TIMEOUT_MS = 6_000L
    }
}
