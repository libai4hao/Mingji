// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

/**
 * How firmly a record stands, so a reader does not take an inference for an observation.
 *
 * The tiers are the same in the interface and in the export: the record says which one each of
 * its parts is, and what it cannot show at all is named rather than guessed.
 */
enum class Evidence(val id: String, val meaning: String) {
    /** The system reported the thing itself: an AppOps note, an event log entry, a traced call. */
    REPORTED("reported", "the system itself said so"),

    /** Several signals were lined up, each of which could be wrong on its own: a connection's owner. */
    INFERRED("inferred", "put together from signals"),

    /** Something is known and something is missing: a time slot instead of a moment, no destination. */
    PARTIAL("partial", "something is known and something is missing"),

    /** The system keeps no signal for it, so the record cannot show it: file reads, encrypted DNS. */
    UNOBSERVED("unobserved", "the system keeps no signal, so the record cannot show it")
}

/**
 * Which tier a record stands on, by what it is: an AppOps note, an event log entry or a user action
 * is the system's own word; a traced call is seen without its outcome; a connection's owner is put
 * together from signals; a merged run stands on its first record.
 */
fun TimelineItem.evidence(): Evidence = when (this) {
    is TimelineItem.AccessItem -> Evidence.REPORTED
    is TimelineItem.CallItem -> Evidence.PARTIAL
    is TimelineItem.ProcessItem -> Evidence.REPORTED
    is TimelineItem.ActionItem -> Evidence.REPORTED
    is TimelineItem.NetItem -> Evidence.INFERRED
    is TimelineItem.Segment -> head.evidence()
}
