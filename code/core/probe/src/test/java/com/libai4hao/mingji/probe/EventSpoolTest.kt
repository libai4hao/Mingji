// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import com.libai4hao.mingji.util.SpoolCrypto
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64

/**
 * The spool the monitor writes into and the app reads out of: sequence numbers, when a segment is
 * started, and what a damaged tail, a limit reached or a write that failed leave behind.
 */
class EventSpoolTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun whatWasAppendedIsReadBackInOrder() {
        val spool = spool()
        spool.append(event("a"))
        spool.append(event("b"))

        val page = spool.read(0, 0, 10)
        assertEquals(listOf("a", "b"), page.eventNames())
        assertEquals(1L, page.getLong("first"))
        assertEquals(2L, page.getLong("last"))
        assertFalse(page.getBoolean("more"))
    }

    @Test fun theCallersEventIsNotGivenTheSpoolsSequence() {
        val spool = spool()
        val event = event("a")
        spool.append(event)
        assertFalse(event.has("seq"))
    }

    @Test fun aTornLineIsNotJoinedByTheNextStart() {
        val spool = spool()
        spool.append(event("a"))
        // A write cut short by the probe dying: half a line, and no newline to end it.
        val damaged = File(directory.root, "events-1.jsonl")
        damaged.appendText(event("torn").toString().dropLast(1))

        val reopened = spool()
        reopened.append(event("b"))

        // The half line is dropped, and the sequence number that would have been its own is the gap.
        val page = reopened.read(0, 0, 10)
        assertEquals(listOf("a", "b"), page.eventNames())
        assertEquals(listOf(1L, 3L), page.eventSequences())
        assertFalse("nothing was appended to the damaged segment", damaged.readText().contains("\"b\""))
    }

    @Test fun aFullSegmentIsFollowedByANewOne() {
        val spool = spool(segmentBytes = 1)
        spool.append(event("a"))
        spool.append(event("b"))

        assertEquals(2, segments().size)
        assertEquals(listOf("a", "b"), spool.read(0, 0, 10).eventNames())
    }

    @Test fun aWriteThatFailedMakesTheNextEventStartAFreshSegment() {
        val spool = spool()
        spool.append(event("a"))
        val first = File(directory.root, "events-1.jsonl")
        assertTrue(first.setReadOnly())

        assertTrue("the write has to fail for this to mean anything", runCatching { spool.append(event("b")) }.isFailure)
        assertTrue(first.setWritable(true))
        spool.append(event("c"))

        // "b" is lost and the app sees it as a gap; "c" did not go into the file "b" failed to reach.
        val page = spool.read(0, 0, 10)
        assertEquals(listOf("a", "c"), page.eventNames())
        assertEquals(listOf(1L, 3L), page.eventSequences())
        assertEquals(1, first.readLines().size)
    }

    @Test fun segmentsTheAppHasReadAreDeleted() {
        val spool = spool(segmentBytes = 1)
        spool.append(event("a"))
        spool.append(event("b"))
        spool.append(event("c"))

        val first = spool.read(0, 0, 1)
        assertEquals(listOf("a"), first.eventNames())
        assertTrue(first.getBoolean("more"))

        // The app stored "a" and asks from its sequence number: the segment that held it alone goes,
        // the rest stays.
        val second = spool.read(first.getLong("epoch"), first.eventSequences().last(), 10)
        assertFalse(File(directory.root, "events-1.jsonl").exists())
        assertEquals(listOf("b", "c"), second.eventNames())
        assertEquals(2L, second.getLong("first"))

        val third = spool.read(first.getLong("epoch"), 2L, 10)
        assertFalse(File(directory.root, "events-2.jsonl").exists())
        assertEquals(listOf("c"), third.eventNames())
    }

    @Test fun theOldestSegmentGoesWhenTheLimitIsReached() {
        val spool = spool(segmentBytes = 1)
        spool.limitBytes = 1
        spool.append(event("a"))
        spool.append(event("b"))
        spool.append(event("c"))

        // The app is told where the record now starts, so it can report what it never saw.
        val page = spool.read(0, 0, 10)
        assertEquals(listOf("c"), page.eventNames())
        assertEquals(3L, page.getLong("first"))
        assertEquals(1, segments().size)
    }

    @Test fun theOldestSegmentGoesWhenSpaceRunsLow() {
        // A disk with nothing left to give: the space check drops the oldest segment just as the limit does.
        val spool = spool(segmentBytes = 1, usable = 0)
        spool.append(event("a"))
        spool.append(event("b"))
        spool.append(event("c"))

        val page = spool.read(0, 0, 10)
        assertEquals(listOf("c"), page.eventNames())
        assertEquals(3L, page.getLong("first"))
        assertEquals(1, segments().size)
    }

    @Test fun aCursorTheSpoolDoesNotRecogniseStartsOver() {
        val spool = spool()
        spool.append(event("a"))
        val page = spool.read(0, 0, 10)

        // Past the last event, and from another spool's epoch: either way the app is given everything
        // again rather than a stretch it has no way to know it missed.
        assertEquals(listOf("a"), spool.read(page.getLong("epoch"), 99, 10).eventNames())
        assertEquals(listOf("a"), spool.read(page.getLong("epoch") + 1, 99, 10).eventNames())
    }

    @Test fun pagingThroughALargeSegmentContinuesInsteadOfRescanningIt() {
        val spool = spool()
        for (i in 1..30) spool.append(event("e$i"))

        val first = spool.read(0, 0, 10)
        assertEquals((1..10).map { "e$it" }, first.eventNames())
        assertTrue(first.getBoolean("more"))
        // 10 events added and the next line looked at to know there is more.
        assertEquals(11, spool.scannedLines)

        val second = spool.read(first.getLong("epoch"), first.eventSequences().last(), 10)
        assertEquals((11..20).map { "e$it" }, second.eventNames())
        assertEquals(11, spool.scannedLines)
        assertEquals(1, segments().size)

        val third = spool.read(first.getLong("epoch"), second.eventSequences().last(), 10)
        assertEquals((21..30).map { "e$it" }, third.eventNames())
        assertFalse(third.getBoolean("more"))
        assertEquals(10, spool.scannedLines)
    }

    @Test fun aCursorMovedBackRescansTheSegmentFromItsStart() {
        val spool = spool()
        for (i in 1..30) spool.append(event("e$i"))
        val page = spool.read(0, 0, 20)
        val epoch = page.getLong("epoch")

        // The app asks again from an earlier cursor than the cached position covers.
        val earlier = spool.read(epoch, 5, 10)
        assertEquals((6..15).map { "e$it" }, earlier.eventNames())
        assertTrue(earlier.getBoolean("more"))
        // 5 skipped lines, 10 added and one looked at.
        assertEquals(16, spool.scannedLines)
    }

    @Test fun eventsAppendedAfterAPageAreReadFromWhereItStopped() {
        val spool = spool()
        for (i in 1..5) spool.append(event("e$i"))
        val page = spool.read(0, 0, 10)
        assertEquals(5, page.eventNames().size)

        for (i in 6..8) spool.append(event("e$i"))
        val next = spool.read(page.getLong("epoch"), page.eventSequences().last(), 10)
        assertEquals(listOf("e6", "e7", "e8"), next.eventNames())
        assertFalse(next.getBoolean("more"))
        assertEquals(3, spool.scannedLines)
    }

    @Test fun aDeletedSegmentLeavesNothingThatChangesTheNextRead() {
        val spool = spool(segmentBytes = 1)
        for (name in listOf("a", "b", "c")) spool.append(event(name))
        val first = spool.read(0, 0, 1)
        val second = spool.read(first.getLong("epoch"), first.eventSequences().last(), 10)
        assertEquals(listOf("b", "c"), second.eventNames())
        // events-1 was deleted with the read above; the older segment's cached position does not
        // make the next read skip or repeat anything.
        val third = spool.read(first.getLong("epoch"), second.eventSequences().last(), 10)
        assertTrue(third.eventNames().isEmpty())
        assertFalse(third.getBoolean("more"))
    }

    @Test fun sealedEventsReadBackOnlyWithTheAppsKey() {
        val pair = rsa()
        val spool = spool()
        spool.setEncryptionKey(publicText(pair))
        spool.append(event("secret-camera"))

        val onDisk = File(directory.root, "events-1.jsonl").readText()
        assertFalse("the event body must not be on disk in plain text", onDisk.contains("secret-camera"))
        assertFalse(onDisk.contains("\"kind\""))
        val page = spool.read(0, 0, 10)
        assertEquals(listOf("secret-camera"), decode(page, pair).map { it.getString("name") })
        assertEquals(listOf(1L), page.eventSequences())
    }

    @Test fun aChangedKeyStartsANewSegmentAndOlderSealedEventsStillOpen() {
        val first = rsa()
        val second = rsa()
        val spool = spool()
        spool.setEncryptionKey(publicText(first))
        spool.append(event("a"))
        spool.setEncryptionKey(publicText(second))
        spool.append(event("b"))

        val page = spool.read(0, 0, 10)
        val events = page.getJSONArray("events")
        val names = (0 until events.length()).map { i ->
            val envelope = events.getJSONObject(i)
            val pair = if (envelope.getString(SpoolCrypto.SEG) == "1") first else second
            decodeOne(envelope, page.getJSONObject(SpoolCrypto.KEYS), pair).getString("name")
        }
        assertEquals(listOf("a", "b"), names)
        assertEquals(2, page.getJSONObject(SpoolCrypto.KEYS).length())
        assertNotEquals(publicText(first), publicText(second))
    }

    @Test fun aRestartedMonitorKeepsSealingInsteadOfAppendingPlainLines() {
        val pair = rsa()
        val spool = spool()
        spool.setEncryptionKey(publicText(pair))
        spool.append(event("a"))

        val reopened = spool()
        reopened.setEncryptionKey(publicText(pair))
        reopened.append(event("b"))

        val page = reopened.read(0, 0, 10)
        assertEquals(listOf("a", "b"), decode(page, pair).map { it.getString("name") })
        assertFalse("neither segment holds a plain event line", segments().any { it.readText().contains("\"kind\"") })
    }

    @Test fun linesAreHandedOverAcrossReadBlocksWithTheirOffsets() {
        val file = File(directory.root, "lines.txt")
        file.writeText("alpha\n\nbeta gamma delta\nlast")
        val expected = listOf("alpha" to 6L, "" to 7L, "beta gamma delta" to 24L, "last" to 28L)
        // Any block size, including one that falls inside every line, gives the same lines and offsets.
        for (block in listOf(1, 2, 3, 5, 8, 64)) {
            val seen = ArrayList<Pair<String, Long>>()
            spool().forEachLine(file, 0, block) { line, offset -> seen += line to offset; true }
            assertEquals("block $block", expected, seen)
        }
        // Stopping on a line leaves it counted as visited and the rest unread.
        val partial = ArrayList<String>()
        spool().forEachLine(file, 0, 4) { line, _ -> partial += line; partial.size < 2 }
        assertEquals(listOf("alpha", ""), partial)
        // From the middle of a segment the rest reads from there.
        val tail = ArrayList<Pair<String, Long>>()
        spool().forEachLine(file, 7, 3) { line, offset -> tail += line to offset; true }
        assertEquals(listOf("beta gamma delta" to 24L, "last" to 28L), tail)
        // A multi-byte character cut by a block boundary is still read whole.
        val utf = File(directory.root, "utf.txt")
        utf.writeText("甲\n乙丙\n")
        val decoded = ArrayList<Pair<String, Long>>()
        spool().forEachLine(utf, 0, 1) { line, offset -> decoded += line to offset; true }
        assertEquals(listOf("甲" to 4L, "乙丙" to 11L), decoded)
    }

    // Free space is always given: a test that asked the host disk would change meaning on a full machine.
    private fun spool(segmentBytes: Long = 1024 * 1024, usable: Long = Long.MAX_VALUE) =
        EventSpool(directory.root, segmentBytes) { usable }

    private fun rsa(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun publicText(pair: KeyPair): String = Base64.getEncoder().encodeToString(pair.public.encoded)

    private fun decodeOne(envelope: JSONObject, keys: JSONObject, pair: KeyPair): JSONObject {
        val wrapped = keys.getString(envelope.getString(SpoolCrypto.SEG))
        val aes = SpoolCrypto.unwrap(pair.private, Base64.getDecoder().decode(wrapped))
        val blob = Base64.getDecoder().decode(envelope.getString(SpoolCrypto.ENC))
        val seq = envelope.getLong("seq")
        return JSONObject(String(SpoolCrypto.open(aes, seq, blob), Charsets.UTF_8)).put("seq", seq)
    }

    private fun decode(page: JSONObject, pair: KeyPair): List<JSONObject> {
        val events = page.getJSONArray("events")
        return (0 until events.length()).map { decodeOne(events.getJSONObject(it), page.getJSONObject(SpoolCrypto.KEYS), pair) }
    }

    private fun event(name: String) = JSONObject().put("kind", "access").put("name", name)

    private fun segments(): List<File> =
        directory.root.listFiles { f -> f.name.startsWith("events-") && f.name.endsWith(".jsonl") }.orEmpty().toList()

    private fun JSONObject.eventNames(): List<String> = (0 until getJSONArray("events").length())
        .map { getJSONArray("events").getJSONObject(it).getString("name") }

    private fun JSONObject.eventSequences(): List<Long> = (0 until getJSONArray("events").length())
        .map { getJSONArray("events").getJSONObject(it).getLong("seq") }
}