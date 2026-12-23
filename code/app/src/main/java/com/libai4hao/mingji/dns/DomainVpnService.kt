// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.dns

import com.libai4hao.mingji.util.ignoringFailure
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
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
import android.os.PowerManager
import android.os.SystemClock
import android.system.OsConstants
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.app.ServiceCompat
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
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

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
    /** Unlike the lifecycle fields, read from query worker threads in [record]. */
    @Volatile private var startRequested = false
    private var requestedExclusions: Map<String, Int> = emptyMap()
    /** The message the foreground notification currently shows, so repeated callbacks do not repost it. */
    @Volatile private var noticeMessage: Int = -1
    /** Which tunnel is current, and how many reader exits in a row came right after establishment. */
    private val readerWatch = ReaderExitWatch()
    private val tcpTickScheduled = AtomicBoolean(false)
    @Volatile private var tcpTickFuture: ScheduledFuture<*>? = null
    private val rebuildCheckScheduled = AtomicBoolean(false)
    @Volatile private var recheckFuture: ScheduledFuture<*>? = null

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
            // A TUN whose reader is gone is no tunnel: close it before deciding whether to rebuild.
            // Its exit is counted exactly as the reader's posted report would count it, so a tick
            // that wins the race with that report cannot skip the rapid-exit streak.
            if (tun != null && reader?.isAlive != true) {
                val exits = accountReaderExitLocked(readerWatch.generation, cause = null)
                if (exits != null && readerExitRecovery(exits) == ReaderExitRecovery.Fail) {
                    failServiceLocked()
                    return
                }
            } else if (tun != null && excludedPackages != requestedExclusions) {
                closeTunnel()
            }
            // One gate for every caller: after a tunnel's reader died, neither this check nor a
            // network callback rebuilds it until a second has passed; the waiting is ended by an
            // explicit delayed check, not only by the periodic recheck.
            val nowElapsed = SystemClock.elapsedRealtime()
            val waitForRebuild = tun == null && !readerWatch.canRebuild(nowElapsed)
            if (waitForRebuild) scheduleRebuildCheck(readerWatch.rebuildWaitMs(nowElapsed))
            if (tun == null && !waitForRebuild && !establish(requestedExclusions)) {
                failServiceLocked()
                return
            }
            if (!waitForRebuild) _failed.value = false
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
        if (!DomainNotice.allowed(this)) return
        val manager = NotificationManagerCompat.from(this)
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
        flusher = Executors.newSingleThreadScheduledExecutor()
        flusher?.scheduleWithFixedDelay({ ignoringFailure { recorder.flush(); recorderCounters = recorder.counters() } }, DomainRecorder.FLUSH_MS,
            DomainRecorder.FLUSH_MS, TimeUnit.MILLISECONDS)
        // TCP timeout handling is scheduled by [scheduleTcpTick] only while a TCP connection exists.
        // Network callbacks can be delayed or dropped across a default-network handover (for
        // example while the app is in the background). Re-read the system state regularly so
        // a paused recording resumes, and a running one notices encryption, without waiting
        // for the next UI visit; the interval follows the screen state.
        scheduleNetworkRecheck()
        instance = this
    }

    /** Schedules the next fallback network recheck, taking the interval from the current screen state. */
    private fun scheduleNetworkRecheck() {
        val scheduler = flusher ?: return
        val interactive = getSystemService(PowerManager::class.java)?.isInteractive != false
        val future = runCatching {
            scheduler.schedule({
                recheckFuture = null
                ignoringFailure { refreshNow() }
                scheduleNetworkRecheck()
            }, networkRecheckMs(interactive), TimeUnit.MILLISECONDS)
        }.getOrNull() ?: return
        if (flusher == null) future.cancel(false) else recheckFuture = future
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Stopped from the notification: the setting follows, or it would read as on with
            // nothing recorded and start again the next time the app comes to the screen.
            DomainNotice.cancelStopped(this)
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
        // An explicit start clears the notice left by an earlier failure.
        DomainNotice.cancelStopped(this)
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
        val generation = readerWatch.established(SystemClock.elapsedRealtime())
        tun = fd
        output = FileOutputStream(fd.fileDescriptor)
        val input = FileInputStream(fd.fileDescriptor)
        val tcp = DnsTcp(SystemClock::elapsedRealtime, ::writePacket, ::answerTcp, onActive = ::scheduleTcpTick)
        tcpEndpoint = tcp
        reader = Thread({ readLoop(input, tcp, generation) }, "dns-vpn").apply { start() }
        _running.value = true
        return true
    }

    private fun readLoop(input: FileInputStream, tcp: DnsTcp, generation: Long) {
        val buffer = ByteArray(MAX_PACKET)
        var cause: Throwable? = null
        runCatching {
            while (!Thread.currentThread().isInterrupted) {
                val n = input.read(buffer)
                if (n < 0) return@runCatching // end of the interface: looping on it would spin until the thread is interrupted
                if (n == 0) continue
                val datagram = DnsPacket.readUdp4(buffer, n)
                if (datagram != null) {
                    if (datagram.dstPort == 53 && datagram.dst.contentEquals(DNS_IP_BYTES)) {
                        if (!submit { answerUdp(datagram) }) {
                            dnsRejectedInFlight.incrementAndGet()
                            Log.w(TAG, "dns over udp dropped: more than $MAX_IN_FLIGHT queries in flight")
                        }
                    }
                } else {
                    DnsPacket.readTcp4(buffer, n)?.takeIf { it.dstPort == 53 && it.dst == DNS_IP }?.let(tcp::receive)
                }
            }
        }.onFailure { cause = it }
        // The reader thread only reports; closing and rebuilding stay under the lifecycle lock.
        reportReaderExit(generation, cause)
    }

    private fun reportReaderExit(generation: Long, cause: Throwable?) {
        mainHandler.post { onReaderExited(generation, cause) }
    }

    private fun onReaderExited(generation: Long, cause: Throwable?) = synchronized(lifecycleLock) {
        val exits = accountReaderExitLocked(generation, cause) ?: return@synchronized
        when (readerExitRecovery(exits)) {
            ReaderExitRecovery.Fail -> failServiceLocked()
            ReaderExitRecovery.Rebuild -> {
                // chooseLocked() waits out the recheck interval after the exit before rebuilding.
                if ((application as MingjiApp).domains.enabled.value) chooseLocked()
            }
        }
    }

    /**
     * Counts an unexpected reader exit and closes its tunnel. Both the reader's posted report and
     * [chooseLocked]'s own detection of a dead reader come here, so whichever runs first accounts
     * for the exit and the other then sees a stale generation instead of skipping the streak.
     * Caller holds [lifecycleLock], and the tunnel named by [generation] has not been closed yet.
     */
    private fun accountReaderExitLocked(generation: Long, cause: Throwable?): Int? {
        if (!readerExitApplies(generation, readerWatch.generation, startRequested)) return null
        val now = SystemClock.elapsedRealtime()
        val exits = readerWatch.onReaderExit(generation, now) ?: return null
        readerExits.incrementAndGet()
        Log.w(TAG, "dns-vpn reader exited unexpectedly (exit $exits); closing tunnel", cause)
        // Advances the generation, so a late report from this same reader is ignored.
        closeTunnel()
        return exits
    }

    /**
     * Stops recording after the reader failed again and again, or the tunnel could not be set up.
     * The foreground notification is removed with the service, so a plain dismissible notice says
     * recording stopped while the app is in the background.
     */
    private fun failServiceLocked() {
        startRequested = false
        _failed.value = true
        removeForeground()
        DomainNotice.notifyStopped(this)
        stopSelf()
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

    /**
     * Runs [DnsTcp.tick] a quarter second from now while there is a connection to serve; the last
     * tick that finds none stops the timer, and [DnsTcp] wakes it again when a connection opens.
     */
    private fun scheduleTcpTick() {
        if (!tcpTickScheduled.compareAndSet(false, true)) return
        val scheduler = flusher
        val future = scheduler?.let {
            runCatching { it.schedule({ ignoringFailure { tcpTick() } }, TCP_TICK_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        }
        if (future == null) {
            tcpTickScheduled.set(false)
        } else {
            tcpTickFuture = future
        }
    }

    private fun tcpTick() {
        tcpTickFuture = null
        tcpTickScheduled.set(false)
        val tcp = tcpEndpoint ?: return
        ignoringFailure { tcp.tick() }
        if (tcp.hasConnections()) scheduleTcpTick()
    }

    /** Stops the pending TCP tick, if any, so a tunnel opened later does not wait for the old timer. */
    private fun cancelTcpTick() {
        tcpTickFuture?.cancel(false)
        tcpTickFuture = null
        tcpTickScheduled.set(false)
    }

    /** After a reader died, rebuild explicitly once the wait is over instead of relying on the recheck tick. */
    private fun scheduleRebuildCheck(delayMs: Long) {
        if (!rebuildCheckScheduled.compareAndSet(false, true)) return
        val scheduler = flusher
        val queued = scheduler != null && runCatching {
            scheduler.schedule({ ignoringFailure { rebuildCheck() } }, delayMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        }.isSuccess
        if (!queued) rebuildCheckScheduled.set(false)
    }

    private fun rebuildCheck() {
        rebuildCheckScheduled.set(false)
        refreshNow()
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
        dnsRejectedInFlight.incrementAndGet()
        Log.w(TAG, "dns over tcp dropped: more than $MAX_IN_FLIGHT queries in flight")
        complete(null)
    }

    private fun answerTcpQuery(peer: DnsPacket.TcpSegment, message: ByteArray, complete: (ByteArray?) -> Unit) {
        val t = System.currentTimeMillis()
        val uid = ownerOf(OsConstants.IPPROTO_TCP, DnsPacket.address(peer.src), peer.srcPort,
            DnsPacket.address(peer.dst), peer.dstPort)
        val current = snapshot
        val reply = if (!current.allowPlainDns) null else
            current.servers.take(2).firstNotNullOfOrNull { server ->
                runCatching { tcp(server, current, message) }
                    .onFailure { if (it is java.net.SocketTimeoutException) dnsForwardTimeouts.incrementAndGet() }
                    .getOrNull()
            }
        complete(reply)
        record(t, uid, message, reply)
    }

    private fun record(t: Long, uid: Int, message: ByteArray, reply: ByteArray?) {
        // A query that was already in flight when the service stopped must not add lookups after
        // the final flush has drained the recorder.
        if (!startRequested) return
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
            return if (truncated) runCatching { tcp(server, current, query) }
                .onFailure { if (it is java.net.SocketTimeoutException) dnsForwardTimeouts.incrementAndGet() }
                .getOrNull() ?: reply else reply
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
                if (elapsed >= UDP_TIMEOUT_MS) { dnsForwardTimeouts.incrementAndGet(); return null }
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
        // Nothing to close while paused: repeated ticks must not churn the generation or the streak.
        if (tun == null && reader == null && tcpEndpoint == null) return
        readerWatch.closed(SystemClock.elapsedRealtime())
        reader?.interrupt(); reader = null
        ignoringFailure { tun?.close() }; tun = null; output = null
        tcpEndpoint?.clear(); tcpEndpoint = null
        cancelTcpTick()
        _running.value = false
    }

    private fun shutdown() {
        synchronized(lifecycleLock) {
            startRequested = false
            closeTunnel()
            recheckFuture?.cancel(false)
            recheckFuture = null
            val scheduler = flusher
            flusher = null
            _serviceActive.value = false
            _privateDnsPaused.value = false
            _waitingForNetwork.value = false
            synchronized(upstreamLock) {
                snapshot = NetworkSnapshot(network = null, servers = emptyList(), allowPlainDns = false)
            }
            // The last chance to write what the store refused earlier waits for no retry interval.
            // It runs off the caller's thread, on the flusher thread, so a busy database cannot
            // block the main-thread service callback or hold the lifecycle lock while it waits.
            runFinalFlush(scheduler) { ignoringFailure { recorder.flush(force = true) } }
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
        /**
         * Safety net when a network callback is delayed or dropped during a default-network handover.
         * Screen on checks more often; screen off leaves the phone alone for longer because the
         * callbacks remain the main path and the screen being off usually means no interactive use.
         */
        internal const val NETWORK_RECHECK_INTERACTIVE_MS = 5_000L
        internal const val NETWORK_RECHECK_IDLE_MS = 30_000L
        internal fun networkRecheckMs(interactive: Boolean): Long =
            if (interactive) NETWORK_RECHECK_INTERACTIVE_MS else NETWORK_RECHECK_IDLE_MS
        /** Wait before rebuilding after an unexpected reader exit, so no path retries in a tight loop. */
        internal const val READER_REBUILD_WAIT_MS = 1_000L
        /** How often TCP connections are sent retransmissions and timed out, while any exist. */
        private const val TCP_TICK_MS = 250L
        /** A reader exit this soon after establishment counts toward [MAX_RAPID_READER_EXITS]. */
        internal const val RAPID_READER_EXIT_MS = 5_000L
        /** Rapid exits in a row that turn a failing tunnel into a stopped, failed service. */
        internal const val MAX_RAPID_READER_EXITS = 3

        private val dnsRejectedInFlight = AtomicLong()
        private val dnsForwardTimeouts = AtomicLong()
        private val readerExits = AtomicLong()

        /** Cumulative counters since this process's service started; reset only by process death. */
        internal data class Metrics(val dnsRejectedInFlight: Long, val dnsForwardTimeouts: Long, val readerExits: Long)

        internal fun metrics() = Metrics(
            dnsRejectedInFlight = dnsRejectedInFlight.get(),
            dnsForwardTimeouts = dnsForwardTimeouts.get(),
            readerExits = readerExits.get()
        )

        /** Updated by the flusher so the report can show recorder drops and store write failures. */
        @Volatile private var recorderCounters: DomainRecorder.Counters? = null

        /** One line for the in-app problem report; no recorded names or events. */
        internal fun diagnostics(): String {
            val metrics = metrics()
            val recorder = recorderCounters
            return "rejectedInFlight=${metrics.dnsRejectedInFlight} forwardTimeouts=${metrics.dnsForwardTimeouts} " +
                "readerExits=${metrics.readerExits} " +
                (if (recorder == null) "recorder=not started" else
                    "lookupsDroppedOnAdd=${recorder.droppedOnAdd} lookupsDroppedOnRequeue=${recorder.droppedFromRequeue} " +
                    "storeWriteFailures=${recorder.writeFailures}")
        }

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
            // Turning recording off in the app also clears any "stopped after a failure" notice.
            DomainNotice.cancelStopped(context)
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
 * Which tunnel a late reader-exit report belongs to, and how many exits in a row came shortly after
 * establishment. Kept separate from the service so the interleaving of a reader's posted report with
 * the periodic check that noticed the same dead reader can be tested without Android.
 */
internal class ReaderExitWatch {
    var generation = 0L
        private set
    /** Elapsed time when the current TUN was established, for rate-limiting recovery. */
    var establishedAt = 0L
        private set
    private var rapidExits = 0
    /** When the last unexpected exit was counted; rebuilding waits one recheck interval after it. */
    private var lastUnexpectedExitAt = Long.MIN_VALUE

    /** Records a newly established tunnel and returns the generation its reader reports with. */
    fun established(now: Long): Long {
        generation++
        establishedAt = now
        lastUnexpectedExitAt = Long.MIN_VALUE
        return generation
    }

    /** Counts an exit of the current tunnel; null for a stale or already-counted report. */
    fun onReaderExit(exitGeneration: Long, now: Long): Int? {
        if (exitGeneration != generation) return null
        rapidExits = nextRapidReaderExits(rapidExits, now - establishedAt)
        lastUnexpectedExitAt = now
        return rapidExits
    }

    /** False for one recheck interval after an unexpected exit, so no path rebuilds in a tight loop. */
    fun canRebuild(now: Long): Boolean =
        lastUnexpectedExitAt == Long.MIN_VALUE || now - lastUnexpectedExitAt >= DomainVpnService.READER_REBUILD_WAIT_MS

    /** How long until [canRebuild] turns true; 0 when a rebuild is allowed already. */
    fun rebuildWaitMs(now: Long): Long =
        if (lastUnexpectedExitAt == Long.MIN_VALUE) 0L
        else (DomainVpnService.READER_REBUILD_WAIT_MS - (now - lastUnexpectedExitAt)).coerceAtLeast(0L)

    /**
     * A tunnel was closed, normally or after its exit was counted: advance the generation so any
     * report for it is ignored, and end the streak when the tunnel had lived past the rapid window.
     */
    fun closed(now: Long) {
        generation++
        if (now - establishedAt > DomainVpnService.RAPID_READER_EXIT_MS) rapidExits = 0
    }
}

/**
 * Hands the last flush to [scheduler] (stopping its periodic tasks) or, when none is usable any
 * more, to a one-off thread, so the caller never waits for the database. A shutdown executor rejects
 * the task; the fallback still runs the flush.
 */
internal fun runFinalFlush(scheduler: ScheduledExecutorService?, flush: Runnable) {
    if (scheduler != null && runCatching {
            scheduler.execute(flush)
            scheduler.shutdown()
        }.isSuccess) return
    Thread(flush, "dns-last-flush").start()
}

internal enum class ReaderExitRecovery { Rebuild, Fail }

/** Whether a reader exit belongs to the tunnel this service currently owns. */
internal fun readerExitApplies(exitGeneration: Long, currentGeneration: Long, startRequested: Boolean): Boolean =
    startRequested && exitGeneration == currentGeneration

/** Counts reader exits soon after establishment in a row; a tunnel that lived longer starts a new streak. */
internal fun nextRapidReaderExits(previous: Int, sinceEstablishMs: Long): Int =
    if (sinceEstablishMs in 0..DomainVpnService.RAPID_READER_EXIT_MS) previous + 1 else 1

/** A reader that keeps dying right after the tunnel is made is a failure, not a loop to retry forever. */
internal fun readerExitRecovery(rapidExits: Int): ReaderExitRecovery =
    if (rapidExits >= DomainVpnService.MAX_RAPID_READER_EXITS) ReaderExitRecovery.Fail else ReaderExitRecovery.Rebuild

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
    internal data class DropCounters(val fromNewLookups: Long, val fromRefusedBatches: Long) {
        val total: Long get() = fromNewLookups + fromRefusedBatches
    }

    /** Cumulative since the recorder was made, for the diagnostics report. */
    internal data class Counters(val droppedOnAdd: Long, val droppedFromRequeue: Long, val writeFailures: Long)

    private data class Entry(val lookup: MingjiStore.Lookup, val seq: Long)
    private enum class Source { New, Requeue }

    private val pending = LinkedHashMap<Triple<Int, String, Int>, Entry>()
    private var nextSeq = 0L
    private var failures = 0
    private var nextAttempt = 0L
    /** Lookups dropped to make room for a new observation while [pending] was full. */
    private var droppedOnAdd = 0L
    /** Lookups from a refused batch dropped on requeue because [pending] was full of newer ones. */
    private var droppedFromRequeue = 0L
    private var totalDroppedOnAdd = 0L
    private var totalDroppedFromRequeue = 0L
    private var writeFailures = 0L

    fun add(t: Long, uid: Int, name: String, type: Int, answers: List<String>, rcode: Int) {
        // Reverse lookups name an address, not a place an app goes.
        if (name.isEmpty() || name.endsWith(".arpa")) return
        val lookup = MingjiStore.Lookup(t, t, uid, name, type, answers.take(MAX_ANSWERS), rcode, 1)
        synchronized(pending) { insertBoundedLocked(lookup, Source.New) }
    }

    /** The drops accumulated since the last successful flush; both paths share the same limit. */
    internal fun dropCounters(): DropCounters = synchronized(pending) {
        DropCounters(droppedOnAdd, droppedFromRequeue)
    }

    internal fun counters(): Counters = synchronized(pending) {
        Counters(totalDroppedOnAdd, totalDroppedFromRequeue, writeFailures)
    }

    /**
     * The only way into [pending]: an existing key is merged, and when the queue is full a new key
     * is admitted only if it is newer than the oldest observation held (smallest end, then earliest
     * insertion); otherwise the candidate itself is dropped. Callers hold the [pending] lock. A
     * refused batch is merged before its new keys are bounded, so merging never costs a row and a
     * store unwritable for hours cannot grow the queue without end.
     */
    private fun insertBoundedLocked(l: MingjiStore.Lookup, source: Source) {
        val key = Triple(l.uid, l.domain, l.type)
        val seen = pending[key]
        if (seen != null) {
            pending[key] = seen.copy(lookup = merge(seen.lookup, l, source))
            return
        }
        if (pending.size >= MAX_PENDING) {
            var oldestKey: Triple<Int, String, Int>? = null
            var oldestEnd = Long.MAX_VALUE
            var oldestSeq = Long.MAX_VALUE
            for ((candidate, entry) in pending) {
                val end = entry.lookup.end
                if (end < oldestEnd || (end == oldestEnd && entry.seq < oldestSeq)) {
                    oldestKey = candidate
                    oldestEnd = end
                    oldestSeq = entry.seq
                }
            }
            // Keep the newest observations: a new observation ties as newer than what is held, while
            // a requeued observation from before the flush loses a tie to what came in meanwhile.
            val candidateIsOldest = oldestKey == null || l.end < oldestEnd ||
                (l.end == oldestEnd && source == Source.Requeue)
            if (candidateIsOldest) {
                when (source) {
                    Source.New -> { droppedOnAdd++; totalDroppedOnAdd++ }
                    Source.Requeue -> { droppedFromRequeue++; totalDroppedFromRequeue++ }
                }
                return
            }
            pending.remove(oldestKey) // non-null: candidateIsOldest is false only when a key was found
            when (source) {
                Source.New -> { droppedOnAdd++; totalDroppedOnAdd++ }
                Source.Requeue -> { droppedFromRequeue++; totalDroppedFromRequeue++ }
            }
        }
        pending[key] = Entry(l, nextSeq++)
    }

    /**
     * Puts a refused batch back in one pass: merge what came in meanwhile, add the rest, then trim
     * once to [MAX_PENDING]. Merging first means no row costs a slot before its duplicate is folded
     * in. Trimming once keeps the newest observations by the same rule [insertBoundedLocked] uses
     * (largest end first; on a tie a new observation beats a requeued one, then the later insertion
     * wins), in O(n log n) over at most 2 * [MAX_PENDING] entries instead of scanning the full
     * queue once per requeued key. Every trimmed entry was pushed out by the requeue, so the
     * overflow is counted as dropped from the refused batch, as the one-by-one path counted it.
     */
    private fun requeueLocked(batch: List<MingjiStore.Lookup>) {
        val requeued = HashSet<Triple<Int, String, Int>>()
        for (l in batch) {
            val key = Triple(l.uid, l.domain, l.type)
            val seen = pending[key]
            if (seen != null) {
                pending[key] = seen.copy(lookup = merge(seen.lookup, l, Source.Requeue))
            } else {
                pending[key] = Entry(l, nextSeq++)
                requeued += key
            }
        }
        val overflow = pending.size - MAX_PENDING
        if (overflow <= 0) return
        val victims = pending.entries.sortedWith(
            compareBy<Map.Entry<Triple<Int, String, Int>, Entry>> { it.value.lookup.end }
                .thenBy { if (it.key in requeued) 0 else 1 }
                .thenBy { it.value.seq }
        ).take(overflow)
        for (victim in victims) pending.remove(victim.key)
        droppedFromRequeue += overflow
        totalDroppedFromRequeue += overflow
    }

    /** Merges two observations of one name: time range and count add up, the later answer decides rcode. */
    private fun merge(seen: MingjiStore.Lookup, incoming: MingjiStore.Lookup, source: Source): MingjiStore.Lookup {
        val incomingIsLater = incoming.end > seen.end || (incoming.end == seen.end && source == Source.New)
        val earlier = if (incomingIsLater) seen else incoming
        val later = if (incomingIsLater) incoming else seen
        return seen.copy(
            t = minOf(seen.t, incoming.t),
            end = maxOf(seen.end, incoming.end),
            answers = (earlier.answers + later.answers).distinct().take(MAX_ANSWERS),
            rcode = later.rcode,
            count = seen.count + incoming.count
        )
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
        val batch = synchronized(pending) { pending.values.map { it.lookup }.also { pending.clear() } }
        if (batch.isEmpty()) return
        runCatching { write(batch) }
            .onSuccess {
                failures = 0; nextAttempt = 0
                val drops = synchronized(pending) {
                    DropCounters(droppedOnAdd, droppedFromRequeue).also {
                        droppedOnAdd = 0; droppedFromRequeue = 0
                    }
                }
                // Without this, a storm that filled the queue and then cleared would leave no trace.
                if (drops.total > 0) {
                    Log.w(TAG, "${drops.total} lookups were dropped while the queue was full" +
                        " (new=${drops.fromNewLookups}, requeued=${drops.fromRefusedBatches})")
                }
            }
            .onFailure { e ->
                val drops = synchronized(pending) {
                    requeueLocked(batch)
                    DropCounters(droppedOnAdd, droppedFromRequeue)
                }
                failures++
                writeFailures++
                nextAttempt = now + minOf(RETRY_MAX_MS, FLUSH_MS shl failures.coerceIn(1, 4))
                Log.w(TAG, "${batch.size} lookups not written, kept for another try" +
                    (if (drops.total > 0) "; ${drops.total} dropped while the queue was full" +
                        " (new=${drops.fromNewLookups}, requeued=${drops.fromRefusedBatches})" else ""), e)
            }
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
