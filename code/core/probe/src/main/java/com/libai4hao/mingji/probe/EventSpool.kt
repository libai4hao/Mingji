// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import com.libai4hao.mingji.util.SpoolCrypto
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.PublicKey
import java.security.SecureRandom
import java.util.Base64

/**
 * Append-only record of what the monitor observed, kept until the app has read it.
 *
 * Events go into segment files named after their first sequence number. Segments the app has read
 * are deleted on its next read, so the spool only grows while the app is not opened. Beyond
 * [limitBytes] (0: no limit), or when free space falls below [MIN_FREE_BYTES], the oldest segment
 * is dropped; the app sees the gap in sequence numbers and reports the loss.
 */
internal class EventSpool(
    private val directory: File,
    private val segmentBytes: Long = SEGMENT_BYTES,
    /** Free space where [directory] sits, as the file system reports it; a test gives a number. */
    private val usableBytes: () -> Long = { directory.usableSpace },
) {
    @Volatile var limitBytes = DEFAULT_LIMIT_BYTES
    @Volatile var exclusions = MonitoringExclusions()

    private var seq: Long
    /** The segment [output] appends to. The resident writer forbids deleting or renaming it: call [closeWriter] first. */
    private var current: File
    private val epoch: Long
    private var rotateAfterWriteFailure = false
    /** Bytes in [current] as last counted by this spool; the file is not asked on every event. */
    private var currentBytes = 0L
    /** The app's public key events are sealed under; null keeps the spool in plain lines. */
    private var encryptionKey: PublicKey? = null
    private var encryptionKeyText: String? = null
    /** The AES key of [current] while it is an encrypted segment; null for a plain one. */
    private var segmentKey: ByteArray? = null

    init {
        directory.mkdirs()
        val existing = segments()
        val last = existing.lastOrNull()
        val tail = last?.let(::scanTail)
        seq = tail?.sequence ?: 0L
        // Leave a damaged line in its original segment so that later writes cannot join it.
        // An empty successor also records the gap if the probe exits again before writing.
        current = if (last != null && !endsWithNewline(last)) {
            if (tail?.validLastLine != true) seq++
            segmentFile(seq + 1).also { it.createNewFile() }
        } else last ?: segmentFile(seq + 1)
        currentBytes = current.length()
        // The key this segment was sealed under is only known once the configuration is restored;
        // starting a fresh segment on the next event keeps an encrypted tail from being written in
        // plain text (or under a key that is gone).
        if (last != null && last.length() > 0) rotateAfterWriteFailure = true
        val identity = File(directory, "events-epoch")
        epoch = (if (existing.isEmpty()) null else runCatching { identity.readText().toLong() }.getOrNull())
            ?: java.security.SecureRandom().nextLong().ushr(1).coerceAtLeast(1L).also {
                val temp = File(directory, ".events-epoch")
                temp.writeText(it.toString())
                java.nio.file.Files.move(temp.toPath(), identity.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
    }

    /** Events kept between two checks for space; each check lists the segments and asks the file system. */
    private var appendsSinceTrim = 0

    /**
     * Seals events under [encoded] (the app's X.509 RSA public key in base64), or writes plain lines
     * when null. A segment already being written was sealed under the previous key, so it is closed
     * and the next event starts a fresh one; a malformed key leaves the spool as it was.
     */
    @Synchronized
    fun setEncryptionKey(encoded: String?) {
        val text = encoded?.trim()?.takeIf { it.isNotEmpty() }
        if (text == encryptionKeyText) return
        val parsed = text?.let(SpoolCrypto::parsePublicKey)
        encryptionKeyText = text
        encryptionKey = parsed
        closeWriter()
        rotateAfterWriteFailure = true
        segmentKey = null
    }

    /**
     * The open output for [current], kept across appends so an event costs one write, not open and close.
     * [current] is the newest segment and is never deleted or renamed while its writer may be open;
     * [deleteSegment] enforces this, and any future code that retires or moves [current] must call
     * [closeWriter] first.
     */
    private var output: java.io.FileOutputStream? = null

    /** Deletes a retired segment, refusing the open one so [output] never writes into a deleted file. */
    private fun deleteSegment(file: File) {
        check(file != current) { "the open spool segment must not be deleted while its writer is open" }
        file.delete()
    }

    private fun writer(): java.io.FileOutputStream {
        val open = output
        // A file made read-only is reopened, so the write fails and the next event starts a fresh
        // segment, as it did when every append opened the file.
        if (open != null && current.canWrite()) return open
        closeWriter()
        return java.io.FileOutputStream(current, true).also { output = it }
    }

    private fun closeWriter() {
        runCatching { output?.close() }
        output = null
    }

    @Synchronized
    fun append(event: JSONObject) {
        // A uid the monitor could not resolve names no app, so no rule about one blocks what it recorded.
        val resolved = !event.has("uid") || event.getInt("uid") >= 0
        if (resolved && exclusions.blocksEvent(event)) return
        // A copy, so the caller keeps its own object: the sequence number is the spool's, not theirs.
        // Copying the entries rather than writing and parsing the event again saves a serialization
        // of every event; nested objects are shared and never changed here.
        val row = JSONObject()
        val names = event.keys()
        while (names.hasNext()) {
            val key = names.next()
            row.put(key, event.get(key))
        }
        row.put("seq", ++seq)
        val plain = (row.toString() + "\n").toByteArray(Charsets.UTF_8)
        val rotating = rotateAfterWriteFailure || currentBytes >= segmentBytes
        if (rotating) {
            closeWriter()
            val target = segmentFile(seq)
            // A header-only segment is named after the event it has yet to hold; restarting under a
            // new key replaces it instead of appending a second header.
            if (target == current && currentBytes > 0) current.delete()
            current = target
            currentBytes = 0L
            segmentKey = null
        }
        rotateAfterWriteFailure = true
        try {
            val out = writer()
            val key = segmentKeyFor(out)
            val bytes = if (key == null) plain else sealedLine(key, seq, plain)
            out.write(bytes)
            currentBytes += bytes.size
            rotateAfterWriteFailure = false
        } catch (error: java.io.IOException) {
            closeWriter()
            throw error
        }
        // Trim when a segment is done and now and then while one grows: a check per event would cost a
        // listing of up to a few dozen segments plus a stat of each, tens of system calls per event.
        if (rotating || ++appendsSinceTrim >= TRIM_EVERY_EVENTS) {
            appendsSinceTrim = 0
            trim()
        }
    }

    private val random = SecureRandom()

    /**
     * The AES key [current] is sealed with, starting an encrypted segment when the file is still
     * empty and the app gave a public key. Null keeps the line in plain text.
     */
    private fun segmentKeyFor(out: java.io.FileOutputStream): ByteArray? {
        segmentKey?.let { return it }
        val publicKey = encryptionKey ?: return null
        if (currentBytes != 0L) return null
        val key = ByteArray(32).also { random.nextBytes(it) }
        val header = JSONObject().put(SpoolCrypto.HEADER, SpoolCrypto.FORMAT)
            .put(SpoolCrypto.KEY, Base64.getEncoder().encodeToString(SpoolCrypto.wrap(publicKey, key)))
        val line = (header.toString() + "\n").toByteArray(Charsets.UTF_8)
        out.write(line)
        currentBytes += line.size
        segmentKey = key
        return key
    }

    private fun sealedLine(key: ByteArray, sequence: Long, plain: ByteArray): ByteArray {
        val sealed = SpoolCrypto.seal(key, sequence, plain, random)
        val envelope = JSONObject().put("seq", sequence)
            .put(SpoolCrypto.SEG, firstSequence(current).toString())
            .put(SpoolCrypto.ENC, Base64.getEncoder().encodeToString(sealed))
        return (envelope.toString() + "\n").toByteArray(Charsets.UTF_8)
    }

    /** The wrapped segment key on the first line of [file], or null when the segment is plain text. */
    private fun headerKey(file: File): String? {
        val line = runCatching { file.bufferedReader(Charsets.UTF_8).use { it.readLine() } }.getOrNull() ?: return null
        val header = runCatching { JSONObject(line) }.getOrNull() ?: return null
        if (header.optInt(SpoolCrypto.HEADER) != SpoolCrypto.FORMAT) return null
        return header.optString(SpoolCrypto.KEY).takeIf { it.isNotEmpty() }
    }

    /**
     * Events after [after], oldest first, at most [max]. [after] is what the app has stored, so
     * segments that end at or before it are deleted. "first" is the oldest sequence still kept.
     *
     * Each segment remembers where its last page stopped ([ScanMark]), so paging through an 8 MB
     * segment continues from there instead of parsing its lines again from the start for every page.
     * The mark is used only while the file still holds at least that many bytes and the cursor did
     * not move back before what the mark already covered; otherwise the segment is read from its
     * start. A mark left for a deleted segment is dropped on the next read.
     */
    @Synchronized
    fun read(knownEpoch: Long, cursor: Long, max: Int): JSONObject {
        val after = cursor.takeIf { knownEpoch == epoch && it in 0..seq } ?: 0L
        val all = segments()
        all.zipWithNext().forEach { (segment, next) -> if (firstSequence(next) - 1 <= after) deleteSegment(segment) }
        val kept = all.filter { it.exists() }
        val keptNames = kept.mapTo(HashSet()) { it.name }
        scanMarks.keys.retainAll(keptNames)
        val events = JSONArray()
        val keys = JSONObject()
        var more = false
        scannedLines = 0
        for (file in kept) {
            val mark = scanMarks[file.name]
            val from = mark?.takeIf { it.offset <= file.length() && after >= it.consumedSeq }?.offset ?: 0L
            var pos = from
            var lastSeq = after
            var sealed = false
            forEachLine(file, from) { line, end ->
                scannedLines++
                val event = runCatching { JSONObject(line) }.getOrNull()
                if (event == null) {
                    pos = end
                    return@forEachLine true
                }
                val seq = event.optLong("seq")
                if (seq <= after) {
                    pos = end
                    return@forEachLine true
                }
                if (events.length() >= max) {
                    // Stop before this line: pos stays at the end of the last event added, so the
                    // next page starts exactly there.
                    more = true
                    return@forEachLine false
                }
                events.put(event)
                if (event.has(SpoolCrypto.ENC)) sealed = true
                lastSeq = seq
                pos = end
                true
            }
            // Only the segments that sent at least one sealed event tell the app which wrapped key
            // opens them; an old plain segment has none.
            if (sealed) headerKey(file)?.let { keys.put(firstSequence(file).toString(), it) }
            scanMarks[file.name] = ScanMark(if (lastSeq > after) lastSeq else after, pos)
            if (more) break
        }
        val first = kept.firstOrNull()?.let(::firstSequence) ?: (seq + 1)
        return JSONObject().put("epoch", epoch).put("events", events).put("last", seq).put("first", first)
            .put("more", more).put(SpoolCrypto.KEYS, keys)
    }

    /** Where the last page stopped in one segment: every line through [consumedSeq] was dealt with, up to byte [offset]. */
    private data class ScanMark(val consumedSeq: Long, val offset: Long)

    private val scanMarks = HashMap<String, ScanMark>()

    /** Lines parsed by the last [read]; lets a test check a segment was continued rather than scanned again. */
    internal var scannedLines = 0
        private set

    /**
     * Hands each line of [file] from byte [from] on to [each] with the byte offset just past it;
     * [each] returns false to stop before the line it was given counts as visited. A final line
     * without a newline is still handed over. Bytes are read in blocks of [chunkBytes] and searched
     * for newlines in place: a line is put together only when it crosses a block, and one that does
     * not is decoded straight from the block.
     */
    internal fun forEachLine(file: File, from: Long, chunkBytes: Int = 64 * 1024, each: (String, Long) -> Boolean) {
        FileInputStream(file).use { input ->
            input.channel.position(from)
            val stream = BufferedInputStream(input, chunkBytes)
            val chunk = ByteArray(chunkBytes)
            val pending = ByteArrayOutputStream(256)
            var offset = from
            while (true) {
                val read = stream.read(chunk)
                if (read < 0) {
                    // A final line without a newline is still a line; an empty tail is not.
                    if (pending.size() > 0) each(pending.toString("UTF-8"), offset)
                    return
                }
                var start = 0
                while (start < read) {
                    var end = start
                    while (end < read && chunk[end] != NL) end++
                    if (end == read) {
                        // The block ends inside a line: keep its tail for the next block.
                        pending.write(chunk, start, read - start)
                        offset += read - start
                        break
                    }
                    offset += end - start + 1
                    val text = if (pending.size() == 0) String(chunk, start, end - start, Charsets.UTF_8) else {
                        pending.write(chunk, start, end - start)
                        pending.toString("UTF-8").also { pending.reset() }
                    }
                    if (!each(text, offset)) return
                    start = end + 1
                }
            }
        }
    }

    @Synchronized
    fun sizeBytes(): Long = segments().sumOf { it.length() }

    /**
     * Drops the oldest segments while over the limit or short of space; the current one stays. Run from
     * [append] when a segment is finished and every [TRIM_EVERY_EVENTS] events, not for each event.
     */
    private fun trim() {
        var all = segments()
        while (all.size > 1) {
            val over = limitBytes > 0 && all.sumOf { it.length() } > limitBytes
            val short = usableBytes() < MIN_FREE_BYTES
            if (!over && !short) break
            deleteSegment(all.first())
            all = all.drop(1)
        }
    }

    private fun segments(): List<File> =
        directory.listFiles { f -> f.name.startsWith(PREFIX) && f.name.endsWith(SUFFIX) }.orEmpty()
            .sortedBy(::firstSequence)

    private fun segmentFile(firstSeq: Long) = File(directory, "$PREFIX$firstSeq$SUFFIX")

    private fun firstSequence(file: File): Long = file.name.removePrefix(PREFIX).removeSuffix(SUFFIX).toLongOrNull() ?: 0L

    private data class Tail(val sequence: Long, val validLastLine: Boolean)

    private fun scanTail(file: File): Tail {
        var last = firstSequence(file) - 1
        var valid = false
        file.forEachLine { line ->
            val sequence = sequenceOf(line)
            valid = sequence != null
            if (sequence != null) last = sequence
        }
        return Tail(last, valid)
    }

    private fun sequenceOf(line: String): Long? =
        runCatching { JSONObject(line).getLong("seq") }.getOrNull()

    private fun endsWithNewline(file: File): Boolean {
        val length = file.length()
        if (length == 0L) return true
        return RandomAccessFile(file, "r").use {
            it.seek(length - 1)
            it.read() == '\n'.code
        }
    }

    companion object {
        private const val NL = '\n'.code.toByte()
        private const val PREFIX = "events-"
        private const val SUFFIX = ".jsonl"
        const val SEGMENT_BYTES = 8L * 1024 * 1024
        /** How many events may go in between two checks for space; at most a few hundred KB of them. */
        const val TRIM_EVERY_EVENTS = 256
        const val DEFAULT_LIMIT_BYTES = 256L * 1024 * 1024
        /** Whatever the limit, the monitor never fills the phone. */
        const val MIN_FREE_BYTES = 512L * 1024 * 1024
    }
}
