// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import com.libai4hao.mingji.util.ignoringFailure
import org.json.JSONObject

/**
 * Follows process starts in the system event log, including what started each process
 * (activity, service, broadcast, provider...). The read blocks inside logcat, so it costs
 * nothing while nothing happens.
 */
internal class EventLogWatcher(
    private val spool: EventSpool,
    private val ownPackage: String,
    private val register: (Process) -> Unit,
    private val unregister: (Process) -> Unit,
    private val onOwnStart: () -> Unit
) : Thread("event-log-watch") {
    init { isDaemon = true }
    @Volatile private var finishing = false
    @Volatile private var child: Process? = null
    /** When the last gap note was written, by the wall clock; 0 before the first one. */
    private var lastGapAt = 0L

    /** Whether the reader thread is running and has not been told to end. */
    val reading: Boolean get() = isAlive && !finishing

    override fun run() {
        while (!finishing) {
            val ended = runCatching {
                val process = ProcessBuilder(COMMAND).redirectErrorStream(true).start()
                child = process
                register(process)
                try {
                    if (!finishing) process.inputStream.bufferedReader().useLines { lines -> lines.forEach(::handle) }
                } finally {
                    child = null
                    unregister(process)
                    process.destroy()
                }
            }.exceptionOrNull()
            if (!finishing) {
                if (ended != null) ProbeMain.log("event log watch failed: ${ended.javaClass.simpleName}")
                noteGap(ended)
                try {
                    sleep(30_000)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    /**
     * Notes in the spool that process starts are not being watched until the event log is read
     * again, so a missing stretch of starts can be told from a quiet phone. Throttled like the
     * tracer's gap notes: a watcher that keeps failing writes one a minute at most.
     */
    private fun noteGap(error: Throwable?) {
        val now = System.currentTimeMillis()
        if (!gapNoteDue(now, lastGapAt)) return
        lastGapAt = now
        ignoringFailure {
            spool.append(JSONObject()
                .put("kind", "monitor")
                .put("state", ProbeProtocol.PROC_GAP)
                .put("reason", error?.javaClass?.simpleName ?: "event log ended")
                .put("t", now))
        }
    }

    fun finishRecording() {
        finishing = true
        child?.destroy()
        interrupt()
        join(5_000L)
        check(!isAlive) { "Event log could not be drained" }
    }

    /**
     * Stops watching for a planned exit that does not wait for the thread (the APK is being
     * replaced): the reader ending then is not a gap in watching and must not be noted as one.
     */
    fun dismiss() {
        finishing = true
        child?.destroy()
        interrupt()
    }

    private fun handle(line: String) {
        val start = parse(line) ?: return
        if (start.process == ownPackage) onOwnStart()
        ignoringFailure {
            spool.append(JSONObject()
                .put("kind", "proc_start")
                .put("t", start.t)
                .put("pid", start.pid)
                .put("uid", start.uid)
                .put("process", start.process)
                .put("reason", start.reason)
                .put("component", start.component))
        }
    }

    /** A start as the event log reports it. */
    internal class Start(val t: Long, val pid: Int, val uid: Int, val process: String, val reason: String, val component: String)

    companion object {
        /** Starts from new entries only; history before the monitor started is not replayed. */
        val COMMAND = listOf("logcat", "-b", "events", "-v", "epoch", "-T", "1", "am_proc_start:I", "*:S")

        /** How often at most a watcher that keeps failing writes a [ProbeProtocol.PROC_GAP] note. */
        internal const val GAP_NOTE_INTERVAL_MS = 60_000L

        /** True when a gap note may be written at [now] after the previous one at [lastAt] (0: none yet). */
        internal fun gapNoteDue(now: Long, lastAt: Long): Boolean =
            lastAt == 0L || now - lastAt >= GAP_NOTE_INTERVAL_MS

        // "1794279187.669  639  677 I am_proc_start: [0,3599,10150,com.example,service,{com.example/.Sync}]"
        // Newer builds append the result after the component, as in "...{com.example/.Sync},NULL]".
        private val procStart =
            Regex("^\\s*(\\d+)\\.(\\d{3})\\s.*am_proc_start: \\[(\\d+),(\\d+),(\\d+),([^,]+),([^,]*),(.*)]\\s*$")

        /** [line] as a start, or null when it is not one. */
        internal fun parse(line: String): Start? {
            val m = procStart.find(line) ?: return null
            return Start(
                t = m.groupValues[1].toLong() * 1000 + m.groupValues[2].toLong(),
                pid = m.groupValues[4].toIntOrNull() ?: return null,
                uid = m.groupValues[5].toIntOrNull() ?: return null,
                process = m.groupValues[6],
                reason = m.groupValues[7],
                component = component(m.groupValues[8])
            )
        }

        /** The component named between the log's braces, or the first field written when it named none. */
        private fun component(text: String): String {
            val from = text.indexOf('{')
            // A provider start writes more braces after it, "{component},{ callingPackage = x }".
            val to = text.indexOf('}', startIndex = from + 1)
            if (from >= 0 && to > from) return text.substring(from + 1, to)
            // Without braces the text runs on into whatever the build writes after the component.
            return text.substringBefore(',').trim()
        }
    }
}
