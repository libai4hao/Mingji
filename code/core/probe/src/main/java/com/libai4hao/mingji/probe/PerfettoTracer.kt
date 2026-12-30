// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import com.libai4hao.mingji.util.ignoringFailure
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.TimeUnit

/**
 * Runs consecutive, slightly overlapping Perfetto sessions for two independent records: calls to
 * selected system-service methods, and packet metadata (Android 14+) that gives each connection
 * its byte counts. Each finished trace is read once and deleted; only matching calls, folded per
 * minute, reach the spool, and packet bytes go to [connections]. Tracing reads trace points that
 * already exist; it does not change how any process runs.
 */
internal class PerfettoTracer(
    private val packageName: String,
    private val spool: EventSpool,
    private val states: UidStates,
    private val connections: ConnectionWatcher,
    private val register: (Process) -> Unit,
    private val unregister: (Process) -> Unit
) : Thread("perfetto-tracer"), ProbeCollector {
    override val id = "tracer"
    init { isDaemon = true }

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock = java.lang.Object()
    @Volatile private var callsOn = false
    @Volatile private var packetsOn = false
    /** What the last configuration asked for, before the platform's limits are applied. */
    @Volatile private var callsWanted = false
    @Volatile private var packetsWanted = false

    private class Perfetto(val available: Boolean, val packetSource: Boolean)
    /** Asked once, as the capability check does; warmed on this thread so a binder call never blocks on it. */
    private val perfetto: Perfetto by lazy {
        runCatching {
            val result = Shell.run(listOf("perfetto", "--query"))
            Perfetto(available = result.exitCode == 0, packetSource = result.exitCode == 0 && result.output.contains(PACKET_SOURCE))
        }.getOrDefault(Perfetto(false, false))
    }
    /** Whether the platform registered the packet data source at all. */
    val packetSourceRegistered: Boolean get() = perfetto.packetSource
    /** Whether this phone has a working Perfetto. */
    val perfettoAvailable: Boolean get() = perfetto.available
    /** What a configuration asked for; a thread that has ended cannot serve it any more. */
    val enabled: Boolean get() = callsOn || packetsOn
    val callsRequested: Boolean get() = callsWanted
    val packetsRequested: Boolean get() = packetsWanted
    val callsRecorded: Boolean get() = callsOn
    val packetsRecorded: Boolean get() = packetsOn
    /** False once the thread has ended or been told to: no configuration can make it trace again. */
    val canRecord: Boolean get() = isAlive && !finishing
    /** Exact "IInterface.method" selections grouped by interface, and interfaces selecting every method. */
    @Volatile private var methodsByInterface: Map<String, Set<String>> = emptyMap()
    @Volatile private var interfaces: Set<String> = emptySet()
    /** Processes hosting content providers named in the rules, and IContentProvider transaction codes. */
    @Volatile private var providerHosts: Set<String> = emptySet()
    @Volatile private var providerCodes: Map<Int, String> = emptyMap()
    private var sessionCounter = 0
    private var watermarkNs = 0L
    private var packetWatermarkNs = 0L
    /**
     * The buffer a finished trace is read into, kept across sessions and grown only when a trace
     * needs more room ([readTraceInto]). Only the tracer thread reads a trace, so it needs no lock.
     */
    private var traceBuffer = ByteArray(0)
    private val clients = HashMap<Int, Client?>()
    private val buckets = LinkedHashMap<CallKey, ObservationBucket>()
    @Volatile private var finishing = false
    @Volatile private var incomplete = false
    /** The last break written as a note, so one break is not written once per failed bucket. */
    @Volatile private var lastGapOperation: String? = null
    @Volatile private var lastGapAt = 0L
    /** The perfetto started and not yet reaped; asked to stop on a stop, forced only if it will not end. */
    @Volatile private var active: Process? = null
    /**
     * The session whose output the tracer thread is draining. Not the same as [active]: the next
     * session is started before this one is drained, so a stop has to ask both processes to end.
     */
    @Volatile private var draining: Process? = null
    /**
     * The stretch in which no trace was being recorded, kept on the tracer thread: a note with both
     * ends goes out when a trace is read again or the tracer stops switching tracing on and off.
     * Covers the failures whose stretch is known: a session that could not be started, a trace
     * that could not be read, and a real gap between two sessions. Breaks of unknown stretch
     * ([markIncomplete]) are noted at once instead.
     */
    private val gaps = CollectorGaps(spool, ProbeProtocol.TRACE_GAP)

    /** [thread] is the calling thread's name, which often tells an SDK apart from its host app. */
    private data class Client(val pid: Int, val uid: Int, val process: String, val thread: String?)
    private data class CallKey(val uid: Int, val pid: Int?, val process: String?, val thread: String?, val iface: String, val method: String)

    /**
     * [selected] holds "IInterface.method" or "IInterface.*"; an empty set stops call tracing.
     * [packets] needs the platform's packet data source, which exists from Android 14.
     */
    override fun configure(config: JSONObject) {
        val calls = config.optJSONObject("calls")
        val methodNames = calls?.optJSONArray("methods") ?: org.json.JSONArray()
        val network = config.optJSONObject("network")
        val selected = (0 until methodNames.length()).map { methodNames.getString(it) }
        val providerOperations = calls?.optJSONObject("providerOperations")?.let { o ->
            o.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { it to o.getString(k) } }.toMap()
        }.orEmpty()
        val callsRequested = calls?.optBoolean("enabled") == true
        val packets = network?.optBoolean("enabled") == true && network.optBoolean("packets")
        val exactMethods = HashMap<String, MutableSet<String>>()
        val wildcardInterfaces = HashSet<String>()
        for (name in selected) {
            // Provider rules name a host process, not a Binder interface; they are matched separately.
            if (name.startsWith(PROVIDER_PREFIX)) continue
            val dot = name.lastIndexOf('.')
            if (dot <= 0) continue
            val iface = name.substring(0, dot)
            val method = name.substring(dot + 1)
            if (method == "*") wildcardInterfaces += iface else exactMethods.getOrPut(iface) { HashSet() } += method
        }
        synchronized(lock) {
            methodsByInterface = exactMethods
            providerHosts = selected.filter { it.startsWith(PROVIDER_PREFIX) }
                .map { it.removePrefix(PROVIDER_PREFIX).substringBeforeLast('.') }.toSet()
            providerCodes = providerOperations
            interfaces = wildcardInterfaces
            callsWanted = callsRequested
            packetsWanted = packets
            callsOn = callsRequested && selected.isNotEmpty()
            // Some ROMs ship Android 14+ without the data source; byte counts are then unknown, not zero.
            packetsOn = packets && android.os.Build.VERSION.SDK_INT >= 34 && packetSourceRegistered
            connections.countingBytes = packetsOn
            lock.notifyAll()
        }
        ProbeMain.log("call tracing ${if (callsOn) "on, ${selected.size} methods" else "off"}, " +
            "packet trace ${if (packetsOn) "on" else "off"}")
    }

    override fun health(into: JSONObject) {
        into.put("tracer", JSONObject()
            .put("perfetto", perfettoAvailable)
            .put("callsWanted", callsRequested).put("callsOn", callsRecorded)
            .put("packetsWanted", packetsRequested).put("packetsOn", packetsRecorded)
            .put("packetSource", packetSourceRegistered))
    }

    override val needsRestart: Boolean get() = enabled && !canRecord

    override fun run() {
        removeLeftoverTraces()
        // Pays for the one-time platform query here, off the binder thread that capabilities() runs on.
        runCatching { perfetto }
        var running: Session? = null
        try {
            while (!finishing) {
                if (!enabled) {
                    running?.let { finish(it) }
                    running = null
                    // Tracing was switched off on purpose: a break in the record still open ends here.
                    gaps.close(System.currentTimeMillis())
                    buckets.values.forEach(::flush)
                    buckets.clear()
                    synchronized(lock) { while (!enabled && !finishing) lock.wait() }
                    continue
                }
                val current = running ?: startSession()
                if (current == null) {
                    if (!finishing) {
                        // No session could be started: nothing is recorded until one is, and each
                        // retry that fails as well extends the same stretch.
                        val now = System.currentTimeMillis()
                        gaps.miss(now, now, "trace start")
                        waitUntilFinishing(RETRY_MS)
                    }
                    continue
                }
                // Start the next session before this one ends so no call falls between them. The due time
                // is counted from this session's own start, not from when the last finish() returned:
                // waiting 28 s after the previous trace was read made the boundaries drift and left blind
                // stretches no report could see (a session started late is noted as a TRACE_GAP in finish()).
                waitUntilFinishing(nextStartDelayMs(current.startedUptime, SystemClock.uptimeMillis()))
                val attempt = enabled && !finishing
                val next = if (attempt) startSession() else null
                finish(current, next)
                if (attempt && next == null && !finishing) {
                    // The next session failed to start: calls stop being recorded once the current trace ends.
                    val now = System.currentTimeMillis()
                    gaps.miss(now, now, "trace start")
                }
                running = next
            }
            running?.let { finish(it) }
            buckets.values.forEach(::flush)
            buckets.clear()
        } finally {
            // The tracer stopped: a stretch still open ends here (a stop during a break in the record).
            gaps.close(System.currentTimeMillis())
        }
    }

    /**
     * Waits on [SystemClock.uptimeMillis], the clock Perfetto's own `duration_ms` counts (it stops
     * while the device is suspended) and the one Object.wait() times out on. [SystemClock.elapsedRealtime]
     * would count time spent asleep, so a wake-up from configure() during Doze could end the wait early.
     */
    private fun waitUntilFinishing(ms: Long) {
        val end = SystemClock.uptimeMillis() + ms
        synchronized(lock) {
            var remaining = end - SystemClock.uptimeMillis()
            while (!finishing && remaining > 0) {
                lock.wait(remaining)
                remaining = end - SystemClock.uptimeMillis()
            }
        }
    }

    /**
     * Ends the tracing within [DRAIN_TIMEOUT_MS] plus [REAP_TIMEOUT_MS], well inside the wait the app
     * gives a stop. However this ends, the tracer is left switched off: its thread does not run again,
     * so a later configuration must not find it still tracing.
     */
    override fun finishRecording(): Boolean {
        // Perfetto stops and writes its trace when asked with SIGTERM; waiting out the remaining
        // `duration_ms` instead would kill a session that started less than DRAIN_TIMEOUT_MS ago,
        // losing its calls and marking a stop as partial even though it could be saved. Setting
        // [finishing] under [lock] and checking it in [startSession] keep a new session from being
        // started after this snapshot.
        synchronized(lock) {
            finishing = true
            lock.notifyAll()
        }
        signalPerfettoSessions()
        try {
            join(DRAIN_TIMEOUT_MS)
            if (isAlive) {
                // A perfetto that will not drain used to fail the whole stop, leaving the monitor
                // unstoppable. Kill every process this tracer holds: the one being drained and the
                // one started after it, whose read would otherwise block the thread for good.
                // The trace is reported incomplete; what was recorded stands.
                runCatching {
                    synchronized(lock) { listOfNotNull(draining, active) }.distinct().forEach { it.destroyForcibly() }
                }.onFailure { markIncomplete("trace kill", it) }
                markIncomplete("trace drain", IllegalStateException("Perfetto did not drain in time"))
                // Give the reader a moment to reap it, so its file and registration go away before this ends.
                join(REAP_TIMEOUT_MS)
            }
        } finally {
            synchronized(lock) {
                callsOn = false
                packetsOn = false
                connections.countingBytes = false
            }
        }
        return incomplete
    }

    /**
     * Asks the perfetto processes started by this probe to end with SIGTERM. Android's Process
     * does not expose its pid and Process.destroy() closes its pipes (the reader would then see an
     * IOException instead of the trace perfetto wrote), so the children are found in /proc.
     */
    private fun signalPerfettoSessions() {
        val ownPid = android.os.Process.myPid().toString()
        File("/proc").listFiles { file -> file.name.all(Char::isDigit) }.orEmpty().forEach { dir ->
            ignoringFailure {
                val stat = File(dir, "stat").readText()
                if (stat.substringAfterLast(')').trim().split(' ')[1] != ownPid) return@ignoringFailure
                val args = File(dir, "cmdline").readText().split('\u0000').filter { it.isNotEmpty() }
                if (args.firstOrNull()?.substringAfterLast('/') != "perfetto") return@ignoringFailure
                android.os.Process.sendSignal(dir.name.toInt(), SIGNAL_TERM)
            }
        }
    }

    /**
     * [startedUptime] is taken before the process is launched, on [SystemClock.uptimeMillis]: the
     * schedule of every later session is counted from it, so it is the start Perfetto's own duration
     * timer cannot precede.
     */
    private class Session(val process: Process, val file: File, val startedAt: Long, val startedUptime: Long)

    private fun startSession(): Session? = runCatching {
        val file = File(TRACE_DIRECTORY, "$packageName-calls-${sessionCounter++ % 4}.pftrace")
        file.delete()
        val startedAt = System.currentTimeMillis()
        synchronized(lock) {
            // A stop may have begun while this session was being prepared; then it must not start.
            if (finishing) return@runCatching null
            val startedUptime = SystemClock.uptimeMillis()
            val process = ProcessBuilder("perfetto", "--txt", "-c", "-", "-o", file.path)
                .redirectErrorStream(true).start()
            register(process)
            active = process
            try {
                process.outputStream.use { it.write(config().toByteArray()) }
                Session(process, file, startedAt, startedUptime)
            } catch (error: Exception) {
                process.destroy()
                unregister(process)
                active = null
                file.delete()
                throw error
            }
        }
    }.onFailure { failed("trace start", it) }.getOrNull()

    /** Marks the record incomplete and says so in the log; the caller notes where the record was missed. */
    private fun failed(operation: String, error: Throwable) {
        incomplete = true
        ProbeMain.log("$operation failed: ${error.javaClass.simpleName}")
    }

    /**
     * Drains [session] and records its trace. [next] is the session started before this one was
     * drained (null when no next session was started); its start against this trace's end says
     * whether the two overlapped, and a real gap between them is written as a TRACE_GAP note.
     */
    private fun finish(session: Session, next: Session? = null) {
        synchronized(lock) { draining = session.process }
        try {
            // Perfetto's own messages are drained and dropped in a reused small buffer: one
            // allocation the size of everything it printed served nothing.
            session.process.inputStream.use { input ->
                val sink = ByteArray(DRAIN_BUFFER_BYTES)
                while (input.read(sink) >= 0) continue
            }
            val eofUptime = SystemClock.uptimeMillis()
            // Bounded: a process that will not be reaped must not hold the tracer thread forever.
            val ended = session.process.waitFor(REAP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!ended) session.process.destroyForcibly()
            // A non-zero exit (an error, or a kill this side did not ask for) is an incomplete trace even
            // when the file has some bytes: only a session that finished on its own exit 0 counts.
            check(ended && session.process.exitValue() == 0) { "Perfetto did not finish successfully" }
            check(session.file.isFile && session.file.length() > 0L) { "Perfetto did not produce a trace" }
            val parseStarted = SystemClock.uptimeMillis()
            val (buffer, length) = readTraceInto(session.file, traceBuffer)
            traceBuffer = buffer
            record(traceBuffer, length, session.startedAt)
            // This session's trace was read: records were being kept from its start on, so a stretch
            // missed before it ends there and is noted with both ends.
            gaps.close(session.startedAt)
            val parseMs = SystemClock.uptimeMillis() - parseStarted
            val overlapMs = next?.let { eofUptime - it.startedUptime }
            ProbeMain.log("trace session ran=${eofUptime - session.startedUptime}ms exit=${eofUptime - session.startedUptime - SESSION_MS}ms " +
                "parse=${parseMs}ms" + (overlapMs?.let { " overlap=${it}ms" } ?: ""))
            // Nominal overlap is OVERLAP_MS; a boundary inside the tolerance is touching, anything
            // more is a stretch whose calls (and packet bytes) are lost, which the record must say.
            if (next != null && isTraceGap(eofUptime, next.startedUptime)) {
                val eofWall = wallAt(eofUptime, SystemClock.uptimeMillis(), System.currentTimeMillis())
                failed("trace gap", IllegalStateException("the next trace session started ${next.startedUptime - eofUptime} ms after the last one ended"))
                gaps.miss(eofWall, next.startedAt, "trace gap")
            }
        } catch (error: Exception) {
            // The trace of this session is missing: its calls and packet bytes are unrecorded from
            // the session's start until the next session's start (or now, when none is running).
            failed("trace read", error)
            gaps.miss(session.startedAt, next?.startedAt ?: System.currentTimeMillis(), "trace read")
        } finally {
            synchronized(lock) {
                unregister(session.process)
                if (draining === session.process) draining = null
                if (active === session.process) active = null
            }
            session.file.delete()
        }
    }

    private fun record(trace: ByteArray, length: Int, startedAt: Long) {
        if (packetsOn) {
            val packets = NetworkPackets.parse(trace, packetWatermarkNs, length = length)
            packetWatermarkNs = packets.watermarkNs
            // Trace timestamps use the boot clock.
            val offset = System.currentTimeMillis() - SystemClock.elapsedRealtimeNanos() / 1_000_000
            connections.addTraffic(packets.flows, startedAt) { ns -> offset + ns / 1_000_000 }
        }
        if (!callsOn) return
        val hostNames = HashMap<Int, String>()
        val result = BinderCalls.parse(trace, watermarkNs,
            selected = { iface, method -> iface in interfaces || methodsByInterface[iface]?.contains(method) == true },
            length = length,
            providerOperation = { pid, code ->
                // An unclaimed transaction with no matching host is cached as "", not null: getOrPut
                // recomputes a null value, which made every such transaction reread /proc/<pid>/cmdline.
                val host = hostNames.getOrPut(pid) { commandLine(pid)?.takeIf { it in providerHosts } ?: "" }
                val operation = providerCodes[code]
                if (host.isNotEmpty() && operation != null) "$PROVIDER_PREFIX$host" to operation else null
            })
        watermarkNs = result.watermarkNs
        // Kernel ring buffer overruns drop binder transactions before they reach the trace: the
        // calls recorded stand, and the gap is noted where the calls stop, like any other break.
        if (result.ftraceLost > 0) {
            markIncomplete("trace lost", IllegalStateException("ftrace lost ${result.ftraceLost} events"))
        }
        // Trace timestamps use the boot clock; convert once per trace.
        val offsetMs = System.currentTimeMillis() - SystemClock.elapsedRealtimeNanos() / 1_000_000
        // Thread ids are reused, so they are resolved afresh for every trace.
        clients.clear()
        val tree = result.tree
        for (call in result.calls) {
            val client = clients.getOrPut(call.clientTid) { fromTree(tree, call.clientTid) ?: resolve(call.clientTid) }
            // The monitor's own lookups are not part of the record.
            if (client?.pid == android.os.Process.myPid()) continue
            val uid = client?.uid ?: -1
            val t = offsetMs + call.timestampNs / 1_000_000
            if (spool.exclusions.blocksProcess(uid, client?.process, t)) continue
            val key = CallKey(uid, client?.pid, client?.process, client?.thread, call.iface, call.method)
            val observed = ObservationState(if (uid < 0) "unknown" else states.stateAt(uid, t), states.screenAt(t))
            val bucket = buckets[key]
            if (bucket?.add(t, observed, WINDOW_MS) == true) continue
            bucket?.let(::flush)
            val event = JSONObject().put("kind", "call").put("uid", uid).put("pid", client?.pid ?: -1)
                .put("process", client?.process).put("thread", client?.thread).put("iface", call.iface).put("method", call.method)
            buckets[key] = ObservationBucket(event, t, observed)
        }
        val now = System.currentTimeMillis()
        buckets.values.removeAll { bucket -> (now - bucket.first >= WINDOW_MS).also { if (it) flush(bucket) } }
    }

    private fun flush(bucket: ObservationBucket) {
        runCatching { spool.append(bucket.event()) }.onFailure { markIncomplete("trace write", it) }
    }

    /**
     * Notes a break in the record whose stretch is not known: ftrace ring buffer loss (the calls
     * recorded stand), a bucket that could not be written, or a stop that had to kill or outlast
     * its session. The note carries only the time it was seen; breaks with a known stretch are
     * collected in [gaps] and written with both ends. Throttled: a failure that repeats within a
     * minute (every bucket of a flush) is that same break.
     */
    private fun markIncomplete(operation: String, error: Throwable) {
        incomplete = true
        ProbeMain.log("$operation failed: ${error.javaClass.simpleName}")
        val now = System.currentTimeMillis()
        if (operation == lastGapOperation && now - lastGapAt < GAP_NOTE_INTERVAL_MS) return
        lastGapOperation = operation
        lastGapAt = now
        ignoringFailure {
            spool.append(JSONObject().put("kind", "monitor").put("state", ProbeProtocol.TRACE_GAP)
                .put("reason", operation).put("t", now))
        }
    }

    /** The caller as the trace recorded it; null when the trace has no entry for it. */
    private fun fromTree(tree: ProcessTreeScan.Tree, tid: Int): Client? {
        val thread = tree.threads[tid]
        val pid = thread?.pid ?: tid
        val process = tree.processes[pid] ?: return null
        return Client(pid, process.uid, process.name, thread?.name?.takeIf { tid != pid })
    }

    /** Thread to process and user, from /proc; a thread that has already exited stays unknown. */
    private fun resolve(tid: Int): Client? = runCatching {
        val status = File("/proc/$tid/status").readLines()
        fun field(name: String) = status.first { it.startsWith("$name:") }.substringAfter(':').trim().split(Regex("\\s+"))[0]
        val pid = field("Tgid").toInt()
        val uid = field("Uid").toInt()
        val process = commandLine(pid) ?: field("Name")
        val thread = if (tid == pid) null else runCatching { File("/proc/$tid/comm").readText().trim() }.getOrNull()
        Client(pid, uid, process, thread)
    }.getOrNull()

    private fun commandLine(pid: Int): String? =
        runCatching { File("/proc/$pid/cmdline").readText().substringBefore('\u0000') }.getOrNull()?.ifEmpty { null }

    /**
     * Packets get a buffer of their own: binder events are frequent enough to overwrite the
     * packet bundles in a shared ring buffer.
     */
    private fun config(): String = buildString {
        var packetBuffer = 0
        if (callsOn) {
            appendLine("buffers { size_kb: $BUFFER_KB fill_policy: RING_BUFFER }")
            packetBuffer = 1
        }
        if (packetsOn) appendLine("buffers { size_kb: $PACKET_BUFFER_KB fill_policy: RING_BUFFER }")
        if (callsOn) appendLine("""data_sources { config { name: "linux.ftrace" target_buffer: 0 ftrace_config {
          ftrace_events: "binder/binder_transaction"
          ftrace_events: "binder/binder_transaction_received"
          atrace_categories: "aidl"
        } } }""")
        // Reads /proc once for each process and thread that appears in the trace, so short-lived
        // callers keep their name and uid.
        if (callsOn) appendLine("""data_sources { config { name: "linux.process_stats" target_buffer: 0
          process_stats_config { scan_all_processes_on_start: false record_thread_names: true }
        } }""")
        // Interning off keeps each packet context inline; busy flows are summed into bundles.
        if (packetsOn) appendLine("""data_sources { config { name: "android.network_packets" target_buffer: $packetBuffer
          network_packet_trace_config { poll_ms: $PACKET_POLL_MS aggregation_threshold: $PACKET_AGGREGATION intern_limit: 0 }
        } }""")
        appendLine("duration_ms: $SESSION_MS")
    }

    private fun removeLeftoverTraces() {
        File(TRACE_DIRECTORY).listFiles { f -> f.name.startsWith("$packageName-calls-") }.orEmpty().forEach { it.delete() }
    }

    companion object {
        const val PACKET_SOURCE = "android.network_packets"
        /** Prefix of provider operations in the rules: ContentProvider@<host process>.<operation>. */
        const val PROVIDER_PREFIX = "ContentProvider@"
        const val TRACE_DIRECTORY = "/data/misc/perfetto-traces"
        const val SESSION_MS = 30_000L
        /** SIGTERM: asks perfetto to end its session and write the trace before exiting. */
        const val SIGNAL_TERM = 15
        /** How long a stop waits for sessions to drain after being asked to end; the app waits 30 s for the whole stop. */
        const val DRAIN_TIMEOUT_MS = 15_000L
        /** How long the killed session gets to be reaped, so its file and registration go away. */
        const val REAP_TIMEOUT_MS = 5_000L
        const val OVERLAP_MS = 2_000L
        /** A boundary closer than this counts as touching; a longer one is a blind stretch worth a TRACE_GAP note. */
        const val GAP_TOLERANCE_MS = 100L
        const val RETRY_MS = 300_000L
        const val BUFFER_KB = 6_144
        /** Two failures of the same step within this are one break, not two. */
        const val GAP_NOTE_INTERVAL_MS = 60_000L
        const val WINDOW_MS = 60_000L
        const val PACKET_POLL_MS = 2_000
        const val PACKET_BUFFER_KB = 1_024
        const val PACKET_AGGREGATION = 8
        /** Size of the reused buffer that drains perfetto's own messages and drops them. */
        const val DRAIN_BUFFER_BYTES = 8 * 1024

        /**
         * How long to wait, from [nowUptime], before starting the session that follows one started at
         * [startedUptime]: [OVERLAP_MS] before that session's own `duration_ms` ends. Zero once the
         * due time has passed, so a slow finish() never waits a negative time and the next session
         * starts at once. Pure arithmetic on one monotonic clock, so the schedule can be checked in a
         * plain unit test (see PerfettoScheduleTest).
         */
        internal fun nextStartDelayMs(startedUptime: Long, nowUptime: Long): Long =
            (startedUptime + SESSION_MS - OVERLAP_MS - nowUptime).coerceAtLeast(0L)

        /** Whether a trace that ended at [eofUptime] and a session that started at [nextStartedUptime] left a real gap. */
        internal fun isTraceGap(eofUptime: Long, nextStartedUptime: Long): Boolean =
            nextStartedUptime - eofUptime > GAP_TOLERANCE_MS

        /** The wall-clock time at which [uptime] (an uptime clock reading) was, [now] being the wall clock now. */
        internal fun wallAt(uptime: Long, nowUptime: Long, now: Long): Long = now - (nowUptime - uptime)
    }
}

/**
 * Reads all of [file] into [buffer] and returns the buffer used and how many of its first bytes are
 * valid. Bytes after that count may still hold the tail of an earlier, longer trace: they are not
 * part of this one. [buffer] is kept when it already has room and is replaced by a larger array
 * only when a trace needs more: a trace is read once per session and can be tens of megabytes, so a
 * new array per session only added that size to the probe's heap again and again. A file that is
 * longer than its size when reading began grows the buffer as it is read.
 */
internal fun readTraceInto(file: File, buffer: ByteArray): Pair<ByteArray, Int> {
    var target = buffer
    val size = file.length().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    if (target.size < size) target = ByteArray(size)
    var read = 0
    FileInputStream(file).use { input ->
        while (true) {
            if (read == target.size) {
                val next = input.read()
                if (next < 0) break
                target = target.copyOf(maxOf(target.size * 2, read + 1))
                target[read++] = next.toByte()
                continue
            }
            val n = input.read(target, read, target.size - read)
            if (n < 0) break
            read += n
        }
    }
    return target to read
}
