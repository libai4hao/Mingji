// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import com.libai4hao.mingji.util.ignoringFailure
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.OsConstants
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.libai4hao.mingji.MingjiApp
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.MingjiStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Records which app looks up which domain. The VPN it sets up carries nothing but DNS: its only
 * route is a private DNS address that the phone is told to use, so every other packet goes out as
 * before, without passing through this app. Queries are forwarded unchanged only when Android's
 * selected network permits cleartext DNS. If Private DNS is active or strictly configured, the
 * tunnel is removed and Android's system resolver handles queries; no cleartext downgrade is made.
 * Recorded names, answers and asking apps remain on the phone.
 */
class DomainVpnService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var reader: Thread? = null
    private var excludedPackages: Map<String, Int> = emptyMap()
    private var output: FileOutputStream? = null
    private var tcpEndpoint: DnsTcp? = null
    /**
     * One thread per query in flight. A page asks dozens of names at once, and each waits on the
     * network; with a queue in front, queries would wait on each other and apps would time out and
     * ask again. Only beyond [MAX_IN_FLIGHT] at once is a query dropped, which the asking app retries.
     */
    private val pool = ThreadPoolExecutor(4, MAX_IN_FLIGHT, 30, TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue(),
        ThreadPoolExecutor.AbortPolicy())
    private var flusher: ScheduledExecutorService? = null
    private lateinit var recorder: DomainRecorder
    private lateinit var connectivity: ConnectivityManager
    /** The networks the phone is on, apart from VPNs, with what the system says of each. */
    private val networks = java.util.concurrent.ConcurrentHashMap<Network, Pair<NetworkCapabilities?, LinkProperties?>>()
    /**
     * The network queries are sent on and the servers of that same network, replaced in one write so
     * a query thread never pairs a new network with the servers of the one before it.
     */
    @Volatile private var snapshot = NetworkSnapshot(network = null, servers = emptyList(), allowPlainDns = false)
    /** Serializes policy publication with DNS payload sends: after a Private DNS update is published,
     * no new cleartext query or retry can leave this process on the previous snapshot. */
    private val upstreamLock = Any()
    /** Serializes network callbacks with start/stop and tunnel lifecycle transitions. */
    private val lifecycleLock = Any()
    private var startRequested = false
    private var requestedExclusions: Map<String, Int> = emptyMap()
    /** The message the foreground notification currently shows, so repeated callbacks do not repost it. */
    @Volatile private var noticeMessage: Int = -1

    private data class NetworkSnapshot(
        val network: Network?,
        val servers: List<InetAddress>,
        val allowPlainDns: Boolean
    )

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            networks[network] = caps to (networks[network]?.second ?: connectivity.getLinkProperties(network)); choose()
        }
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
            networks[network] = (networks[network]?.first ?: connectivity.getNetworkCapabilities(network)) to lp; choose()
        }
        override fun onLost(network: Network) { networks.remove(network); choose() }
    }

    /**
     * Follows which network Android uses for new connections. The default network decides the
     * upstream and its Private DNS policy, and moving between two networks that are both up may
     * change it without any of their capabilities or link properties changing.
     */
    private val defaultNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = choose()
        override fun onLost(network: Network) = choose()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = choose()
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = choose()
    }

    /**
     * Applies the upstream and the DNS privacy policy of the network Android reports as its default
     * (read from ConnectivityManager, the one new connections use), falling back to validated Wi-Fi
     * only among networks that agree about Private DNS; a disagreement without a known default
     * pauses recording. If Android says Private DNS is active (including opportunistic mode), or a
     * strict provider is configured, the DNS-only VPN is removed so the system resolver handles
     * queries. We do not implement our own DoT client and never downgrade those queries to UDP/TCP 53.
     */
    private fun choose() = synchronized(lifecycleLock) { chooseLocked() }

    private fun chooseLocked() {
        val decision = pickDecisionLocked()
        val best = when (decision) {
            is DomainUpstream.Decision.Forward -> decision.candidate
            is DomainUpstream.Decision.Paused -> decision.candidate
            DomainUpstream.Decision.Waiting, DomainUpstream.Decision.Undecided -> null
        }
        val hasUpstream = decision is DomainUpstream.Decision.Forward
        val next = when (decision) {
            is DomainUpstream.Decision.Forward ->
                NetworkSnapshot(network = decision.candidate.network, servers = decision.servers, allowPlainDns = true)
            else -> NetworkSnapshot(network = best?.network, servers = emptyList(), allowPlainDns = false)
        }
        // Publish a new snapshot only when the decision actually changed. Capability callbacks fire
        // while the network stays the same; keeping the object lets in-flight sends and retries finish.
        synchronized(upstreamLock) { if (snapshot != next) snapshot = next }

        _privateDnsPaused.value = decision is DomainUpstream.Decision.Paused || decision is DomainUpstream.Decision.Undecided
        _waitingForNetwork.value = decision is DomainUpstream.Decision.Waiting

        if (!hasUpstream) {
            closeTunnel()
        } else if (startRequested) {
            if (tun != null && excludedPackages != requestedExclusions) closeTunnel()
            if (tun == null && !establish(requestedExclusions)) {
                _failed.value = true
                removeForeground()
                stopSelf()
                return
            }
            _failed.value = false
        }
        updateNotification()
    }

    /** Applies the same network selection and Private DNS policy as [chooseLocked] to the tracked networks. */
    private fun pickDecisionLocked(): DomainUpstream.Decision<Network> {
        // This app is disallowed from its own VPN, so the active network is the one underneath it:
        // the network Android uses for new connections and whose Private DNS policy the system applies.
        val systemDefault = runCatching { connectivity.activeNetwork }.getOrNull()
        val candidates = networks.entries.map { (network, info) ->
            val link = info.second
            DomainUpstream.Candidate(
                network = network,
                validated = info.first?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
                wifi = info.first?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true,
                dnsServers = link?.dnsServers.orEmpty(),
                privateDnsActive = link?.isPrivateDnsActive == true,
                privateDnsServerName = link?.privateDnsServerName,
                isDefault = network == systemDefault
            )
        }
        return DomainUpstream.decide(candidates)
    }

    /**
     * Reads the current non-VPN networks before the foreground notification is posted, so a cold
     * start while Private DNS already requires encryption opens with the paused title rather than
     * a running title that a later same-tick update can be coalesced behind on some systems.
     */
    private fun initialNoticeStateLocked(): DomainNoticeState {
        runCatching { refreshCurrentNetworksLocked() }
            .onFailure { Log.w(TAG, "initial network state read failed", it) }
        return domainNoticeStateFor(pickDecisionLocked())
    }

    // getAllNetworks() is deprecated on API 37, but it is still the only public list of the non-VPN
    // networks tracked by this service on the supported Android versions.
    @Suppress("DEPRECATION")
    private fun refreshCurrentNetworksLocked() {
        val current = connectivity.allNetworks.toSet()
        for (network in networks.keys.toList()) {
            if (network !in current) networks.remove(network)
        }
        for (network in current) {
            val caps = connectivity.getNetworkCapabilities(network) ?: continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            val link = connectivity.getLinkProperties(network) ?: continue
            networks[network] = caps to link
        }
    }

    @SuppressLint("MissingPermission") // gated by the same check MonitorNotice uses before posting
    private fun updateNotification() {
        if (!_serviceActive.value) return
        val state = domainNoticeState(_privateDnsPaused.value, _waitingForNetwork.value)
        val message = DomainNotice.messageRes(state)
        if (message == noticeMessage) return
        val manager = NotificationManagerCompat.from(this)
        val allowed = (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            manager.areNotificationsEnabled()
        if (!allowed) return
        val notification = DomainNotice.forState(this, state)
        // Remember the message only once it was posted: after a failed post the next update for the
        // same state must try again instead of taking the message for already shown.
        val posted = runCatching { manager.notify(DomainNotice.RUNNING_ID, notification) }
            .onFailure { Log.w(TAG, "domain notification update failed", it) }
            .isSuccess
        noticeMessage = rememberedNoticeMessage(noticeMessage, message, posted)
    }

    override fun onCreate() {
        super.onCreate()
        connectivity = getSystemService(ConnectivityManager::class.java)
        recorder = DomainRecorder { (application as MingjiApp).store.insertLookups(it) }
        connectivity.registerNetworkCallback(NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), networkCallback)
        ignoringFailure { connectivity.registerDefaultNetworkCallback(defaultNetworkCallback) }
        // Keep the recorder flusher alive while capture is paused for Private DNS or a network
        // transition: already-observed lookups must still be committed.
        flusher = Executors.newSingleThreadScheduledExecutor().apply {
            scheduleWithFixedDelay({ ignoringFailure { recorder.flush() } }, DomainRecorder.FLUSH_MS,
                DomainRecorder.FLUSH_MS, TimeUnit.MILLISECONDS)
            scheduleWithFixedDelay({ tcpEndpoint?.tick() }, 250, 250, TimeUnit.MILLISECONDS)
            // Network callbacks can be delayed or dropped across a default-network handover (for
            // example while the app is in the background). Re-read the system state regularly so
            // a paused recording resumes, and a running one notices encryption, without waiting
            // for the next UI visit.
            scheduleWithFixedDelay({ ignoringFailure { refreshNow() } }, NETWORK_RECHECK_MS,
                NETWORK_RECHECK_MS, TimeUnit.MILLISECONDS)
        }
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Stopped from the notification: the setting follows, or it would read as on with
            // nothing recorded and start again the next time the app comes to the screen.
            (application as MingjiApp).domains.onStopped()
            shutdown()
            removeForeground()
            stopSelf()
            return START_NOT_STICKY
        }
        // Brought back by the system after it was killed, without a request of its own: a choice the
        // user has turned off since is not a request to record, so there is nothing to start.
        if (!(application as MingjiApp).domains.enabled.value) {
            // Also reject a delayed refresh start that arrives after the user stopped from the
            // notification; only an explicit enabled choice may create the service again.
            stopSelf()
            return START_NOT_STICKY
        }
        // In the foreground from the first moment: an ordinary background service is stopped once the
        // app leaves the screen, and the setting would stay on with nothing recorded. Start with the
        // policy state already applied so a cold start under Private DNS opens paused.
        val initialNotice = synchronized(lifecycleLock) { initialNoticeStateLocked() }
        if (!showForeground(initialNotice)) {
            _failed.value = true
            stopSelf()
            return START_NOT_STICKY
        }
        _serviceActive.value = true
        // Stopped while the foreground service was starting: honor it before creating a tunnel.
        if (stopRequested.getAndSet(false)) {
            (application as MingjiApp).domains.onStopped()
            shutdown()
            removeForeground()
            stopSelf()
            return START_NOT_STICKY
        }
        // A new attempt: a refusal from an earlier one no longer describes it. Network callbacks
        // and lifecycle commands share one lock so they cannot race establish()/closeTunnel().
        _failed.value = false
        synchronized(lifecycleLock) {
            requestedExclusions = (application as MingjiApp).monitoring.exclusions.value.active.mapValues { it.value.uid }
            startRequested = true
            // Establish only after selecting a network and confirming plain DNS is permitted.
            chooseLocked()
        }
        return START_STICKY
    }

    /** Shows the notification that keeps this service in the foreground; false when the system refused. */
    private fun showForeground(state: DomainNoticeState): Boolean {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        val message = DomainNotice.messageRes(state)
        return runCatching {
            ServiceCompat.startForeground(this, DomainNotice.RUNNING_ID, DomainNotice.forState(this, state), type)
        }
            .onSuccess { noticeMessage = message }
            .onFailure { Log.w(TAG, "foreground notification refused", it) }
            .isSuccess
    }

    private fun removeForeground() {
        noticeMessage = -1
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun establish(exclusions: Map<String, Int>): Boolean {
        val fd = runCatching {
            Builder()
                .setMtu(MTU)
                .setSession(getString(R.string.domains_vpn_session))
                .addAddress(VPN_ADDRESS, 32)
                .addDnsServer(DNS_ADDRESS)
                .addRoute(DNS_ADDRESS, 32)
                .addDisallowedApplication(packageName)
                .apply {
                    for (pkg in exclusions.keys) {
                        try {
                            addDisallowedApplication(pkg)
                        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                            // The rule stays saved if the app is removed.
                        }
                    }
                }
                .setBlocking(true)
                .setMetered(false)
                .establish()
        }.getOrNull() ?: return false
        excludedPackages = exclusions
        tun = fd
        output = FileOutputStream(fd.fileDescriptor)
        val input = FileInputStream(fd.fileDescriptor)
        val tcp = DnsTcp(SystemClock::elapsedRealtime, ::writePacket, ::answerTcp)
        tcpEndpoint = tcp
        reader = Thread({ readLoop(input, tcp) }, "dns-vpn").apply { start() }
        _running.value = true
        return true
    }

    private fun readLoop(input: FileInputStream, tcp: DnsTcp) {
        val buffer = ByteArray(MAX_PACKET)
        while (!Thread.currentThread().isInterrupted) {
            val n = runCatching { input.read(buffer) }.getOrElse { return }
            if (n < 0) return // end of the interface: looping on it would spin until the thread is interrupted
            if (n == 0) continue
            val datagram = DnsPacket.readUdp4(buffer, n)
            if (datagram != null) {
                if (datagram.dstPort == 53 && datagram.dst.contentEquals(DNS_IP_BYTES)) submit { answerUdp(datagram) }
            } else {
                DnsPacket.readTcp4(buffer, n)?.takeIf { it.dstPort == 53 && it.dst == DNS_IP }?.let(tcp::receive)
            }
        }
    }

    private fun submit(task: () -> Unit): Boolean = try {
        pool.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    private fun writePacket(packet: ByteArray) {
        ignoringFailure { synchronized(this) { output?.write(packet) } }
    }

    private fun answerUdp(q: DnsPacket.Datagram) {
        val t = System.currentTimeMillis()
        var uid = -1
        // Look the caller up while the request is in flight and its socket is still open.
        val reply = forward(q.payload) { uid = ownerOf(OsConstants.IPPROTO_UDP, q.src, q.srcPort, q.dst, q.dstPort) }
        if (reply != null) {
            val payload = if (reply.size <= DnsPacket.udpLimit(q.payload, MTU)) reply
                else DnsPacket.errorReply(q.payload, 0, truncated = true)
            writePacket(DnsPacket.writeUdp4(q.dst, q.dstPort, q.src, q.srcPort, payload))
        }
        record(t, uid, q.payload, reply)
    }

    private fun answerTcp(peer: DnsPacket.TcpSegment, message: ByteArray, complete: (ByteArray?) -> Unit) {
        // A thread per query, as for UDP. Past MAX_IN_FLIGHT the query is dropped rather than queued:
        // the asking app retries, and nothing is recorded for a query that was never forwarded.
        if (submit { answerTcpQuery(peer, message, complete) }) return
        Log.w(TAG, "dns over tcp dropped: more than $MAX_IN_FLIGHT queries in flight")
        complete(null)
    }

    private fun answerTcpQuery(peer: DnsPacket.TcpSegment, message: ByteArray, complete: (ByteArray?) -> Unit) {
        val t = System.currentTimeMillis()
        val uid = ownerOf(OsConstants.IPPROTO_TCP, DnsPacket.address(peer.src), peer.srcPort,
            DnsPacket.address(peer.dst), peer.dstPort)
        val current = snapshot
        val reply = if (!current.allowPlainDns) null else
            current.servers.take(2).firstNotNullOfOrNull { server -> runCatching { tcp(server, current, message) }.getOrNull() }
        complete(reply)
        record(t, uid, message, reply)
    }

    private fun record(t: Long, uid: Int, message: ByteArray, reply: ByteArray?) {
        if ((application as MingjiApp).monitoring.exclusions.value.blocks(uid, null, t)) return
        val query = DnsPacket.readMessage(message) ?: return
        val name = query.name ?: return
        val result = reply?.let(DnsPacket::readMessage)
        recorder.add(t, uid, name, query.type, result?.addresses.orEmpty(), result?.rcode ?: -1)
    }

    /** The system resolver uses a socket owned by the app it asks for. */
    private fun ownerOf(protocol: Int, src: ByteArray, srcPort: Int, dst: ByteArray, dstPort: Int): Int = runCatching {
        connectivity.getConnectionOwnerUid(protocol, InetSocketAddress(InetAddress.getByAddress(src), srcPort),
            InetSocketAddress(InetAddress.getByAddress(dst), dstPort))
    }.getOrDefault(-1)

    /**
     * The answer from the network's own DNS servers, over TCP when it did not fit in UDP. The query
     * goes to the first two servers at once and the first answer is taken, so one server that does
     * not answer (often an IPv6 one the network does not route) costs no time; it is sent once more
     * when neither answered soon. [meanwhile] runs once the query is out.
     */
    private fun forward(query: ByteArray, meanwhile: () -> Unit): ByteArray? {
        var ran = false
        val once = { if (!ran) { ran = true; ignoringFailure(meanwhile) } }
        try {
            val current = snapshot
            val targets = current.servers.take(2)
            if (!current.allowPlainDns || targets.isEmpty() || query.size < 12) return null
            val (server, reply) = runCatching { udp(current, targets, query, once) }.getOrNull() ?: return null
            val truncated = DnsPacket.readMessage(reply)?.truncated == true
            return if (truncated) runCatching { tcp(server, current, query) }.getOrNull() ?: reply else reply
        } finally {
            once()
        }
    }

    private fun udp(
        current: NetworkSnapshot,
        targets: List<InetAddress>,
        query: ByteArray,
        sent: () -> Unit
    ): Pair<InetAddress, ByteArray>? {
        val socket = DatagramSocket()
        try {
            current.network?.bindSocket(socket)
            protect(socket)
            // Every initial send and retry is serialized with snapshot publication. Once a selected
            // network reports active/configured Private DNS, this check prevents further cleartext.
            fun send(): Boolean = synchronized(upstreamLock) {
                if (snapshot !== current || !current.allowPlainDns) return@synchronized false
                targets.forEach { ignoringFailure { socket.send(DatagramPacket(query, query.size, it, 53)) } }
                true
            }
            if (!send()) return null
            sent()
            val buffer = ByteArray(MAX_DNS)
            val start = System.currentTimeMillis()
            var resent = false
            while (true) {
                val elapsed = System.currentTimeMillis() - start
                if (elapsed >= UDP_TIMEOUT_MS) return null
                if (!resent && elapsed >= RESEND_MS) {
                    if (!send()) return null
                    resent = true
                }
                socket.soTimeout = ((if (resent) UDP_TIMEOUT_MS else RESEND_MS) - elapsed).toInt().coerceAtLeast(1)
                val packet = DatagramPacket(buffer, buffer.size)
                try { socket.receive(packet) } catch (_: java.net.SocketTimeoutException) { continue }
                if (packet.port != 53 || !DnsPacket.isAnswerTo(query, buffer, packet.length)) continue
                val from = packet.address
                if (targets.none { it == from }) continue
                return from to buffer.copyOf(packet.length)
            }
        } finally {
            socket.close()
        }
    }

    private fun tcp(server: InetAddress, current: NetworkSnapshot, query: ByteArray): ByteArray =
        Socket().use { socket ->
            current.network?.bindSocket(socket)
            protect(socket)
            socket.soTimeout = TCP_TIMEOUT_MS
            socket.connect(InetSocketAddress(server, 53), TCP_TIMEOUT_MS)
            // Connect alone carries no DNS payload. Check policy immediately before writing it.
            synchronized(upstreamLock) {
                check(snapshot === current && current.allowPlainDns) { "DNS forwarding paused by Private DNS policy" }
                DataOutputStream(socket.getOutputStream()).apply { writeShort(query.size); write(query); flush() }
            }
            val input = DataInputStream(socket.getInputStream())
            ByteArray(input.readUnsignedShort()).also {
                input.readFully(it)
                check(DnsPacket.isAnswerTo(query, it, it.size)) { "Unexpected DNS answer" }
            }
        }

    override fun onRevoke() {
        // Another VPN took over, or the user turned this one off in the system's settings.
        removeForeground()
        (application as MingjiApp).domains.onRevoked()
        shutdown()
        super.onRevoke()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        removeForeground()
        shutdown()
        ignoringFailure { connectivity.unregisterNetworkCallback(networkCallback) }
        ignoringFailure { connectivity.unregisterNetworkCallback(defaultNetworkCallback) }
        pool.shutdownNow()
        super.onDestroy()
    }

    /**
     * Re-reads current non-VPN networks' capabilities and LinkProperties from the system and applies
     * the current policy in place. Used when the app returns, exclusions change, and by the periodic
     * safety net: it neither restarts the foreground service nor reposts the running notification,
     * so a paused notification stays paused. Serialized by [lifecycleLock].
     */
    private fun refreshNow() {
        synchronized(lifecycleLock) {
            if (!startRequested || !(application as MingjiApp).domains.enabled.value) return
            refreshCurrentNetworksLocked()
            requestedExclusions = (application as MingjiApp).monitoring.exclusions.value.active.mapValues { it.value.uid }
            chooseLocked()
        }
    }

    /** Removes only the DNS VPN. The foreground service and network callbacks remain alive so a
     * Private DNS or network-state change can safely resume recording without another user action. */
    private fun closeTunnel() {
        reader?.interrupt(); reader = null
        ignoringFailure { tun?.close() }; tun = null; output = null
        tcpEndpoint?.clear(); tcpEndpoint = null
        _running.value = false
    }

    private fun shutdown() {
        synchronized(lifecycleLock) {
            startRequested = false
            closeTunnel()
            flusher?.shutdownNow(); flusher = null
            _serviceActive.value = false
            _privateDnsPaused.value = false
            _waitingForNetwork.value = false
            synchronized(upstreamLock) {
                snapshot = NetworkSnapshot(network = null, servers = emptyList(), allowPlainDns = false)
            }
            // The last chance to write what the store refused earlier; it waits for no retry interval.
            ignoringFailure { recorder.flush(force = true) }
        }
    }

    companion object {
        private const val TAG = "DomainVpnService"
        internal const val ACTION_STOP = "com.libai4hao.mingji.dns.STOP"
        /** Private addresses of this VPN; only the DNS address is routed into it. */
        private const val VPN_ADDRESS = "10.215.173.1"
        private const val DNS_ADDRESS = "10.215.173.2"
        private const val DNS_IP = 0x0AD7AD02
        private val DNS_IP_BYTES = DnsPacket.address(DNS_IP)
        private const val MTU = 1_500
        private const val MAX_PACKET = 65_535
        private const val MAX_DNS = 65535
        /** The resolver itself asks again after about 5 s; an answer later than this is of no use. */
        private const val UDP_TIMEOUT_MS = 4_000L
        private const val RESEND_MS = 1_000L
        private const val TCP_TIMEOUT_MS = 3_000
        private const val MAX_IN_FLIGHT = 64
        /** Safety net when a network callback is delayed or dropped during a default-network handover. */
        private const val NETWORK_RECHECK_MS = 1_000L

        private val _running = MutableStateFlow(false)
        /** The DNS-only VPN tunnel is currently established and forwarding permitted DNS. */
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private val _serviceActive = MutableStateFlow(false)
        /** The foreground service remains active even while the tunnel is safely paused. */
        val serviceActive: StateFlow<Boolean> = _serviceActive.asStateFlow()

        private val _failed = MutableStateFlow(false)
        /** The service was refused, or the VPN could not be set up: on, nothing is being recorded. */
        val failed: StateFlow<Boolean> = _failed.asStateFlow()

        private val _privateDnsPaused = MutableStateFlow(false)
        /** Recording is paused because Android requires encrypted DNS on the selected network. */
        val privateDnsPaused: StateFlow<Boolean> = _privateDnsPaused.asStateFlow()

        private val _waitingForNetwork = MutableStateFlow(false)
        /** There is no selected network with usable DNS servers, so the system resolver is left alone. */
        val waitingForNetwork: StateFlow<Boolean> = _waitingForNetwork.asStateFlow()

        /** A stop asked for while the interface was not up yet; applied when it comes up. */
        private val stopRequested = AtomicBoolean(false)

        /** The live service instance in this process, for in-place policy refreshes. */
        @Volatile private var instance: DomainVpnService? = null
        private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

        /** Starts the VPN as a foreground service; false when the system refused to start it. */
        fun start(context: Context): Boolean {
            // A new attempt: a stop kept from a moment when nothing was up belongs to the attempt before it.
            stopRequested.set(false)
            val started = runCatching {
                ContextCompat.startForegroundService(context, Intent(context, DomainVpnService::class.java))
            }.isSuccess
            if (!started) _failed.value = true
            return started
        }

        /**
         * Re-reads the current network state from the system while the service is active, without
         * restarting the foreground service. Called when the app returns to the screen and when
         * monitoring exclusions change.
         */
        fun refresh(context: Context) {
            if (!_serviceActive.value) return
            val app = context.applicationContext as? MingjiApp ?: return
            if (!app.domains.enabled.value) return
            val service = instance ?: return
            mainHandler.post { service.refreshNow() }
        }

        fun stop(context: Context) {
            _failed.value = false
            if (!_serviceActive.value) {
                // Nothing to send the stop to yet: it is kept, so that an attempt under way stops as
                // soon as its foreground service starts instead of recording with the setting off.
                stopRequested.set(true)
                return
            }
            ignoringFailure { context.startService(Intent(context, DomainVpnService::class.java).setAction(ACTION_STOP)) }
        }
    }
}

/**
 * Replaces each tracked network's capabilities and link properties with freshly read ones, or
 * drops the network when the system no longer reports both, as a safety net for delayed callbacks.
 */
internal fun <N : Any, C : Any, L : Any> refreshTracked(
    tracked: MutableMap<N, Pair<C?, L?>>,
    read: (N) -> Pair<C?, L?>?
) {
    for (network in tracked.keys.toList()) {
        val fresh = read(network)
        val caps = fresh?.first
        val link = fresh?.second
        if (caps == null || link == null) tracked.remove(network) else tracked[network] = caps to link
    }
}

/**
 * Lookups waiting to be stored: repeats of one name by one app within a flush are kept as one row
 * with a count, as an app asks the same name again and again.
 *
 * A batch leaves [pending] only once [write] has taken it. A store that cannot — a full disk, a lock
 * held elsewhere, a transaction that fails — hands it back to be merged with what came in meanwhile,
 * rather than losing what this phone observed; a store that keeps failing is asked again at growing
 * intervals instead of on every flush. A batch is kept whole: a row the store will not take means the
 * store, not that row, so nothing here retries one record apart from the rest.
 */
class DomainRecorder(private val write: (List<MingjiStore.Lookup>) -> Unit) {
    private val pending = LinkedHashMap<Triple<Int, String, Int>, MingjiStore.Lookup>()
    private var failures = 0
    private var nextAttempt = 0L
    /** Lookups dropped because [pending] was full while the store stayed unwritable. */
    private var dropped = 0

    fun add(t: Long, uid: Int, name: String, type: Int, answers: List<String>, rcode: Int) {
        // Reverse lookups name an address, not a place an app goes.
        if (name.isEmpty() || name.endsWith(".arpa")) return
        val key = Triple(uid, name, type)
        synchronized(pending) {
            val seen = pending[key]
            if (seen != null) {
                pending[key] = seen.copy(end = maxOf(seen.end, t), answers = (seen.answers + answers).distinct().take(MAX_ANSWERS),
                    rcode = rcode, count = seen.count + 1)
            } else {
                // A store unwritable for hours must not grow this map without end: the oldest name goes,
                // counted, and the newest stay.
                if (pending.size >= MAX_PENDING) { pending.remove(pending.keys.first()); dropped++ }
                pending[key] = MingjiStore.Lookup(t, t, uid, name, type, answers.take(MAX_ANSWERS), rcode, 1)
            }
        }
    }

    /**
     * Writes what is waiting. [now] is the caller's clock; [force] ignores the wait after a failure,
     * which the last flush as the service shuts down has no next attempt to spend it on.
     *
     * Synchronized because that last flush runs while the scheduled one may still be inside the store.
     */
    @Synchronized
    fun flush(now: Long = System.currentTimeMillis(), force: Boolean = false) {
        if (!force && now < nextAttempt) return
        val batch = synchronized(pending) { pending.values.toList().also { pending.clear() } }
        if (batch.isEmpty()) return
        runCatching { write(batch) }
            .onSuccess {
                failures = 0; nextAttempt = 0
                // Without this, a storm that filled the queue and then cleared would leave no trace.
                if (dropped > 0) { Log.w(TAG, "$dropped lookups were dropped while the queue was full"); dropped = 0 }
            }
            .onFailure { e ->
                synchronized(pending) { for (l in batch) requeue(l) }
                failures++
                nextAttempt = now + minOf(RETRY_MAX_MS, FLUSH_MS shl failures.coerceIn(1, 4))
                Log.w(TAG, "${batch.size} lookups not written, kept for another try" +
                    (if (dropped > 0) "; $dropped dropped while the queue was full" else ""), e)
            }
    }

    /** Puts a batch the store would not take back, merged by name with what came in meanwhile. */
    private fun requeue(l: MingjiStore.Lookup) {
        val key = Triple(l.uid, l.domain, l.type)
        val seen = pending[key]
        if (seen == null) { pending[key] = l; return }
        pending[key] = seen.copy(t = l.t, end = maxOf(seen.end, l.end), count = seen.count + l.count,
            answers = (l.answers + seen.answers).distinct().take(MAX_ANSWERS))
    }

    internal companion object {
        const val MAX_ANSWERS = 16
        /** How often the service flushes, and so how long the first wait after a failure is. */
        const val FLUSH_MS = 5_000L
        const val RETRY_MAX_MS = 60_000L
        /** What is held while the store refuses to write, one entry per name one app asked. */
        const val MAX_PENDING = 4_096
        const val TAG = "DomainRecorder"
    }
}
