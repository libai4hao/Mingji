// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

/**
 * Finds calls to selected AIDL methods in a Perfetto trace and the thread that made each call.
 *
 * The method name comes from the server-side atrace slice "AIDL::<lang>::<Interface>::<method>::server"
 * (Java) or "::cppServer" (native). The caller is found through the binder driver events: the
 * server thread's binder_transaction_received names a transaction whose binder_transaction event
 * was emitted by the calling thread. Every language is read from the server side, so nothing is
 * counted twice.
 *
 * Content providers implement their binder interface by hand and leave no slice. A transaction no
 * slice claims is reported when [providerOperation] names it from the server process and the
 * transaction code, so reads and writes of a provider are seen by caller and operation.
 */
object BinderCalls {
    /** [timestampNs] is the trace clock (boot time). [clientTid] is a thread id, not a process id. */
    data class Call(val timestampNs: Long, val clientTid: Int, val iface: String, val method: String)

    data class Result(
        val calls: List<Call>,
        val watermarkNs: Long,
        val ftraceLost: Long = 0L,
        /** Processes and threads Perfetto recorded while the trace ran, collected in the same pass. */
        val tree: ProcessTreeScan.Tree = ProcessTreeScan.Tree(emptyMap(), emptyMap())
    )

    // Android 11 leaves out the "AIDL::<lang>::" prefix: "<Interface>::<method>::cppServer".
    private val slice = Regex("^B\\|\\d+\\|(?:AIDL::\\w+::)?([A-Za-z0-9_.$]+)::(\\w+)::(server|cppServer)\\s*$")
    /** Every slice the regex can match begins with these two bytes; checked before any String is built. */
    private const val BEGIN_PREFIX = "B|"

    private class Transaction(val timestampNs: Long, val clientTid: Int, val toProc: Int, val code: Int)
    private class Received(val timestampNs: Long, val debugId: Long)
    private class Slice(val timestampNs: Long, val tid: Int, val iface: String, val method: String)

    /**
     * Calls whose slice is later than [watermarkNs] and accepted by [selected]. The returned
     * watermark is the latest timestamp seen, for the next, overlapping trace. Only the first
     * [length] bytes of [trace] are read: a caller may reuse a buffer that holds an earlier trace
     * beyond that point.
     */
    fun parse(
        trace: ByteArray,
        watermarkNs: Long,
        providerOperation: (serverPid: Int, code: Int) -> Pair<String, String>? = { _, _ -> null },
        selected: (iface: String, method: String) -> Boolean,
        length: Int = trace.size
    ): Result {
        val transactions = HashMap<Long, Transaction>()
        val received = HashMap<Int, MutableList<Received>>()
        val allSlices = ArrayList<Slice>()
        var latest = watermarkNs
        val ftraceStats = FtraceStats.Collector()
        val processTree = ProcessTreeScan.Collector()
        fun readEvent(event: ProtoCursor) {
            var ts = 0L
            var tid = 0
            while (event.next()) {
                when (event.field) {
                    1 -> ts = event.value
                    2 -> tid = event.value.toInt()
                    50 -> if (event.isMessage) {
                        val fields = event.child()
                        var debugId = -1L
                        var reply = 0L
                        var toProc = 0
                        var code = 0
                        while (fields.next()) when (fields.field) {
                            1 -> debugId = fields.value
                            3 -> toProc = fields.value.toInt()
                            5 -> reply = fields.value
                            6 -> code = fields.value.toInt()
                        }
                        if (debugId >= 0 && reply == 0L) transactions[debugId] = Transaction(ts, tid, toProc, code)
                    }
                    51 -> if (event.isMessage) {
                        val fields = event.child()
                        while (fields.next()) if (fields.field == 1) {
                            received.getOrPut(tid) { ArrayList() } += Received(ts, fields.value)
                        }
                    }
                    3 -> if (event.isMessage) {
                        val fields = event.child()
                        while (fields.next()) {
                            // Print events are mostly not AIDL slices: check the prefix on the bytes, so
                            // only a candidate pays for a String and the regex.
                            if (fields.field != 2 || !fields.isMessage || !fields.startsWith(BEGIN_PREFIX)) continue
                            val m = slice.find(fields.text(256)) ?: continue
                            allSlices += Slice(ts, tid, m.groupValues[1].substringAfterLast('.'), m.groupValues[2])
                        }
                    }
                }
            }
            if (ts > latest) latest = ts
        }
        // One pass over the trace: ftrace_stats and process_tree sit beside the event bundles in each
        // TracePacket, so neither the loss counters nor the processes and threads are read by scanning
        // the whole trace a second time.
        val packets = ProtoCursor(trace, 0, length.coerceIn(0, trace.size))
        while (packets.next()) {
            if (packets.field != 1 || !packets.isMessage) continue
            val packet = packets.child()
            while (packet.next()) {
                when {
                    packet.field == FTRACE_STATS && packet.isMessage ->
                        ftraceStats.addStats(packet.child())
                    packet.field == PROCESS_TREE && packet.isMessage ->
                        processTree.addTree(packet.child())
                    packet.field == 1 && packet.isMessage -> {
                        val bundle = packet.child()
                        while (bundle.next()) if (bundle.field == 2 && bundle.isMessage) readEvent(bundle.child())
                    }
                }
            }
        }
        received.values.forEach { list -> list.sortBy { it.timestampNs } }
        val claimed = HashSet<Long>()
        val calls = ArrayList<Call>()
        // Every slice claims its transaction, whether or not its method is selected.
        for (s in allSlices) {
            val onThread = received[s.tid] ?: continue
            // The newest transaction this server thread received before the slice began.
            val index = onThread.binarySearchBy(s.timestampNs) { it.timestampNs }.let { if (it >= 0) it else -it - 2 }
            val r = onThread.getOrNull(index) ?: continue
            if (s.timestampNs - r.timestampNs > MAX_DISPATCH_NS) continue
            claimed += r.debugId
            if (s.timestampNs <= watermarkNs || !selected(s.iface, s.method)) continue
            val t = transactions[r.debugId] ?: continue
            calls += Call(s.timestampNs, t.clientTid, s.iface, s.method)
        }
        for ((debugId, t) in transactions) {
            if (t.timestampNs <= watermarkNs || debugId in claimed) continue
            val (iface, method) = providerOperation(t.toProc, t.code) ?: continue
            if (selected(iface, method)) calls += Call(t.timestampNs, t.clientTid, iface, method)
        }
        return Result(calls.sortedBy { it.timestampNs }, latest, ftraceStats.lost(), processTree.tree())
    }

    private const val FTRACE_STATS = 34
    private const val PROCESS_TREE = 2
    private const val MAX_DISPATCH_NS = 100_000_000L
}
