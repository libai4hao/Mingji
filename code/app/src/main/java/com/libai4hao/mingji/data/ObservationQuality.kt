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
 * A source is told over a stretch as [Status.OK] when the monitor was running and the source was
 * being collected, [Status.GAP] when the monitor was running but the source was left out — the
 * profile in effect did not collect it, or the collector broke over the stretch — [Status.OFF] when
 * no monitoring session covered the stretch (nothing was collected there, whatever the profile),
 * and [Status.UNKNOWN] when the profile named by the notes is one this build does not know, so
 * whether it collected the source cannot be said. Every profile reads the access records, the
 * connection table and process starts, so those are [Status.OK] wherever the monitor ran; only call
 * tracing and per-connection byte counting depend on the profile.
 *
 * A break note that carries the stretch it covers (protocol 42: [ProbeProtocol.TRACE_GAP] and
 * [ProbeProtocol.PROC_GAP] with an `until`) is drawn as a gap: a broken call trace loses both the
 * calls and the packet bytes of that stretch ([Source.CALLS] and [Source.BYTES]), a broken
 * process-start watch loses the starts ([Source.PROCESS_STARTS]), wherever the monitor was watching.
 * A break note without a stretch (older notes, "trace lost", a write or stop failure) cannot be
 * placed, so it is only counted apart in [Quality.traceGaps] and [Quality.procGaps], as are the
 * break notes that do carry one. Domain lookups are not a source here: no note says reliably when
 * they were collected. What this phone cannot see at all is the capability snapshot's business, not
 * this model's.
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
        /** The monitor was running and the source was being collected. */
        OK,
        /** The monitor was running but the source was not collected: left out by the profile, or its collector broke. */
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
     * [procGaps] the break notes in the window (by their start), whether or not they delimit their
     * stretch; [traceGapSpans] the stretches call tracing is known to have been broken over while
     * the profile had tracing on (call tracing or packet bytes), sorted and joined: the part of the
     * window whose calls and packet bytes are missing because of a break, not because of the profile.
     */
    data class Quality(
        val spans: List<Span> = emptyList(),
        val traceGaps: Int = 0,
        val procGaps: Int = 0,
        val traceGapSpans: List<LongRange> = emptyList()
    ) {
        /** Whether [source] was not collected somewhere the monitor was watching (a [Status.GAP] span). */
        fun missing(source: Source): Boolean = spans.any { it.source == source && it.status == Status.GAP }

        /** Whether somewhere the monitor was watching, it cannot be told if [source] was collected. */
        fun unsure(source: Source): Boolean = spans.any { it.source == source && it.status == Status.UNKNOWN }

        /** Whether a collection notice has anything to say: call tracing or byte counting was left out or broke off. */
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
        val watched = joinedSpans(coverage, from, to)
        val traceBroken = breakSpans(sorted, ProbeProtocol.TRACE_GAP, from, to)
        val procBroken = breakSpans(sorted, ProbeProtocol.PROC_GAP, from, to)
        val profileNotes = sorted.filter { it.state == ProbeProtocol.COLLECTION_CHANGED && it.t > from && it.t <= to }
        // Every point where coverage, a break or the profile changes: between two of them all are the same.
        val cuts = TreeSet<Long>()
        cuts += from
        cuts += to
        for (spans in listOf(watched, traceBroken, procBroken)) for (span in spans) { cuts += span.first; cuts += span.last }
        for (note in profileNotes) cuts += note.t
        val points = cuts.toList()
        val pieces = ArrayList<Piece>(points.size)
        var profile = profileOf(profileBefore)
        var pi = 0
        var ci = 0
        var ti = 0
        var qi = 0
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            if (b <= a) continue
            while (pi < profileNotes.size && profileNotes[pi].t <= a) { profile = profileOf(profileNotes[pi]); pi++ }
            while (ci < watched.size && watched[ci].last <= a) ci++
            while (ti < traceBroken.size && traceBroken[ti].last <= a) ti++
            while (qi < procBroken.size && procBroken[qi].last <= a) qi++
            val covered = ci < watched.size && watched[ci].first <= a && watched[ci].last >= b
            val trace = ti < traceBroken.size && traceBroken[ti].first <= a && traceBroken[ti].last >= b
            val proc = qi < procBroken.size && procBroken[qi].first <= a && procBroken[qi].last >= b
            pieces += Piece(a, b, covered, profile, trace, proc)
        }
        // The stretches where the profile had tracing on at all (call tracing or packet bytes): a
        // break there cost records; elsewhere tracing was switched off on purpose.
        val traced = joinedSpans(pieces.mapNotNull { piece ->
            val known = piece.profile as? Profile.Known ?: return@mapNotNull null
            if (!piece.covered || !(known.profile.callTracing || known.profile.packets)) null else piece.from..piece.to
        }, from, to)
        val spans = ArrayList<Span>(pieces.size * Source.entries.size)
        for (source in Source.entries) {
            var openFrom = 0L
            var openTo = 0L
            var openStatus: Status? = null
            for (piece in pieces) {
                val status = statusOf(source, piece.covered, piece.profile, piece.traceBroken, piece.procBroken)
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
            procGaps = sorted.count { it.state == ProbeProtocol.PROC_GAP && it.t > from && it.t <= to },
            traceGapSpans = clip(traceBroken, traced)
        )
    }

    /** An elementary stretch of the window: whether the monitor ran, the profile in effect, and any break there. */
    private class Piece(
        val from: Long, val to: Long, val covered: Boolean, val profile: Profile,
        val traceBroken: Boolean, val procBroken: Boolean
    )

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

    private fun statusOf(source: Source, covered: Boolean, profile: Profile, traceBroken: Boolean, procBroken: Boolean): Status = when {
        !covered -> Status.OFF
        // A trace that was not recorded took the calls and the packet bytes of that stretch with it,
        // whatever the profile did elsewhere; a process-start watch that broke lost that stretch's starts.
        traceBroken && (source == Source.CALLS || source == Source.BYTES) -> Status.GAP
        procBroken && source == Source.PROCESS_STARTS -> Status.GAP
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

    /**
     * The stretches the gap notes in [state] cover: their `until`, notes without one skipped; clipped
     * to `[from, to)`, sorted, overlapping or touching stretches joined.
     */
    private fun breakSpans(notes: List<MingjiStore.MonitorEvent>, state: String, from: Long, to: Long): List<LongRange> =
        joinedSpans(notes.mapNotNull { note ->
            val until = note.until ?: return@mapNotNull null
            if (note.state != state || until <= note.t) null else note.t..until
        }, from, to)

    /** [spans] clipped to `[from, to)`, sorted, with overlapping or touching stretches joined. */
    private fun joinedSpans(spans: List<LongRange>, from: Long, to: Long): List<LongRange> {
        val cut = spans.mapNotNull { span ->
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

    /** The stretches of [spans] that lie inside [keep]; both sorted and joined. */
    private fun clip(spans: List<LongRange>, keep: List<LongRange>): List<LongRange> {
        if (spans.isEmpty() || keep.isEmpty()) return emptyList()
        val out = ArrayList<LongRange>()
        var i = 0
        var j = 0
        while (i < spans.size && j < keep.size) {
            val a = maxOf(spans[i].first, keep[j].first)
            val b = minOf(spans[i].last, keep[j].last)
            if (b > a) {
                val last = out.lastOrNull()
                if (last != null && a <= last.last) out[out.lastIndex] = last.first..maxOf(last.last, b) else out += a..b
            }
            if (spans[i].last <= keep[j].last) i++ else j++
        }
        return out
    }
}