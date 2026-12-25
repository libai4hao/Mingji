// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.probe.IProbeService
import com.libai4hao.mingji.util.SpoolCrypto
import org.json.JSONArray
import org.json.JSONObject

/** Copies the monitor's spool and the system access history into the local store. */
/** [onFailure] hears of a read that failed, for a problem report; [elapsed] times the retry waits. */
class MingjiSync(
    private val store: MingjiStorage,
    private val rules: AccessRules,
    private val elapsed: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val onFailure: (what: String, error: Throwable) -> Unit = { _, _ -> }
) {

    /**
     * Opens events the monitor sealed with the app's public key. Null reads plain spools only (as
     * the app did before the monitor had a key, and unit tests that do not exercise sealing).
     */
    var decoder: SpoolDecryptor? = null

    private var discreteRetryAfter = 0L
    private var countsRetryAfter = 0L

    /**
     * Reports whether local records changed. With [history], now and then it also reads the system's
     * own records, which reach back before monitoring began: the per-access record (about a week, a
     * few kinds of data, with times) and the long-term counts (every kind of data, per day). The
     * background notice update passes `false`: a run of dumpsys while the user is in another app is
     * not worth knowing about the system's history before a minute from now.
     */
    fun sync(service: IProbeService, now: Long = System.currentTimeMillis(), history: Boolean = true): Boolean {
        // A malformed answer from the spool must not keep the system-history reads from running.
        var changed = runCatching { pullEvents(service) > 0 }
            .onFailure { android.util.Log.w(TAG, "monitor events not read", it); onFailure("monitor events not read", it) }
            .getOrDefault(false)
        if (!history) return changed
        return syncHistory(service, now) || changed
    }

    /** Reads only the system's own access record and counts; the monitor's spool is left as read. */
    fun syncHistory(service: IProbeService, now: Long = System.currentTimeMillis()): Boolean {
        var changed = false
        val nowElapsed = elapsed()
        // A phone whose dump has no discrete history is not asked again: the flag is kept in the
        // record, so every later sync skips the read instead of asking again on every retry.
        if (store.meta(KEY_DISCRETE_UNSUPPORTED) == 0L &&
            nowElapsed >= discreteRetryAfter && now - store.meta(KEY_DISCRETE_READ_AT) >= DISCRETE_EVERY_MS
        ) {
            discreteRetryAfter = nowElapsed + HISTORY_RETRY_MS
            val discrete = runCatching { pullDiscrete(service) }
                .onFailure { android.util.Log.w(TAG, "system access record not read", it); onFailure("system access record not read", it) }
                .getOrNull()
            changed = changed || discrete?.changed == true
            when (discrete) {
                // The time is committed only after the last page of a whole, successful read.
                is DiscreteRead.Done -> store.setMeta(store.database(), KEY_DISCRETE_READ_AT, now)
                is DiscreteRead.Unsupported -> {
                    store.setMeta(store.database(), KEY_DISCRETE_UNSUPPORTED, 1)
                    android.util.Log.w(TAG, "system access record not supported: ${discrete.reason}")
                    onFailure("system access record not supported", UnsupportedOperationException(discrete.reason))
                }
                // A failed or incomplete read keeps the old time: the next sync after HISTORY_RETRY_MS
                // tries again instead of waiting out the whole refresh interval.
                is DiscreteRead.Failed -> {
                    android.util.Log.w(TAG, "system access record not read: ${discrete.reason}")
                    onFailure("system access record not read", IllegalStateException(discrete.reason))
                }
                null -> Unit
            }
        }
        if (nowElapsed >= countsRetryAfter && now - store.meta(KEY_COUNTS_READ_AT) >= COUNTS_EVERY_MS) {
            countsRetryAfter = nowElapsed + HISTORY_RETRY_MS
            val counts = runCatching { pullCounts(service, now) }
                .onSuccess { store.setMeta(store.database(), KEY_COUNTS_READ_AT, now) }
                .onFailure { android.util.Log.w(TAG, "system access counts not read", it); onFailure("system access counts not read", it) }
            changed = changed || counts.getOrDefault(false)
        }
        return changed
    }

    /** What one refresh of the system's per-access record came to. [changed] counts rows stored. */
    private sealed interface DiscreteRead {
        val changed: Boolean
        data class Done(override val changed: Boolean) : DiscreteRead
        data class Unsupported(override val changed: Boolean, val reason: String) : DiscreteRead
        data class Failed(override val changed: Boolean, val reason: String) : DiscreteRead
    }

    /**
     * Each refresh pages through one snapshot. Commit the time cursor only after its last page; a
     * page the monitor reports as failed or incomplete ends the read as [DiscreteRead.Failed] so
     * nothing is committed and the failure is reported (rows of the pages read so far are kept and
     * count as a change). An empty page with status "ok" is a whole answer: there are no records.
     */
    private fun pullDiscrete(service: IProbeService): DiscreteRead {
        val from = store.meta(KEY_DISCRETE_FROM)
        val exclusions = store.exclusions
        var offset = 0
        var changed = false
        while (true) {
            val page = JSONObject(service.readDiscreteHistory(from, offset, PAGE_HISTORY))
            when (val status = page.optString("status", STATUS_OK)) {
                STATUS_OK -> Unit
                STATUS_UNSUPPORTED -> return DiscreteRead.Unsupported(changed, page.optString("reason").ifEmpty { "unsupported" })
                STATUS_FAILED, STATUS_INCOMPLETE -> {
                    check(status != STATUS_INCOMPLETE || offset > 0) { "Invalid discrete history page status" }
                    return DiscreteRead.Failed(changed, page.optString("reason").ifEmpty { "system access record not read ($status)" })
                }
                else -> throw IllegalStateException("Unknown discrete history page status: $status")
            }
            val events = page.getJSONArray("events")
            val next = page.getInt("next")
            val more = page.getBoolean("more")
            check(next == offset + events.length() && (!more || next > offset)) { "Invalid discrete history page" }
            if (events.length() == 0) break
            val db = store.database()
            db.beginTransaction()
            store.beginHourDirtyBatch()
            var committed = false
            try {
                for (i in 0 until events.length()) {
                    val e = events.getJSONObject(i)
                    val uid = e.getInt("uid")
                    val pkg = e.str("pkg")
                    if (exclusions.hides(uid, pkg) || exclusions.blocks(uid, pkg, e.getLong("t"), e.getLong("end"))) continue
                    if (rules.categoryOf(e.getString("op")) == null) continue
                    val inserted = store.insertAccess(db, MingjiStore.Access(
                        t = e.getLong("t"), end = e.getLong("end"), op = e.getString("op"), uid = uid,
                        pkg = pkg, attr = e.str("attr"), count = e.optInt("count", 1), state = e.str("state"), screen = null,
                        result = 0, proxied = e.optString("via").endsWith("d"), source = "system"
                    ))
                    changed = changed || inserted
                }
                if (!more) store.setMeta(db, KEY_DISCRETE_FROM, events.getJSONObject(events.length() - 1).getLong("t"))
                store.flushHourDirtyBatch(db)
                db.setTransactionSuccessful()
                committed = true
            } finally {
                if (!committed) store.discardHourDirtyBatch()
                db.endTransaction()
            }
            if (!more) break
            offset = next
        }
        return DiscreteRead.Done(changed)
    }

    /**
     * The system's long-term counts for the last [COUNT_DAYS] days. Its slots are merged into coarser
     * ones as they age, so the whole stretch is read again and replaces what was read before.
     */
    private fun pullCounts(service: IProbeService, now: Long): Boolean {
        val since = now - COUNT_DAYS * DAY_MS
        val exclusions = store.exclusions
        val counts = ArrayList<MingjiStore.OpCount>()
        val slots = ArrayList<LongRange>()
        var skip = 0
        while (true) {
            val page = JSONObject(service.readHistoricalOps(since, skip, PAGE_SLOTS))
            // The page says itself whether more follow. A page without that mark is not read as the
            // last one, and neither is one that says more follow while holding nothing.
            val slotsPage = page.getJSONArray("slots")
            val more = page.getBoolean("more")
            for (i in 0 until slotsPage.length()) {
                val slot = slotsPage.getJSONObject(i)
                val from = slot.getLong("from")
                val to = slot.getLong("to")
                slots += from..maxOf(from, to - 1)
                val ops = slot.getJSONArray("ops")
                for (j in 0 until ops.length()) {
                    val o = ops.getJSONObject(j)
                    // A maker's own operations are kept too: their meaning is not published, but that a
                    // component used them, and when the user was not using it, is still worth showing.
                    val op = o.getString("op")
                    if (rules.categoryOf(op) == null && !SystemCount.isVendor(op)) continue
                    val uid = o.getInt("uid")
                    val pkg = o.getString("pkg")
                    if (exclusions.hides(uid, pkg) || exclusions.blocks(uid, pkg, from, to - 1)) continue
                    counts += MingjiStore.OpCount(from, to, uid, pkg,
                        o.getString("op"), o.getLong("fg"), o.getLong("bg"), o.getLong("fgRejected"), o.getLong("bgRejected"),
                        o.optLong("durationMs"))
                }
            }
            if (!more) break
            check(slotsPage.length() > 0) { "an empty page of counts that says more follow" }
            skip += slotsPage.length()
        }
        // A read that reached the page marked as the last is the whole report: an empty one says the
        // system keeps no counts for the window any more, so what stands is replaced as well. A read
        // that fails throws before here (the monitor reports it instead of answering empty), which
        // leaves the counts already stored until the next read succeeds.
        return store.replaceOpCounts(counts, since, slots)
    }

    @Suppress("TooGenericExceptionCaught") // a malformed page can fail as JSON, SQLite or check() alike
    fun pullEvents(service: IProbeService): Int {
        val exclusions = store.exclusions
        var stored = 0
        var epoch = store.meta(KEY_EVENT_EPOCH)
        var after = store.meta(KEY_EVENT_SEQ)
        while (true) {
            val page = try {
                JSONObject(service.readEvents(epoch, after, PAGE))
            } catch (error: android.os.RemoteException) {
                // The page did not arrive. What was stored stays, the cursor with it, and the next
                // sync asks for the same page again.
                android.util.Log.w(TAG, "monitor events not read", error)
                onFailure("monitor events not read", error)
                return stored
            }
            try {
                val pageEpoch = page.getLong("epoch")
                val last = page.getLong("last")
                val more = page.getBoolean("more")
                val events = page.getJSONArray("events")
                val pageKeys = page.optJSONObject(SpoolCrypto.KEYS) ?: JSONObject()
                var sealFailureReported = false
                // The spool answers from its start unless the cursor is one of its own epoch, inside its
                // sequence. Only a cursor it honoured says which events were dropped before this read:
                // with another epoch, or a record that never read this spool, the events before the first
                // one read may have been read already, so nothing among them is called lost.
                val cursorValid = pageEpoch == epoch && after in 0..last
                if (!cursorValid) after = 0L
                if (events.length() == 0 && after == last && cursorValid) break
                check(!more || events.length() > 0) { "Empty event page with more rows" }
                val db = store.database()
                db.beginTransaction()
                store.beginHourDirtyBatch()
                var committed = false
                try {
                    val pageAfter = after
                    var lost = 0L
                    var lossTime = 0L
                    for (i in 0 until events.length()) {
                        // A non-object entry is as poisoned as a missing sequence: report it and go on
                        // with the rest of the page rather than stalling every later sync.
                        val event = events.optJSONObject(i)
                        if (event == null) {
                            reportEventFailure(IllegalStateException("Invalid monitor event"))
                            continue
                        }
                        val sequence = event.optLong("seq", Long.MIN_VALUE)
                        if (sequence <= after || sequence > last) {
                            reportEventFailure(IllegalStateException("Invalid event sequence"))
                            continue
                        }
                        // A sealed event is opened before anything reads its time. One that cannot be
                        // opened (the app's key is gone, or the bytes were altered) is counted as lost
                        // like events dropped from the spool, and the cursor moves past it.
                        val plain: JSONObject
                        if (event.has(SpoolCrypto.ENC)) {
                            val opened = runCatching {
                                checkNotNull(decoder) { "no key to open sealed monitor events" }.decode(event, pageKeys, sequence)
                            }
                            val decoded = opened.getOrNull()
                            if (decoded == null) {
                                if (cursorValid && sequence - after > 1L) lost += sequence - after - 1
                                lost += 1
                                if (lossTime == 0L) lossTime = System.currentTimeMillis()
                                if (!sealFailureReported) {
                                    sealFailureReported = true
                                    reportEventFailure(opened.exceptionOrNull() ?: IllegalStateException("sealed event not readable"))
                                }
                                after = sequence
                                continue
                            }
                            plain = decoded
                        } else {
                            plain = event
                        }
                        // One bad event is reported and rolled back on its own; the cursor still moves
                        // past it so a poisoned spool entry cannot stall every later sync.
                        db.execSQL("SAVEPOINT event")
                        val error = runCatching {
                            if (cursorValid && sequence - after > 1L) {
                                lost += sequence - after - 1
                                if (lossTime == 0L) lossTime = plain.getLong("t")
                            }
                            // A uid the monitor could not resolve names no app, so no rule about one can
                            // block what it recorded.
                            val resolved = !plain.has("uid") || plain.getInt("uid") >= 0
                            if (!resolved || !exclusions.blocksEvent(plain)) {
                                if (apply(db, plain)) stored++
                            }
                        }.exceptionOrNull()
                        if (error == null) {
                            db.execSQL("RELEASE SAVEPOINT event")
                        } else {
                            db.execSQL("ROLLBACK TO SAVEPOINT event")
                            db.execSQL("RELEASE SAVEPOINT event")
                            reportEventFailure(error)
                        }
                        after = sequence
                    }
                    // A page that asks for another one without advancing the cursor would repeat forever
                    // (for example, only poison entries and "more": true). Report it and retry on a later sync.
                    check(!more || after != pageAfter) { "Monitor event page made no progress" }
                    if (!more && last > after) {
                        if (cursorValid) lost += last - after
                        after = last
                        if (lossTime == 0L) lossTime = System.currentTimeMillis()
                    }
                    if (lost > 0 && store.insertMonitorEvent(db, MingjiStore.MonitorEvent(lossTime, "lost", lost.toString())) != -1L) stored++
                    if (pageEpoch != epoch && epoch != 0L) {
                        // The spool is not the one this record was read from: the events before this read
                        // cannot be told from the ones it already holds, so the record says so instead.
                        if (store.insertMonitorEvent(db, MingjiStore.MonitorEvent(System.currentTimeMillis(), EPOCH_CHANGED, "changed")) != -1L) stored++
                    }
                    epoch = pageEpoch
                    store.setMeta(db, KEY_EVENT_EPOCH, epoch)
                    store.setMeta(db, KEY_EVENT_SEQ, after)
                    store.flushHourDirtyBatch(db)
                    db.setTransactionSuccessful()
                    committed = true
                } finally {
                    if (!committed) store.discardHourDirtyBatch()
                    db.endTransaction()
                }
                if (!more) break
            } catch (error: Exception) {
                // A page this record cannot make sense of is reported once; the pages already stored stay
                // and their cursor is kept, and the caller still gets the count of what was stored.
                android.util.Log.w(TAG, "monitor events not read", error)
                onFailure("monitor events not read", error)
                return stored
            }
        }
        return stored
    }

    private fun reportEventFailure(error: Throwable) {
        android.util.Log.w(TAG, "monitor event not read", error)
        onFailure("monitor event not read", error)
    }

    /** Applies one event; false when it was a note the record already held and nothing was stored. */
    private fun apply(db: android.database.sqlite.SQLiteDatabase, e: JSONObject): Boolean {
        when (e.getString("kind")) {
            "access" -> store.insertAccess(db, MingjiStore.Access(
                t = e.getLong("t"), end = e.optLong("end", e.getLong("t")), op = e.getString("op"),
                uid = e.getInt("uid"), pkg = e.str("pkg"), attr = e.str("attr"), count = e.optInt("count", 1),
                state = e.str("state"), screen = if (e.has("screen")) e.getBoolean("screen") else null,
                result = e.optInt("result"), proxied = e.optInt("flags") and PROXIED_FLAGS != 0, source = "live"
            ))
            "active" -> if (e.getBoolean("active")) {
                store.insertAccess(db, MingjiStore.Access(
                    t = e.getLong("t"), end = e.getLong("t"), op = e.getString("op"), uid = e.getInt("uid"),
                    pkg = e.str("pkg"), attr = e.str("attr"), count = 1, state = e.str("state"),
                    screen = if (e.has("screen")) e.getBoolean("screen") else null, result = 0, proxied = false,
                    source = "active"
                ))
            } else {
                store.closeSession(db, e.getString("op"), e.getInt("uid"), e.str("pkg"), e.str("attr"), e.getLong("t"))
            }
            "call" -> store.insertCall(db, MingjiStore.Call(
                t = e.getLong("t"), end = e.optLong("end", e.getLong("t")), uid = e.getInt("uid"), pid = e.optInt("pid", -1),
                process = e.str("process"), iface = e.getString("iface"), method = e.getString("method"),
                count = e.optInt("count", 1), state = e.str("state"), screen = if (e.has("screen")) e.getBoolean("screen") else null,
                thread = e.str("thread")
            ))
            "net" -> store.insertConnection(db, MingjiStore.Connection(
                t = e.getLong("t"), end = e.optLong("end", e.getLong("t")), uid = e.getInt("uid"), proto = e.getString("proto"),
                addr = e.getString("addr"), port = e.getInt("port"), count = e.optInt("count", 1), state = e.str("state"),
                screen = if (e.has("screen")) e.getBoolean("screen") else null,
                sent = if (e.has("sent")) e.getLong("sent") else null,
                received = if (e.has("received")) e.getLong("received") else null,
                sentUnattended = if (e.has("sentUnattended")) e.getLong("sentUnattended") else null
            ))
            "monitor" -> return store.insertMonitorEvent(db, MingjiStore.MonitorEvent(
                e.getLong("t"), e.getString("state"), e.str("reason"),
                // Protocol 42: a gap note may carry the stretch it covers; anything not longer than its start is no stretch.
                if (e.has("until")) e.getLong("until").takeIf { it > e.getLong("t") } else null
            )) != -1L
            "proc_start" -> store.insertProcess(db, MingjiStore.ProcessStart(
                e.getLong("t"), e.getInt("pid"), e.getInt("uid"), e.getString("process"),
                e.optString("reason"), e.optString("component")
            ))
        }
        return true
    }

    private fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key).ifEmpty { null }

    private companion object {
        const val TAG = "MingjiSync"
        const val KEY_EVENT_SEQ = "event_seq"
        const val KEY_EVENT_EPOCH = "event_epoch"
        const val KEY_DISCRETE_FROM = "system_access_from"
        const val KEY_DISCRETE_READ_AT = "system_access_read_at"
        /** Set once the phone reported that its appops dump has no discrete history. */
        const val KEY_DISCRETE_UNSUPPORTED = "system_access_unsupported"
        const val KEY_COUNTS_READ_AT = "system_counts_read_at"
        // Read result statuses of IProbeService.readDiscreteHistory.
        const val STATUS_OK = "ok"
        const val STATUS_UNSUPPORTED = "unsupported"
        const val STATUS_FAILED = "failed"
        const val STATUS_INCOMPLETE = "incomplete"
        const val HISTORY_RETRY_MS = 60_000L
        const val DISCRETE_EVERY_MS = 10 * 60_000L
        const val COUNTS_EVERY_MS = 30 * 60_000L
        const val COUNT_DAYS = 31
        const val DAY_MS = 24 * 3_600_000L
        const val PAGE_HISTORY = 2_000
        const val PAGE_SLOTS = 8
        const val PAGE = 500
        // AppOpsManager.OP_FLAG_TRUSTED_PROXIED | OP_FLAG_UNTRUSTED_PROXIED
        const val PROXIED_FLAGS = 8 or 16
    }
}
