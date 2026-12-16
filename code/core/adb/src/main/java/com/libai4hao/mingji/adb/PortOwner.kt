// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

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
 *
 * The answer is best-effort. Measured on Android 17 (OnePlus PKG110, usage access granted): the query
 * returns nothing for a connection between two endpoints on this phone — checked against a listener of
 * a known UID, with both ends given in both orders. Only connections the phone routes over an interface
 * get an answer. A local port is therefore never refused on that build, and the callers record the
 * answer so that "the system did not answer" is visible instead of passing for "the system".
 */
internal object PortOwner {
    private const val FIRST_APP_UID = 10_000
    private const val IPPROTO_TCP = 6

    /**
     * The UID holding the far side of [socket], or null when the system does not answer — usage access
     * not granted, a connection it cannot place, a build that does not answer for local ports. Null is
     * "unknown", never "system": the callers that record it must say which they got.
     */
    fun ownerUid(context: Context, socket: Socket): Int? = runCatching {
        val ours = socket.localSocketAddress as? InetSocketAddress ?: return null
        val theirs = socket.remoteSocketAddress as? InetSocketAddress ?: return null
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
        // The far side's socket has its endpoint as the local address and ours as the remote one.
        connectivity.getConnectionOwnerUid(IPPROTO_TCP, theirs, ours).takeIf { it >= 0 }
    }.getOrNull()

    /** True when [uid] belongs to an app other than this one, i.e. not to root or to the shell. */
    fun isAnotherApp(uid: Int?): Boolean = uid != null && uid >= FIRST_APP_UID && uid != Process.myUid()

    /**
     * True when the far side of [socket] is an app other than this one, rather than the system. False
     * when it is the system, and also when the system cannot tell: the connection is then left to the
     * checks that follow.
     */
    fun heldByApp(context: Context, socket: Socket): Boolean = isAnotherApp(ownerUid(context, socket))
}