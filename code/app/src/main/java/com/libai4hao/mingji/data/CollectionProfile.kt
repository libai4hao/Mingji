// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

/**
 * How much the monitor collects. All profiles read the AppOps access records and the connection
 * table; they differ in how often the table is read, and whether Binder calls and per-connection
 * bytes are traced. [id] is what settings store and what a collection note records.
 */
enum class CollectionProfile(
    val id: String,
    /** How often the monitor reads the socket tables; shorter connections between reads are missed. */
    val connectionPollMs: Long,
    /** Binder calls are traced; most kinds of data (device IDs, clipboard, the app list) are seen only by it. */
    val callTracing: Boolean,
    /** Bytes per connection are counted; needs Android 14+ with the system's network_packets source. */
    val packets: Boolean
) {
    /** No call tracing and no per-connection bytes; the connection table is read every 30 seconds. */
    SAVER("saver", 30_000L, callTracing = false, packets = false),
    /** Calls are traced; the connection table is read every 10 seconds and bytes are not counted. */
    STANDARD("standard", 10_000L, callTracing = true, packets = false),
    /** Everything is collected: call tracing, per-connection bytes and the table every 5 seconds. */
    FULL("full", 5_000L, callTracing = true, packets = true);

    companion object {
        /** What a record without a profile note is taken to have used: everything on, as before profiles existed. */
        val DEFAULT = FULL

        fun ofId(id: String?): CollectionProfile = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}