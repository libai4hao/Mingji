// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.ProbeProtocol
import java.util.TreeSet

/**
 * How well each kind of observation was watched over a window, worked out in memory from what the
 * record holds: the stretches monitoring sessions covered and the monitor's notes. Nothing here
 * changes a record; it only says which stretches of a source were collected, which were left out
 * while the monitor ran, and which were not watched at all.
 *
 * A source is told over a stretch as [Status.OK] when the monitor was running and the collection
 * profile in effect collected it, [Status.GAP] when the monitor was running but the profile left the
 * source out, [Status.OFF] when no monitoring session covered the stretch (nothing was collected
 * there, whatever the profile), and [Status.UNKNOWN] when the profile named by the notes is one this
 * build does not know, so whether it collected the source cannot be said. Every profile reads the
 * access records, the connection table and process starts, so those are [Status.OK] wherever the
 * monitor ran; only call tracing and per-connection byte counting depend on the profile.
 *
 * A note that the tracer or the process-start watcher broke off ([ProbeProtocol.TRACE_GAP],
 * [ProbeProtocol.PROC_GAP]) does not delimit the stretch it covers, so it is never drawn as a span:
 * it is counted apart in [Quality.traceGaps] and [Quality.procGaps]. Domain lookups are not a source
 * here: no note says reliably when they were collected. What this phone cannot see at all is the
 * capability snapshot's business, not this model's.
 */
object ObservationQuality {
    enum class Source {
        /** App access records (AppOps). */
        ACCESS,
        /** Binder calls, seen only while call tracing is on. */
        CALLS,
        /** Bytes per connection, counted only while packet counting is on. */
        BYTES,
        /** Connection records from the socket table. */
        CONNECTIONS,
        /** Process starts from the event log. */
        PROCESS_STARTS
    }

    enum class Status {
        /** The monitor was running and the profile in effect collected the source. */
        OK,
        /** The monitor was running but the profile in effect left the source out. */
        GAP,
        /** No monitoring session covered the stretch: nothing was collected. */
        OFF,
        /** The profile named by the notes is not one this build knows, so collection cannot be told. */
        UNKNOWN
    }

    /** A stretch `[from, to)` of one [source] with one [status]. */
    data class Span(val source: Source, val from: Long, val to: Long, val status: Status)

    /**
     * What observation came to over a window: [spans] for every source in [Source] order and by
     * time, the spans of one source together covering the window without a hole; [traceGaps] and
     * [procGaps] the notes of gaps whose stretch no note delimits, counted in the window.
     */
    data class Quality(
        val spans: List<Span> = emptyList(),
        val traceGaps: Int = 0,
        val procGaps: Int = 0
    ) {
        /** Whether [source] was left out somewhere the monitor was watching (a [Status.GAP] span). */
        fun missing(source: Source): Boolean = spans.any { it.source == source && it.status == Status.GAP }

        /** Whether somewhere the monitor was watching, it cannot be told if [source] was collected. */
        fun unsure(source: Source): Boolean = spans.any { it.source == source && it.status == Status.UNKNOWN }

        /** Whether a collection notice has anything to say: call tracing or byte counting was left out. */
        val leftOut: Boolean get() = missing(Source.CALLS) || missing(Source.BYTES)

        /** How many milliseconds of `[from, to)` monitoring sessions covered, whatever the profile collected. */
        fun watched(from: Long, to: Long): Long {
            if (to <= from) return 0L
            return spans.sumOf { span ->
                if (span.source != Source.ACCESS || span.status != Status.OK) return@sumOf 0L
                val a = maxOf(span.from, from)
                val b = minOf(span.to, to)
                if (b > a) b - a else 0L
            }
        }
    }

    /** A window with nothing on record: [over] of an empty or inverted window. */
    val NONE = Quality()

