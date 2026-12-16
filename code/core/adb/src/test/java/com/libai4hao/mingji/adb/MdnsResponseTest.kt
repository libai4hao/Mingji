// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import org.junit.Assert.assertEquals
import org.junit.Test

/** The raw mDNS answer the discovery listener reads its port out of, including the odd ones. */
class MdnsResponseTest {
    @Test
    fun aSrvAnswerForTheWantedServiceNamesItsPort() {
        val packet = header(answers = 1) + record("_adb-tls-pairing._tcp.local", PORT)
        assertEquals(PORT, mdnsSrvPort(packet, packet.size, "_adb-tls-pairing._tcp"))
    }

    @Test
    fun aQueryIsNotAnAnswer() {
        val packet = header(answers = 1, flags = 0x0000) + record("_adb-tls-pairing._tcp.local", PORT)
        assertEquals(-1, mdnsSrvPort(packet, packet.size, "_adb-tls-pairing._tcp"))
    }

    @Test
    fun anotherServiceOfTheSamePhoneIsNotTaken() {
        val packet = header(answers = 1) + record("_adb-tls-connect._tcp.local", PORT)
        assertEquals(-1, mdnsSrvPort(packet, packet.size, "_adb-tls-pairing._tcp"))
    }

    @Test
    fun aRecordTheAnswererWillNotCacheIsSkipped() {
        val packet = header(answers = 1) + record("_adb-tls-pairing._tcp.local", PORT, ttl = 0)
        assertEquals(-1, mdnsSrvPort(packet, packet.size, "_adb-tls-pairing._tcp"))
    }

    @Test
    fun aCompressedAnswerNameIsReadThroughTheQuestion() {
        val questionName = "_adb-tls-pairing._tcp.local"
        val packet = header(answers = 1, questions = 1) +
            encodedName(questionName) + short(33) + short(1) + // question: type SRV, class IN
            byteArrayOf(0xc0.toByte(), 0x0c) + short(33) + short(1) + int(120) + short(6) +
            short(0) + short(0) + short(PORT) // answer: a pointer back to the question's name
        assertEquals(PORT, mdnsSrvPort(packet, packet.size, "_adb-tls-pairing._tcp"))
    }

    @Test
    fun aPacketCutOffInsideItsAnswerIsRejected() {
        val packet = header(answers = 1) + record("_adb-tls-pairing._tcp.local", PORT)
        assertEquals(-1, mdnsSrvPort(packet, packet.size - 3, "_adb-tls-pairing._tcp"))
    }

    @Test
    fun aShortOrEmptyPacketIsRejected() {
        assertEquals(-1, mdnsSrvPort(ByteArray(0), 0, "_adb-tls-pairing._tcp"))
        assertEquals(-1, mdnsSrvPort(ByteArray(11), 11, "_adb-tls-pairing._tcp"))
    }

    @Test
    fun aLongerServiceNameIsMatchedByItsSuffix() {
        val packet = header(answers = 1) + record("abc123._adb-tls-pairing._tcp.local", PORT)
        assertEquals(PORT, mdnsSrvPort(packet, packet.size, "_adb-tls-pairing._tcp"))
    }

    private fun header(questions: Int = 0, answers: Int, flags: Int = 0x8400): ByteArray =
        short(0) + short(flags) + short(questions) + short(answers) + short(0) + short(0)

    private fun record(name: String, port: Int, ttl: Int = 120): ByteArray =
        encodedName(name) + short(33) + short(1) + int(ttl) + short(6) + short(0) + short(0) + short(port)

    private fun encodedName(name: String): ByteArray {
        val out = ArrayList<Byte>()
        for (label in name.split('.')) {
            out.add(label.length.toByte())
            label.toByteArray(Charsets.UTF_8).forEach { out.add(it) }
        }
        out.add(0)
        return out.toByteArray()
    }

    private fun short(value: Int): ByteArray = byteArrayOf((value shr 8 and 0xff).toByte(), (value and 0xff).toByte())
    private fun int(value: Int): ByteArray = byteArrayOf(
        (value shr 24 and 0xff).toByte(), (value shr 16 and 0xff).toByte(),
        (value shr 8 and 0xff).toByte(), (value and 0xff).toByte()
    )

    private companion object {
        const val PORT = 37099
    }
}
