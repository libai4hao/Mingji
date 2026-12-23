// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

/**
 * Counts the ftrace events the kernel dropped during a trace, so a stretch without binder calls is
 * not read as "no app called anything".
 *
 * Field numbers follow perfetto/protos: TracePacket.ftrace_stats = 34; FtraceStats.phase = 1,
 * cpu_stats = 2; FtraceCpuStats: cpu 1, entries 2, overrun 3, commit_overrun 4, bytes_read 5,
 * oldest_event_ts 6, now_ts 7, dropped_events 8, read_events 9. Perfetto writes a START_OF_TRACE
 * snapshot and an END_OF_TRACE snapshot per flush, and the kernel's overrun/dropped counters are
 * cumulative since the buffer was created, so losses are the END values minus the first START
 * values per CPU (not the raw values, and not every snapshot added up). Checked against a trace
 * recorded on Android 17.
 */
object FtraceStats {
    /** Accumulates ftrace_stats packets while a caller walks a trace in one pass. */
    internal class Collector {
        private data class CpuCounts(
            val cpu: Long,
            val overrun: Long = 0,
            val commitOverrun: Long = 0,
            val dropped: Long = 0
        )

        private val starts = HashMap<Long, CpuCounts>()
        private val ends = HashMap<Long, CpuCounts>()

        /** Reads one FtraceStats message (the child of TracePacket.ftrace_stats). */
        fun addStats(stats: ProtoCursor) {
            var phase = PHASE_UNSPECIFIED
            val cpus = ArrayList<CpuCounts>()
            while (stats.next()) when (stats.field) {
                PHASE -> phase = stats.value
                CPU_STATS -> if (stats.isMessage) readCpu(stats.child())?.let(cpus::add)
            }
            if (phase == PHASE_START) {
                // Keep the trace's earliest baseline; later START packets (if any) do not move it.
                for (cpu in cpus) starts.putIfAbsent(cpu.cpu, cpu)
            } else {
                // END snapshots are cumulative too: the latest one covers the whole trace so far.
                for (cpu in cpus) ends[cpu.cpu] = cpu
            }
        }

        /** Events lost across all CPUs: overruns, commit overruns and dropped events since the start. */
        fun lost(): Long = ends.values.sumOf { end ->
            val start = starts[end.cpu] ?: ZERO
            (end.overrun - start.overrun).coerceAtLeast(0L) +
                (end.commitOverrun - start.commitOverrun).coerceAtLeast(0L) +
                (end.dropped - start.dropped).coerceAtLeast(0L)
        }

        private fun readCpu(cpu: ProtoCursor): CpuCounts? {
            var index = 0L
            var overrun = 0L
            var commitOverrun = 0L
            var dropped = 0L
            while (cpu.next()) when (cpu.field) {
                CPU -> index = cpu.value
                OVERRUN -> overrun = cpu.value
                COMMIT_OVERRUN -> commitOverrun = cpu.value
                DROPPED_EVENTS -> dropped = cpu.value
            }
            return CpuCounts(index, overrun, commitOverrun, dropped)
        }

        private companion object {
            val ZERO = CpuCounts(0L)
        }
    }

    /** Events lost across all CPUs and stats packets: ring buffer overruns and dropped events. */
    fun lostEvents(trace: ByteArray): Long {
        val collector = Collector()
        val packets = ProtoCursor(trace, 0, trace.size)
        while (packets.next()) {
            if (packets.field != 1 || !packets.isMessage) continue
            val packet = packets.child()
            while (packet.next()) {
                if (packet.field == FTRACE_STATS && packet.isMessage) collector.addStats(packet.child())
            }
        }
        return collector.lost()
    }

    private const val FTRACE_STATS = 34
    private const val PHASE = 1
    private const val CPU_STATS = 2
    private const val PHASE_UNSPECIFIED = 0L
    private const val PHASE_START = 1L
    private const val CPU = 1
    private const val OVERRUN = 3
    private const val COMMIT_OVERRUN = 4
    private const val DROPPED_EVENTS = 8
}