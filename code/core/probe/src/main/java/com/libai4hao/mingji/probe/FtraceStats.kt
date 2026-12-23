// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

/**
 * Counts the ftrace events the kernel dropped during a trace, so a stretch without binder calls is
 * not read as "no app called anything".
 *
 * Field numbers follow perfetto/protos: TracePacket.ftrace_stats = 34; FtraceStats.cpu_stats = 2;
 * FtraceCpuStats: cpu 1, entries 2, overrun 3, commit_overrun 4, bytes_read 5, oldest_event_ts 6,
 * now_ts 7, dropped_events 8, read_events 9. Checked against a trace recorded on Android 17.
 */
object FtraceStats {
    /** Events lost across all CPUs and stats packets: ring buffer overruns and dropped events. */
    fun lostEvents(trace: ByteArray): Long {
        var lost = 0L
        val packets = ProtoCursor(trace, 0, trace.size)
        while (packets.next()) {
            if (packets.field != 1 || !packets.isMessage) continue
            lost += lostInPacket(packets.child())
        }
        return lost
    }

    private fun lostInPacket(packet: ProtoCursor): Long {
        var lost = 0L
        while (packet.next()) {
            if (packet.field == FTRACE_STATS && packet.isMessage) lost += lostInStats(packet.child())
        }
        return lost
    }

    /** Lost events in one TracePacket's ftrace_stats, so callers already walking packets share the pass. */
    internal fun lostInStats(stats: ProtoCursor): Long {
        var lost = 0L
        while (stats.next()) {
            if (stats.field == CPU_STATS && stats.isMessage) lost += lostOnCpu(stats.child())
        }
        return lost
    }

    private fun lostOnCpu(cpu: ProtoCursor): Long {
        var lost = 0L
        while (cpu.next()) when (cpu.field) {
            OVERRUN -> lost += cpu.value
            COMMIT_OVERRUN -> lost += cpu.value
            DROPPED_EVENTS -> lost += cpu.value
        }
        return lost
    }

    private const val FTRACE_STATS = 34
    private const val CPU_STATS = 2
    private const val OVERRUN = 3
    private const val COMMIT_OVERRUN = 4
    private const val DROPPED_EVENTS = 8
}