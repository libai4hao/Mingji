// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rows of the kernel socket tables: which sockets belong to an app, and how their addresses read. */
class ProcNetTest {
    private val header =
        "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode"

    private fun row(local: String, remote: String, state: String, uid: Int = 10_123, inode: Long = 4_242): String =
        "   1: $local $remote $state 00000000:00000000 00:00000000 00000000 $uid        0 $inode 1 0000000000000000 100 0 0 10 0"

    @Test fun anEstablishedConnectionToAnOutsideAddressIsKept() {
        val sockets = ProcNet.parse("$header\n${row("0100007F:9C40", "08080808:01BB", "01")}\n", "tcp")
        assertEquals(1, sockets.size)
        val socket = sockets.single()
        assertEquals("tcp", socket.proto)
        assertEquals(10_123, socket.uid)
        assertEquals("8.8.8.8", socket.addr)
        assertEquals(443, socket.port)
        assertEquals(40_000, socket.localPort)
        assertEquals(4_242L, socket.inode)
    }

    @Test fun listeningAndClosedSocketsAreSkipped() {
        val table = "$header\n" +
            row("00000000:0016", "00000000:0000", "0A") + "\n" +
            row("0100007F:9C40", "08080808:01BB", "06") + "\n" +
            row("0100007F:9C40", "08080808:01BB", "01", inode = 0) + "\n"
        assertTrue(ProcNet.parse(table, "tcp").isEmpty())
    }

    @Test fun aConnectionOnThisDeviceIsSkipped() {
        val table = "$header\n" + row("0100007F:9C40", "0100007F:1F90", "01") + "\n"
        assertTrue(ProcNet.parse(table, "tcp").isEmpty())
    }

    @Test fun udpCountsOnlyConnectionsWithOnePeer() {
        val connected = "$header\n${row("0100007F:9C40", "08080808:0035", "01")}\n"
        assertEquals(1, ProcNet.parse(connected, "udp").size)
        // A wildcard UDP socket (state 07) has no peer to name.
        val open = "$header\n${row("00000000:0035", "00000000:0000", "07")}\n"
        assertTrue(ProcNet.parse(open, "udp").isEmpty())
    }

    @Test fun anIpv4MappedIpv6PeerReadsAsIpv4() {
        val table = "$header\n" + row("0000000000000000FFFF00000100007F:9C40",
            "0000000000000000FFFF000008080808:01BB", "01") + "\n"
        val socket = ProcNet.parse(table, "tcp6").single()
        assertEquals("8.8.8.8", socket.addr)
    }

    @Test fun addressesAreReadWordByWordAsTheKernelPrintsThem() {
        assertEquals("127.0.0.1", ProcNet.address("0100007F"))
        assertEquals("8.8.8.8", ProcNet.address("08080808"))
        // Each 32-bit word is printed in host order, so the trailing 1 reads as the last byte and
        // 2001:db8 shows up as B80D0120.
        assertEquals("::1", ProcNet.address("00000000000000000000000001000000"))
        assertEquals("2001:db8::1", ProcNet.address("B80D0120000000000000000001000000"))
    }

    @Test fun somethingThatIsNotAnAddressIsRefused() {
        assertNull(ProcNet.address("0100"))
        assertNull(ProcNet.address("0100ZZZZ"))
        assertNull(ProcNet.address("0100"))
    }

    @Test fun aShortRowIsDropped() {
        assertTrue(ProcNet.parse("$header\n   1: 0100007F:9C40 08080808:01BB 01\n", "tcp").isEmpty())
    }
}
