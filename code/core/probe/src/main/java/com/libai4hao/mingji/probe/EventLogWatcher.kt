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

    override fun run() {
        while (!finishing) {
            runCatching {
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
            }.onFailure { if (!finishing) ProbeMain.log("event log watch failed: ${it.javaClass.simpleName}") }
            if (!finishing) try {
                sleep(30_000)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    fun finishRecording() {
        finishing = true
        child?.destroy()
        interrupt()
        join(5_000L)
        check(!isAlive) { "Event log could not be drained" }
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
