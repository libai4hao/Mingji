// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.ybblab.jiumi.adb

import android.content.Context
import android.net.ConnectivityManager
import android.os.Process
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Who holds the other end of a local TCP connection.
 *
 * A pairing or debugging port is found through mDNS and reached at a local address, and any app on the
 * phone can hold a local port first. A local address is therefore not proof that the other end is the
 * system's debugging daemon. The system is asked which UID owns the socket on the far side of an open
 * connection: the daemon's sockets belong to root or to the shell, an app's to a UID of 10000 or more.
 */
internal object PortOwner {
    private const val FIRST_APP_UID = 10_000
    private const val IPPROTO_TCP = 6

    /**
     * True when the far side of [socket] is an app other than this one, rather than the system. False
     * when it is the system, and also when the system cannot tell (usage access not granted yet, a
     * build that does not answer): the connection is then left to the checks that follow.
     */
    fun heldByApp(context: Context, socket: Socket): Boolean = runCatching {
        val ours = socket.localSocketAddress as? InetSocketAddress ?: return false
        val theirs = socket.remoteSocketAddress as? InetSocketAddress ?: return false
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        // The far side's socket has its endpoint as the local address and ours as the remote one.
        val uid = connectivity.getConnectionOwnerUid(IPPROTO_TCP, theirs, ours)
        uid >= FIRST_APP_UID && uid != Process.myUid()
    }.getOrDefault(false)
}