    /**
     * How each source was observed over `[from, to)`. [coverage] are the stretches monitoring sessions
     * ran (any order, overlaps allowed); [profileBefore] is the last collection note at or before
     * [from] (null when none: the default, everything on, as before profiles existed; a note here at
     * or before [from] decides the profile from [from], and a collection note inside [notes] takes
     * effect from its time on); [notes] are the monitor's notes in the window, other ones are ignored.
     */
    fun over(
        from: Long,
        to: Long,
        coverage: List<LongRange>,
        profileBefore: MingjiStore.MonitorEvent?,
        notes: List<MingjiStore.MonitorEvent>
    ): Quality {
        if (to <= from) return NONE
        val sorted = notes.sortedBy { it.t }
        val watched = watchedSpans(coverage, from, to)
        val profileNotes = sorted.filter { it.state == ProbeProtocol.COLLECTION_CHANGED && it.t > from && it.t <= to }
        // Every point where coverage or the profile changes: between two of them both are the same.
        val cuts = TreeSet<Long>()
        cuts += from
        cuts += to
        for (span in watched) { cuts += span.first; cuts += span.last }
        for (note in profileNotes) cuts += note.t
        val points = cuts.toList()
        val pieces = ArrayList<Piece>(points.size)
        var profile = profileOf(profileBefore)
        var pi = 0
        var ci = 0
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            if (b <= a) continue
            while (pi < profileNotes.size && profileNotes[pi].t <= a) { profile = profileOf(profileNotes[pi]); pi++ }
            while (ci < watched.size && watched[ci].last <= a) ci++
            val covered = ci < watched.size && watched[ci].first <= a && watched[ci].last >= b
            pieces += Piece(a, b, covered, profile)
        }
        val spans = ArrayList<Span>(pieces.size * Source.entries.size)
        for (source in Source.entries) {
            var openFrom = 0L
            var openTo = 0L
            var openStatus: Status? = null
            for (piece in pieces) {
                val status = statusOf(source, piece.covered, piece.profile)
                if (status == openStatus) openTo = piece.to
                else {
                    if (openStatus != null) spans += Span(source, openFrom, openTo, openStatus)
                    openFrom = piece.from
                    openTo = piece.to
                    openStatus = status
                }
            }
            if (openStatus != null) spans += Span(source, openFrom, openTo, openStatus)
        }
        return Quality(
            spans = spans,
            traceGaps = sorted.count { it.state == ProbeProtocol.TRACE_GAP && it.t > from && it.t <= to },
            procGaps = sorted.count { it.state == ProbeProtocol.PROC_GAP && it.t > from && it.t <= to }
        )
    }

    /** An elementary stretch of the window: whether the monitor ran, and the profile in effect there. */
    private class Piece(val from: Long, val to: Long, val covered: Boolean, val profile: Profile)

    private sealed interface Profile {
        data class Known(val profile: CollectionProfile) : Profile
        data object Unknown : Profile
    }

    /** What the notes say was collected from a note on: none (or no profile named) is the default, everything on. */
    private fun profileOf(event: MingjiStore.MonitorEvent?): Profile {
        if (event == null || event.state != ProbeProtocol.COLLECTION_CHANGED) return Profile.Known(CollectionProfile.DEFAULT)
        val id = event.reason ?: return Profile.Known(CollectionProfile.DEFAULT)
        val profile = CollectionProfile.entries.firstOrNull { it.id == id } ?: return Profile.Unknown
        return Profile.Known(profile)
    }

    private fun statusOf(source: Source, covered: Boolean, profile: Profile): Status = when {
        !covered -> Status.OFF
        profile is Profile.Known -> when (source) {
            Source.CALLS -> if (profile.profile.callTracing) Status.OK else Status.GAP
            Source.BYTES -> if (profile.profile.packets) Status.OK else Status.GAP
            else -> Status.OK
        }
        // A profile this build does not know: every profile reads the access records, the connection
        // table and process starts, so only call tracing and byte counting are unsure.
        source == Source.CALLS || source == Source.BYTES -> Status.UNKNOWN
        else -> Status.OK
    }

    /** [coverage] clipped to `[from, to)`, sorted, with overlapping or touching stretches joined. */
    private fun watchedSpans(coverage: List<LongRange>, from: Long, to: Long): List<LongRange> {
        val cut = coverage.mapNotNull { span ->
            val a = maxOf(span.first, from)
            val b = minOf(span.last, to)
            if (b > a) a..b else null
        }.sortedBy { it.first }
        val out = ArrayList<LongRange>(cut.size)
        for (span in cut) {
            val last = out.lastOrNull()
            if (last != null && span.first <= last.last) out[out.lastIndex] = last.first..maxOf(last.last, span.last)
            else out += span
        }
        return out
    }
}