// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import com.libai4hao.mingji.util.ignoringFailure
import org.json.JSONObject
import java.util.concurrent.TimeUnit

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
) : Thread("event-log-watch"), ProbeCollector {
    override val id = "processStarts"
    init { isDaemon = true }
    @Volatile private var finishing = false
    @Volatile private var child: Process? = null
    /**
     * The stretch in which process starts were not being watched, from the reader ending to the
     * next reader that stays up. Written as one [ProbeProtocol.PROC_GAP] note with both ends when
     * reading resumes or the watcher stops; used only on this thread.
     */
    private val gap = CollectorGaps(spool, ProbeProtocol.PROC_GAP)

    /** Process starts are read for as long as the monitor records; there is no configuration for them. */
    override fun configure(config: JSONObject) {}

    /** Whether the reader thread is running and has not been told to end. */
    val reading: Boolean get() = isAlive && !finishing

    override fun health(into: JSONObject) {
        into.put("processStarts", reading)
    }

    override fun run() {
        try {
            while (!finishing) {
                val startedAt = System.currentTimeMillis()
                val ended = runCatching {
                    val process = ProcessBuilder(COMMAND).redirectErrorStream(true).start()
                    child = process
                    register(process)
                    try {
                        // Reading counts as resumed once the reader has stayed up past the time a
                        // failure takes; logcat prints nothing until an event happens, so its first
                        // line cannot be the sign.
                        if (!process.waitFor(ESTABLISH_MS, TimeUnit.MILLISECONDS)) gap.close(startedAt)
                        if (!finishing) process.inputStream.bufferedReader().useLines { lines -> lines.forEach(::handle) }
                    } finally {
                        child = null
                        unregister(process)
                        process.destroy()
                    }
                }.exceptionOrNull()
                if (!finishing) {
                    if (ended != null) ProbeMain.log("event log watch failed: ${ended.javaClass.simpleName}")
                    val now = System.currentTimeMillis()
                    gap.miss(now, now, ended?.javaClass?.simpleName ?: "event log ended")
                    try {
                        sleep(30_000)
                    } catch (_: InterruptedException) {
                        return
                    }
                }
            }
        } finally {
            // Stopping the watch (or the APK being replaced) ends an open gap; with none open
            // this writes nothing, so a reader that ended for a planned exit is not noted.
            gap.close(System.currentTimeMillis())
        }
    }

    override fun finishRecording(): Boolean {
        finishing = true
        child?.destroy()
        interrupt()
        join(5_000L)
        check(!isAlive) { "Event log could not be drained" }
        return false
    }

    /**
     * Stops watching for a planned exit that does not wait for the thread (the APK is being
     * replaced): the reader ending then is not a gap in watching and must not be noted as one.
     */
    override fun dismiss() {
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

        /**
         * How long a started reader must stay up before reading counts as resumed: a watcher that
         * fails at once exits well inside this, while a working logcat stays up until events arrive
         * (it prints nothing while the phone is quiet, so a first line cannot be the sign).
         */
        internal const val ESTABLISH_MS = 500L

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
