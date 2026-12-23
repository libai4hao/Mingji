// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import com.libai4hao.mingji.util.ignoringFailure
import android.content.Context
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

internal class ProbeService(
    private val context: Context,
    private val packageName: String,
    private val ownerUid: Int,
    private val dataDirectory: File,
    private val spool: EventSpool,
    private val accessWatcher: AccessWatcher,
    private val tracer: PerfettoTracer,
    private val connectionWatcher: ConnectionWatcher,
    private val shell: ShellRunner = Shell,
    private val onDetached: () -> Unit
) : IProbeService.Stub() {
    private val startedAt = SystemClock.elapsedRealtime()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val configFile = File(dataDirectory, "config.json")
    private val attachment = Attachment()
    @Volatile private var watchedOps: Set<String> = emptySet()

    val isAttached: Boolean get() = attachment.isAttached

    override fun protocolVersion(): Int = ProbeProtocol.VERSION

    override fun attach(token: IBinder) {
        enforceOwner()
        attachment.adopt(token)
        runCatching {
            token.linkToDeath({
                if (attachment.clearIf(token)) mainHandler.post(onDetached)
            }, 0)
            check(greet(token)) { "greeting not sent" }
        }.onFailure {
            if (attachment.clearIf(token)) mainHandler.post(onDetached)
        }
    }

    /**
     * Lets go of the current attachment before offering again. The app drops a greeting that arrives
     * after its own wait (and with it the attachment it never adopted) while this side still holds
     * the token; the app only asks for another offer when it has no monitor, so that attachment is
     * stale and must not keep the offer from being sent.
     */
    fun dropAttachment() {
        attachment.drop()
    }

    /**
     * A one-way call on the app's token, made from this process: the app reads the calling uid the
     * kernel attached to it and adopts this binder only if that is the shell's.
     */
    private fun greet(token: IBinder): Boolean {
        val data = Parcel.obtain()
        return try {
            token.transact(ProbeProtocol.TOKEN_HELLO, data, null, IBinder.FLAG_ONEWAY)
        } finally {
            data.recycle()
        }
    }

    @Synchronized
    override fun configure(config: String) {
        enforceOwner()
        // A monitor that stopped on request is on its way out, so a configuration that reaches it
        // then is a late one. One whose stop failed cannot be made to record again: it leaves the
        // configuration for a monitor the supervisor starts.
        if (stopping && !stopFailed) return
        val parsed = JSONObject(config)
        val temp = File(configFile.parentFile, ".config.json")
        temp.writeText(parsed.toString())
        java.nio.file.Files.move(temp.toPath(), configFile.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        if (stopping) ProbeMain.exit(1, "stop failed; a new monitor takes over")
        apply(parsed)
    }

    /** The monitor keeps watching after restarts with the last configuration it was given. */
    fun restoreConfiguration() {
        if (configFile.exists()) apply(JSONObject(configFile.readText()))
    }

    private fun apply(config: JSONObject) {
        spool.exclusions = MonitoringExclusions.parse(config.optJSONArray("exclusions"))
        // 0 keeps everything until the app reads it, short of filling the phone.
        config.optJSONObject("spool")?.let { spool.limitBytes = it.optLong("limitMb", 256) * 1024 * 1024 }
        // The app's public key seals events at rest; a key that does not parse leaves the spool as it was.
        runCatching { spool.setEncryptionKey(config.optString("spoolKey").takeIf { it.isNotEmpty() }) }
            .onFailure { ProbeMain.log("spool key ignored: ${it.javaClass.simpleName}") }
        val ops = config.optJSONArray("ops") ?: JSONArray()
        val list = (0 until ops.length()).map { ops.getString(it) }
        val selectedOps = list.toSet()
        if (watchedOps != selectedOps) {
            watchedOps = selectedOps
            accessWatcher.watch(list)
        }
        val calls = config.optJSONObject("calls")
        val methods = calls?.optJSONArray("methods") ?: JSONArray()
        val network = config.optJSONObject("network")
        connectionWatcher.configure(network?.optBoolean("enabled") == true, network?.optLong("intervalMs") ?: 0L)
        tracer.configure(
            calls = calls?.optBoolean("enabled") == true,
            selected = (0 until methods.length()).map { methods.getString(it) },
            providerOperations = calls?.optJSONObject("providerOperations")?.let { o ->
                o.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { it to o.getString(k) } }.toMap()
            }.orEmpty(),
            packets = network?.optBoolean("enabled") == true && network.optBoolean("packets")
        )
        // The tracer's thread does not start again once it has ended. A monitor asked to trace with
        // one that is gone would record nothing and stay that way, so the supervisor starts one that
        // can, and it restores the configuration just written.
        if (tracer.enabled && !tracer.canRecord) ProbeMain.exit(1, "tracer can no longer record")
    }

    override fun readEvents(epoch: Long, afterSeq: Long, max: Int): String {
        enforceOwner()
        val page = spool.read(epoch, afterSeq, max.coerceIn(1, MAX_EVENTS_PER_READ))
        return EventPage.encode(page, MAX_PAGE_CHARS)
    }

    private data class DiscreteSnapshot(val from: Long, val rows: List<JSONObject>)
    private val discreteLock = Any()
    private var discreteSnapshot: DiscreteSnapshot? = null

    override fun readDiscreteHistory(fromTime: Long, offset: Int, max: Int): String {
        enforceOwner()
        return try {
            val latestOnly = Build.VERSION.SDK_INT == Build.VERSION_CODES.R && !appOpsDumpOptions.hasIncludeDiscrete
            if (!latestOnly && !appOpsDumpOptions.hasIncludeDiscrete) {
                DiscreteHistory.unavailable(
                    DiscreteHistory.STATUS_UNSUPPORTED, "this phone's appops dump has no discrete history", offset
                )
            } else synchronized(discreteLock) {
                val rows = if (offset == 0) {
                    discreteSnapshot = null
                    val snapshot = if (latestOnly) {
                        val dump = runAppOpsDump(emptyList()) { it == DiscreteHistory.APP_OPS_STATE }
                        DiscreteHistory.parseLatest(dump, watchedOps, fromTime, System.currentTimeMillis(), spool.exclusions)
                    } else {
                        DiscreteHistory.parse(readAppOpsDump(discrete = true), watchedOps, fromTime, spool.exclusions)
                    }
                    snapshot.also { discreteSnapshot = DiscreteSnapshot(fromTime, it) }
                } else {
                    checkNotNull(discreteSnapshot?.takeIf { it.from == fromTime }?.rows) { "Missing discrete AppOps snapshot" }
                }
                val page = DiscreteHistory.page(rows, offset, max.coerceIn(1, MAX_HISTORY_PER_READ))
                if (!page.getBoolean("more")) discreteSnapshot = null
                page.toString()
            }
        } catch (error: RuntimeException) {
            // A failed dump is not an empty history. The page says which failure it is instead:
            // "failed" for the first page (nothing was read), "incomplete" for a later one (the
            // snapshot already handed out is not a whole history). The app keeps its time cursor and
            // last complete position on either, records the reason for its problem report and tries
            // again after a short wait, where an empty page would read as "no records" and hold the
            // next read off for the whole refresh interval.
            synchronized(discreteLock) { discreteSnapshot = null }
            ParseFailures.record("discreteHistory")
            ProbeMain.log("discrete appops history unavailable: ${error.message}")
            val status = if (offset == 0) DiscreteHistory.STATUS_FAILED else DiscreteHistory.STATUS_INCOMPLETE
            DiscreteHistory.unavailable(status, error.message ?: error.javaClass.simpleName, offset)
        }
    }

    private data class HistorySnapshot(val since: Long, val slots: org.json.JSONArray)
    private var historySnapshot: HistorySnapshot? = null

    override fun readHistoricalOps(sinceTime: Long, skip: Int, max: Int): String {
        enforceOwner()
        return try {
            // Android 11's regular dump exposes access timestamps, but no historical counts.
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.R && !appOpsDumpOptions.hasHistory) countsPage(org.json.JSONArray(), false)
            else synchronized(historyLock) {
                val slots = if (skip == 0) {
                    historySnapshot = null
                    val dump = readAppOpsDump(discrete = false)
                    val discreteDump = if (AppOpsHistoryTable.contains(dump, AppOpsHistoryTable.AGGREGATED))
                        readAppOpsDump(discrete = true) else null
                    AppOpsHistory.parse(dump, watchedOps, sinceTime, System.currentTimeMillis(),
                        spool.exclusions, discreteDump, ::isMakerOp)
                        .also { historySnapshot = HistorySnapshot(sinceTime, it) }
                } else {
                    checkNotNull(historySnapshot?.takeIf { it.since == sinceTime }?.slots) { "Missing AppOps snapshot" }
                }
                val page = org.json.JSONArray()
                val end = minOf(slots.length(), skip + max.coerceIn(1, MAX_HISTORY_SLOTS))
                // The slots left out follow in the next page, which "more" says. The first slot goes
                // in whatever its size.
                var chars = 0
                var next = skip
                while (next < end) {
                    val slot = slots.get(next)
                    val size = slot.toString().length + 1
                    if (page.length() > 0 && chars + size > MAX_PAGE_CHARS) break
                    chars += size
                    page.put(slot)
                    next++
                }
                val more = next < slots.length()
                if (!more) historySnapshot = null
                countsPage(page, more)
            }
        } catch (error: RuntimeException) {
            // A failed dump is not an empty history: the app replaces the whole window with what a
            // read reaches the end of, so answering with no slots would clear counts it still holds.
            // The failure is reported instead, and the next scheduled read tries again.
            ParseFailures.record("historicalOps")
            ProbeMain.log("historical appops counts unavailable: ${error.message}")
            throw error
        }
    }

    /** A page of slots and whether more follow: the app ends the read on that, not on the page's length. */
    private fun countsPage(slots: org.json.JSONArray, more: Boolean): String =
        org.json.JSONObject().put("slots", slots).put("more", more).toString()

    private val historyLock = Any()

    private data class AppOpsDumpOptions(val hasHistory: Boolean, val hasHistoryLimit: Boolean, val hasIncludeDiscrete: Boolean)

    private val appOpsDumpOptions by lazy {
        val help = shell.run(listOf("dumpsys", "appops", "-h"))
        check(help.exitCode == 0 && !help.truncated) {
            "AppOps dump options could not be read"
        }
        val options = help.output.lineSequence().map { it.trim().substringBefore(' ') }.toSet()
        AppOpsDumpOptions(
            hasHistory = "--history" in options || "--history-limit" in options,
            hasHistoryLimit = "--history-limit" in options,
            hasIncludeDiscrete = "--include-discrete" in options
        )
    }

    private fun readAppOpsDump(discrete: Boolean): String {
        val hasHistoryLimit = appOpsDumpOptions.hasHistoryLimit
        val args = when {
            discrete && hasHistoryLimit -> listOf("--history", "--include-discrete", "0")
            discrete -> listOf("--include-discrete", "0")
            hasHistoryLimit -> listOf("--history", "--history-limit", "0")
            else -> listOf("--history")
        }
        return runAppOpsDump(args) { line ->
            if (discrete) line == DiscreteHistory.SECTION || line == AppOpsHistoryTable.DISCRETE
            else line == AppOpsHistoryTable.AGGREGATED ||
                (line.startsWith(AppOpsHistory.SECTION) &&
                    line.substringAfter(':').trimStart().startsWith("mode=HISTORICAL_MODE_ENABLED"))
        }
    }

    private fun runAppOpsDump(args: List<String>, header: (String) -> Boolean): String {
        val result = shell.run(
            listOf("dumpsys", "-t", "25", "appops") + args,
            timeoutMs = 30_000,
            maxOutputChars = APP_OPS_DUMP_CHARS
        )
        check(result.exitCode == 0 && !result.truncated && !result.output.contains("DUMP TIMEOUT") &&
            result.output.lineSequence().any { header(it.trim()) }) {
            "AppOps history could not be read"
        }
        return result.output
    }

    /**
     * An operation the maker added: the platform does not know it, or numbers it apart from its own
     * (makers that register theirs start far above the platform's hundred-odd).
     */
    private fun isMakerOp(op: String): Boolean {
        val code = runCatching {
            android.app.AppOpsManager::class.java.getMethod("strOpToOp", String::class.java).invoke(null, op) as Int
        }.getOrDefault(-1)
        return code < 0 || code >= FIRST_MAKER_OP
    }

    override fun footprint(): String {
        enforceOwner()
        val status = runCatching { File("/proc/self/status").readLines() }.getOrDefault(emptyList())
        // Proportional memory counts shared framework pages fairly; RSS would count them in full.
        val rollup = runCatching { File("/proc/self/smaps_rollup").readLines() }.getOrDefault(emptyList())
        fun kb(lines: List<String>, key: String) = lines.firstOrNull { it.startsWith("$key:") }
            ?.filter { it.isDigit() }?.toLongOrNull() ?: -1L
        val stat = runCatching { File("/proc/self/stat").readText().substringAfterLast(')').trim().split(' ') }
            .getOrDefault(emptyList())
        // utime and stime are fields 14 and 15 of /proc/<pid>/stat, i.e. 11 and 12 after the name.
        val cpuTicks = (stat.getOrNull(11)?.toLongOrNull() ?: 0L) + (stat.getOrNull(12)?.toLongOrNull() ?: 0L)
        return JSONObject()
            .put("pid", Process.myPid())
            .put("pssKb", kb(rollup, "Pss"))
            .put("privateDirtyKb", kb(rollup, "Private_Dirty"))
            .put("threads", kb(status, "Threads"))
            .put("cpuMs", cpuTicks * 10)
            .put("uptimeMs", SystemClock.elapsedRealtime() - startedAt)
            .put("spoolBytes", spool.sizeBytes())
            .toString()
    }

    override fun diagnostics(): String {
        enforceOwner()
        val log = File(dataDirectory, "probe.log")
        val text = runCatching {
            java.io.RandomAccessFile(log, "r").use { file ->
                val start = (file.length() - DIAGNOSTIC_LOG_BYTES).coerceAtLeast(0L)
                file.seek(start)
                ByteArray((file.length() - start).toInt()).also(file::readFully).toString(Charsets.UTF_8)
                    // A cut line at the start is dropped.
                    .let { if (start > 0) it.substringAfter('\n') else it }
            }
        }.getOrElse { "unreadable: ${it.javaClass.simpleName}" }
        return JSONObject()
            .put("uid", Process.myUid())
            .put("pid", Process.myPid())
            .put("context", ProbeMain.selinuxContext())
            .put("uptimeMs", SystemClock.elapsedRealtime() - startedAt)
            .put("parseFailures", ParseFailures.snapshot())
            .put("log", text)
            .toString()
    }

    /** Whether the process-start reader thread is running; set once the monitor wires it in. */
    @Volatile var eventLogAlive: () -> Boolean = { false }

    override fun capabilities(): String {
        enforceOwner()
        val (noted, active) = accessWatcher.modes()
        return JSONObject()
            .put("sdk", Build.VERSION.SDK_INT)
            .put("access", JSONObject().put("noted", noted).put("active", active))
            .put("tracer", JSONObject()
                .put("perfetto", tracer.perfettoAvailable)
                .put("callsWanted", tracer.callsRequested).put("callsOn", tracer.callsRecorded)
                .put("packetsWanted", tracer.packetsRequested).put("packetsOn", tracer.packetsRecorded)
                .put("packetSource", tracer.packetSourceRegistered))
            .put("connections", JSONObject()
                .put("enabled", connectionWatcher.watching)
                .put("intervalMs", connectionWatcher.currentIntervalMs)
                .put("readable", connectionWatcher.tablesReadable()))
            .put("processStarts", eventLogAlive())
            .toString()
    }

    private var stopPartial: Boolean? = null
    @Volatile private var stopping = false
    /** A collector would not finish, so this monitor could not complete its stop. */
    @Volatile private var stopFailed = false
    val isRecording get() = !stopping
    var finishEventLog: () -> Unit = {}
    private val stopGate = StopGate()

    override fun finishRecording(): Boolean {
        enforceOwner()
        stopPartial?.let { return it }
        // The collectors run without the service monitor: configuration, adoption and drop must not
        // queue behind a stop that can take ~25s. A second caller waits for this stop's outcome.
        if (!stopGate.claim()) return stopGate.await()
        stopping = true
        val partial = try {
            accessWatcher.finishRecording()
            val traceIncomplete = tracer.finishRecording()
            val connectionsIncomplete = connectionWatcher.finishRecording()
            finishEventLog()
            traceIncomplete || connectionsIncomplete
        } catch (error: Exception) {
            // A collector that would not finish must not leave a monitor that stays alive, records
            // nothing and takes no configuration: the stop is answered as incomplete, and it goes.
            stopFailed = true
            ProbeMain.log("stop failed: ${error.javaClass.simpleName}: ${error.message}")
            // A collector that failed before the tracer was told to end leaves it tracing; it ends
            // here too, so nothing is left claiming to record.
            if (tracer.canRecord) ignoringFailure { tracer.finishRecording() }
            true
        }
        val reason = if (partial) ProbeProtocol.STOP_PARTIAL_TRACE else "requested"
        runCatching {
            spool.append(JSONObject().put("kind", "monitor").put("state", "stop").put("reason", reason)
                .put("t", System.currentTimeMillis()))
        }.onFailure { ProbeMain.log("stop event not written: ${it.javaClass.simpleName}") }
        stopPartial = partial
        stopGate.complete(partial)
        // The app follows with shutdown once it has read the rest. A monitor left stopped would look
        // running to the app while recording nothing, so it goes on its own when none follows.
        mainHandler.postDelayed({ ProbeMain.exit(0, "stopped and no shutdown followed") }, STOPPED_EXIT_MS)
        return partial
    }

    override fun shutdown() {
        finishRecording()
        mainHandler.postDelayed({ ProbeMain.exit(0, "shutdown requested") }, 100)
    }

    private val appAccess by lazy { AppAccess(context, dataDirectory, packageName) }
    private val packageApks by lazy { PackageApks(context) }

    override fun appAccess(packageName: String, uid: Int, action: String, permission: String, expert: Boolean): String {
        enforceOwner()
        require(PACKAGE_NAME.matches(packageName))
        val user = Binder.getCallingUid() / PER_USER_RANGE
        val token = Binder.clearCallingIdentity()
        return try {
            appAccess.run(packageName, uid, user, action, permission, expert).toString()
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun packagePermissions(packages: String, permissions: String): String {
        enforceOwner()
        val token = Binder.clearCallingIdentity()
        return try {
            PackagePermissions.read(context.packageManager, packages.split(',').filter(String::isNotEmpty),
                permissions.split(',').filter(String::isNotEmpty)).toString()
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun ownedNetworkRules(): String {
        enforceOwner()
        val user = Binder.getCallingUid() / PER_USER_RANGE
        val token = Binder.clearCallingIdentity()
        return try {
            appAccess.ownedNetworkRules(user).toString()
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun ownedChanges(): String {
        enforceOwner()
        val user = Binder.getCallingUid() / PER_USER_RANGE
        val token = Binder.clearCallingIdentity()
        return try {
            appAccess.ownedChanges(user).toString()
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun specialAccess(): String {
        enforceOwner()
        val user = Binder.getCallingUid() / PER_USER_RANGE
        val token = Binder.clearCallingIdentity()
        return try {
            appAccess.specialAccess(user).toString()
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun managePackage(
        action: String, packageName: String, backupIdentity: String, keepData: Boolean, resetUpdates: Boolean
    ): String {
        enforceOwner()
        // The app decides what may be changed; the monitor only refuses what is never a target.
        require(PACKAGE_NAME.matches(packageName)) { "not a package name" }
        require(packageName != this.packageName) { "the monitor does not change its own app" }
        // Second line of defence: the app's rules refuse these too, but the monitor refuses on its own.
        if (packageName in ProbeProtocol.NEVER_CHANGE_PACKAGES) {
            return manageResult(false, "the monitor never changes $packageName", PackageChangeFailure.POLICY_BLOCKED)
        }
        require(!resetUpdates || (action == REMOVE_SYSTEM && !keepData)) { "only a whole-phone removal resets updates" }
        val user = Binder.getCallingUid() / PER_USER_RANGE
        val target = listOf("--user", "$user", packageName)
        val started = System.currentTimeMillis()
        val response = when (action) {
            "disable" -> changeEnabled(listOf("pm", "disable-user") + target, user, packageName,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER)
            "enable" -> changeEnabled(listOf("pm", "enable") + target, user, packageName,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
            "unsuspend" -> changePackageState(listOf("pm", "unsuspend") + target, user, packageName) {
                it.installed && it.suspended == false
            }
            "restore" -> changePackageState(listOf("cmd", "package", "install-existing") + target, user, packageName) { it.installed }
            // For this user only: the same app in a work profile or a second-space user stays.
            "remove" -> changePackageAbsence(
                listOf("pm", "uninstall") + (if (keepData) listOf("-k") else emptyList()) + target,
                user, packageName, checkRunning = true
            )
            REMOVE_SYSTEM -> changeWholePackage(packageName, user, keepData, resetUpdates)
            "uninstall" -> changePackageAbsence(listOf("pm", "uninstall") + target, user, packageName)
            "reinstall" -> reinstall(user, packageName, backupIdentity).let { (ok, output) ->
                val failure = if (ok) null else when {
                    output.startsWith(BACKUP_UNVERIFIED_PREFIX) -> PackageChangeFailure.BACKUP_UNVERIFIED
                    output.startsWith(NOT_APPLIED_PREFIX) -> PackageChangeFailure.NOT_APPLIED
                    output.startsWith(UNVERIFIED_PREFIX) -> PackageChangeFailure.UNVERIFIED
                    else -> null
                }
                manageResult(
                    ok,
                    output.removePrefix(BACKUP_UNVERIFIED_PREFIX)
                        .removePrefix(NOT_APPLIED_PREFIX)
                        .removePrefix(UNVERIFIED_PREFIX),
                    failure
                )
            }
            else -> throw IllegalArgumentException("unknown action $action")
        }
        // A refusal the phone wrote down itself is quoted as such; anything else keeps its own reason.
        if (action != "remove" && action != REMOVE_SYSTEM) return response
        val result = JSONObject(response)
        val failure = result.optString("failure")
        if (failure !in setOf(
                PackageChangeFailure.NOT_APPLIED.name, PackageChangeFailure.RESET_ONLY.name,
                PackageChangeFailure.POLICY_BLOCKED.name, PackageChangeFailure.PERMISSION_DENIED.name
            )
        ) return response
        val evidence = PackageProtection.query(packageName, disable = false, started) ?: return response
        // A rollback that did happen is reported as one, evidence or not.
        if (failure != PackageChangeFailure.RESET_ONLY.name) result.put("failure", PackageChangeFailure.VENDOR_BLOCKED.name)
        return result.put("output", evidence).toString()
    }

    /**
     * Removes a preinstalled app from the whole phone through the framework's installer, which is the
     * only way to take a system app away for every user; [resetUpdates] first puts every user back on
     * the factory version, which clears their data. Phones whose interfaces differ fall back to the
     * shell's own command for this user, and only when nothing dangerous was asked for.
     */
    private fun changeWholePackage(pkg: String, user: Int, keepData: Boolean, resetUpdates: Boolean): String {
        fun installed() = runCatching { readPackageDump(pkg, user)?.userStates?.get(pkg)?.installed }.getOrNull()
        val token = Binder.clearCallingIdentity()
        try {
            val installer = try {
                SystemInstaller(pkg, user)
            } catch (error: Exception) {
                if (resetUpdates) return manageResult(false, error.toString(), PackageChangeFailure.UNVERIFIED)
                // The framework's installer is not reachable on this phone: the shell's pm carries the change
                // out for this user alone. The answer names that, so it is never reported as the whole phone.
                return JSONObject(
                    changePackageAbsence(
                        listOf("pm", "uninstall") + (if (keepData) listOf("-k") else emptyList()) + listOf("--user", "$user", pkg),
                        user, pkg, checkRunning = true
                    )
                ).put("scope", SCOPE_USER).toString()
            }
            val removal = try {
                removeSystemApp(keepData, resetUpdates, installer::target, ::installed, installer::uninstall)
            } catch (error: Exception) {
                RemovalResult(PackageChangeFailure.UNVERIFIED, error.toString())
            }
            if (removal.failure != null) ProbeMain.log("Whole-package removal of $pkg: ${removal.failure} ${removal.detail}")
            return manageResult(
                removal.failure == null, removal.detail, removal.failure,
                running = if (removal.failure == null) packageProcessRunning(pkg, user) else null, path = "installer"
            )
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun manageResult(
        ok: Boolean, output: String, failure: PackageChangeFailure? = null, running: Boolean? = null,
        path: String? = null, vendor: String? = null
    ) =
        JSONObject().put("ok", ok).put("output", output.take(MAX_OUTPUT)).apply {
            if (!ok) (failure ?: PackageChangeFailure.fromCommandOutput(output))?.let { put("failure", it.name) }
            if (running != null) put("running", running)
            if (path != null) put("path", path)
            // The vendor's own sentence, when it wrote one; absent means "no evidence", not "not protected".
            if (vendor != null) put("vendor", vendor.take(MAX_VENDOR))
        }.toString()

    private fun changeEnabled(command: List<String>, user: Int, pkg: String, target: Int): String {
        val token = Binder.clearCallingIdentity()
        val started = System.currentTimeMillis()
        val result = try {
            changeEnabledSetting(target, { readEnabled(pkg, user) }, { runEnabledCommand(command) }) {
                PackageEnabledBinder.write(pkg, user, target)
            }
        } finally {
            Binder.restoreCallingIdentity(token)
        }
        if (result.failure != null || result.path == "pm,binder") ProbeMain.log("Package enable state $target: ${result.attempts}")
        val running = if (result.failure == null && target == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER)
            packageProcessRunning(pkg, user) else null
        val vendor = result.failure?.let { PackageProtection.query(pkg, disable = true, started) }
        return manageResult(result.failure == null, result.output, result.failure, running, result.path, vendor)
    }

    private fun readEnabled(pkg: String, user: Int): Int? = PackageEnabledBinder.read(pkg, user)
        ?: runCatching { readPackageDump(pkg, user)?.userStates?.get(pkg)?.takeIf { it.installed }?.enabled }.getOrNull()

    private fun runEnabledCommand(command: List<String>): PackageCommand = try {
        val result = shell.run(command, timeoutMs = 60_000)
        val output = result.output.trim()
        val outcome = when {
            PackageChangeFailure.fromCommandOutput(output) == PackageChangeFailure.PERMISSION_DENIED -> PackageCommandOutcome.DENIED
            result.truncated -> PackageCommandOutcome.UNKNOWN
            else -> PackageCommandOutcome.FINISHED
        }
        PackageCommand(outcome, output)
    } catch (error: Shell.StartFailed) {
        PackageCommand(PackageCommandOutcome.UNAVAILABLE, error.toString())
    } catch (error: Exception) {
        PackageCommand(PackageCommandOutcome.UNKNOWN, error.toString())
    }

    /** Runs a package command through [shell]; pm prints "Success" or the new state, and a failure exits non-zero or names it. */
    private fun runPm(command: List<String>): PmRun = runPackageCommand(shell, command)

    /** Verify the active package entry for the same user before reporting the requested state. */
    private fun changePackageState(
        command: List<String>, user: Int, pkg: String, checkRunning: Boolean = false,
        matches: (PackageDump.UserState) -> Boolean
    ): String {
        val run = runPm(command)
        val output = run.output
        if (!run.ok && !run.ambiguous) return manageResult(false, output)
        val state = runCatching { readPackageDump(pkg, user)?.userStates?.get(pkg) }.getOrNull()
        val checked = settlePackageState(run) { state?.let(matches) }
        if (!checked.ok) return manageResult(false, output, failure = checked.failure)
        val running = if (checkRunning) packageProcessRunning(pkg, user) else null
        return manageResult(true, output, running = running)
    }

    /**
     * Verify the app is gone for this user. An uninstalled app's own entry reads the same as a dump
     * that failed, so the user's installed list is asked instead: a copy kept for a work profile or a
     * second-space user is not listed there and is not a failure.
     */
    private fun changePackageAbsence(
        command: List<String>, user: Int, pkg: String, checkRunning: Boolean = false
    ): String {
        val started = System.currentTimeMillis()
        val run = runPm(command)
        val output = run.output
        if (!run.ok && !run.ambiguous) {
            return manageResult(false, output, vendor = PackageProtection.query(pkg, disable = false, started))
        }
        val listed = packageList("--user", "$user")
        val checked = settlePackageAbsence(run, listed, pkg)
        if (!checked.ok) {
            val vendor = if (absenceFailure(listed, pkg) != null) PackageProtection.query(pkg, disable = false, started) else null
            return manageResult(false, output, failure = checked.failure, vendor = vendor)
        }
        val running = if (checkRunning) packageProcessRunning(pkg, user) else null
        return manageResult(true, output, running = running)
    }

    override fun packageApks(packageName: String, uid: Int): String {
        enforceOwner()
        require(PACKAGE_NAME.matches(packageName)) { "not a package name" }
        val user = Binder.getCallingUid() / PER_USER_RANGE
        return packageApks.describe(packageName, uid, user)
    }

    override fun openPackageApk(packageName: String, uid: Int, index: Int, token: String): ParcelFileDescriptor {
        enforceOwner()
        require(PACKAGE_NAME.matches(packageName)) { "not a package name" }
        val user = Binder.getCallingUid() / PER_USER_RANGE
        return packageApks.open(packageName, uid, user, index, token)
    }

    override fun packageState(packageName: String, checkRunning: Boolean): String {        enforceOwner()
        require(PACKAGE_NAME.matches(packageName)) { "not a package name" }
        val user = Binder.getCallingUid() / PER_USER_RANGE
        val state = runCatching { readPackageDump(packageName, user)?.userStates?.get(packageName) }.getOrNull()
            ?: return "{}"
        return JSONObject().put("installed", state.installed).put("enabled", state.enabled)
            .put("suspended", state.suspended == true).apply {
                if (checkRunning) packageProcessRunning(packageName, user)?.let { put("running", it) }
            }.toString()
    }

    private fun packageProcessRunning(pkg: String, user: Int): Boolean? = runCatching {
        val result = shell.run(listOf("dumpsys", "activity", "processes", pkg), timeoutMs = 5_000)
        if (result.exitCode == 0) PackageDump.processRunning(result.output, user) else null
    }.getOrNull()

    override fun locationProviders(): String {
        enforceOwner()
        val result = shell.run(listOf("dumpsys", "location"), timeoutMs = 30_000)
        // A failed or cut-off dump is not "no provider bound": the app would keep the empty answer in
        // place of what it had. It is reported, and the app keeps what it has.
        check(result.exitCode == 0 && !result.truncated) { "location dump unavailable" }
        // Android 11 names a provider's package without its uid.
        return LocationProviders.parse(result.output) { pkg ->
            runCatching { context.packageManager.getPackageUid(pkg, 0) }.getOrNull()
        }.toString()
    }

    override fun listPackages(): String {
        enforceOwner()
        val user = Binder.getCallingUid() / PER_USER_RANGE
        // "package:<name> uid:<uid>" per line; -u adds packages removed for the user but kept on the phone.
        // "package:<name> installer=<pkg> uid:<uid>" per line; -i adds the installer, -u packages removed
        // for the user but kept on the phone.
        val installers = HashMap<String, String>()
        fun list(vararg flags: String): Map<String, Int>? =
            packageList("-U", "--user", "$user", *flags)
                ?.lineSequence()?.mapNotNull { line ->
                    val name = line.substringAfter("package:", "").substringBefore(' ').trim()
                    val uid = line.substringAfter("uid:", "").trim().substringBefore(',').substringBefore(' ').toIntOrNull() ?: -1
                    if ("installer=" in line) {
                        val installer = line.substringAfter("installer=").substringBefore(' ').trim()
                        if (installer.isNotEmpty() && installer != "null") synchronized(installers) { installers[name] = installer }
                    }
                    name.takeIf(PackageInventory::acceptsName)?.let { it to uid }
                }?.toMap()
        // Each list is its own shell command; run side by side they take as long as the slowest one.
        // The packages with an icon in the launcher, which some phones hide from the app itself.
        val launcherFuture = java.util.concurrent.CompletableFuture.supplyAsync {
            runCatching {
                shell.run(listOf("cmd", "package", "query-activities", "--components", "--user", "$user",
                    "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER"), timeoutMs = 30_000).output
                    .lineSequence().map { it.substringBefore('/').trim() }.filter { PACKAGE_NAME.matches(it) }.toSet()
            }.getOrNull()
        }
        // When each package was first installed: the phone maker's preloads in the data partition carry
        // the time of the first boot, as the system itself does; anything the user added comes later.
        val dumpFuture = java.util.concurrent.CompletableFuture.supplyAsync {
            runCatching { readPackageDump("packages", user) }
                .onFailure { ProbeMain.log("package inventory dump failed: ${it.javaClass.simpleName}") }.getOrNull()
        }
        val modulesFuture = java.util.concurrent.CompletableFuture.supplyAsync {
            packageList("--apex-only", "-f", "--show-versioncode")?.let(PackageInventory::modules)
        }
        val lists = listOf(arrayOf("-u", "-i"), emptyArray(), arrayOf("-s", "-u"))
            .map { flags -> java.util.concurrent.CompletableFuture.supplyAsync { list(*flags) } }
            .map { it.join() }
        val launcher = launcherFuture.join()
        val dump = dumpFuture.join()
        val packages = PackageInventory.packages(user, dump, lists[0].orEmpty(), lists[1], lists[2], installers, launcher)
        val complete = dump != null && "android" in dump.userStates &&
            lists[1].orEmpty().keys.all { it in dump.userStates }
        return JSONObject().put("packages", packages).put("packagesComplete", complete)
            .put("modules", modulesFuture.join())
            // The layout of this list, so a cache written before it is replaced rather than merged.
            .put("format", PackageInventory.FORMAT).toString()
    }

    private fun packageList(vararg flags: String): String? = runCatching {
        shell.run(listOf("pm", "list", "packages") + flags, timeoutMs = 30_000)
            .takeIf { it.exitCode == 0 && !it.truncated }?.output
    }.getOrNull()

    private fun readPackageDump(target: String, user: Int): PackageDump? {
        val result = shell.run(listOf("dumpsys", "package", target), timeoutMs = 30_000)
        return if (result.exitCode == 0 && !result.truncated) PackageDump.parse(result.output, user) else null
    }

    /**
     * Installs the APKs the app backed up in its external files. The system server cannot open files
     * on shared storage, so they are streamed to an install session through the shell instead. The
     * bytes are hashed as they are sent, so the session receives exactly the bytes that were
     * verified even if the files change in between.
     */
    private fun reinstall(user: Int, pkg: String, trustedIdentity: String): Pair<Boolean, String> {
        if (!PACKAGE_NAME.matches(pkg)) return false to "not a package name"
        val backupRoot = File("/storage/emulated/$user/Android/data/$packageName/files/backups")
        val dir = File(backupRoot, pkg)
        val rootCanonical = runCatching { backupRoot.canonicalFile }.getOrNull() ?: return false to "backup directory unavailable"
        val dirCanonical = runCatching { dir.canonicalFile }.getOrNull() ?: return false to "backup directory unavailable"
        if (dirCanonical.parentFile != rootCanonical || !dirCanonical.isDirectory) return false to "invalid backup directory"

        val verified = BackupIntegrity.verify(dirCanonical, pkg, trustedIdentity, ::archivedIdentity)
            ?: return false to "${BACKUP_UNVERIFIED_PREFIX}this backup's identity is missing or does not match its bytes"

        val created = runCatching { shell.run(listOf("pm", "install-create", "-r", "--user", "$user")) }.getOrNull()
            ?: return false to "could not create install session"
        val session = Regex("\\[(\\d+)]").find(created.output)?.groupValues?.get(1)
        if (created.exitCode != 0 || created.truncated || !created.output.contains("Success", ignoreCase = true) || session == null) {
            session?.let { ignoringFailure { shell.run(listOf("pm", "install-abandon", it)) } }
            return false to created.output.take(MAX_OUTPUT)
        }

        fun abandon() { ignoringFailure { shell.run(listOf("pm", "install-abandon", session)) } }
        for (apk in verified.apks) {
            val record = verified.records[apk.name]
            if (record == null) {
                abandon()
                return false to "${BACKUP_UNVERIFIED_PREFIX}${apk.name} is not in the backup manifest"
            }
            // Hash the stream as it is sent, so the checked bytes and the installed bytes are the same.
            val digest = MessageDigest.getInstance("SHA-256")
            val written = runCatching {
                shell.run(
                    listOf("pm", "install-write", "-S", "${record.size}", session, apk.name, "-"),
                    timeoutMs = writeTimeout(record.size),
                    stdinStream = FileInputStream(apk),
                    digest = digest
                )
            }.getOrNull()
            if (written == null || written.exitCode != 0 || written.truncated ||
                !written.output.contains("Success", ignoreCase = true)) {
                abandon()
                return false to "${apk.name}: ${written?.output?.take(MAX_OUTPUT) ?: "write failed"}"
            }
            if (!written.inputDelivered || BackupIntegrity.hex(digest.digest()) != record.sha256) {
                abandon()
                return false to "${BACKUP_UNVERIFIED_PREFIX}${apk.name} changed while it was being restored"
            }
        }

        val committed = runCatching { shell.run(listOf("pm", "install-commit", session), timeoutMs = 120_000) }.getOrNull()

        // Read the installed app back and make sure it is the app the backup was taken from. The
        // monitor runs in the app's own Android user, so a restore into another user is reported as
        // unconfirmed rather than as a success.
        val installed = runCatching { context.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES) }.getOrNull()
        val identityMatches = installed?.let {
            val signers = BackupIntegrity.certificateFingerprints(
                it.signingInfo?.apkContentsSigners?.map { signer -> signer.toByteArray() }.orEmpty()
            )
            it.longVersionCode == verified.versionCode && signers.toSet() == verified.signerSha256
        }
        val listed = if (installed == null) {
            runCatching { readPackageDump("packages", user)?.userStates?.get(pkg)?.installed }.getOrNull()
        } else null
        return when (commitVerdict(
            exitCode = committed?.exitCode, output = committed?.output.orEmpty(), truncated = committed?.truncated == true,
            installed = installed != null, listed = listed, identityMatches = identityMatches
        )) {
            CommitVerdict.DONE -> true to committed!!.output.take(MAX_OUTPUT)
            CommitVerdict.NOT_APPLIED -> false to if (installed != null) {
                "${NOT_APPLIED_PREFIX}the installed package does not match the backup identity"
            } else {
                "${NOT_APPLIED_PREFIX}install commit failed: ${committed?.output.orEmpty()}".take(MAX_OUTPUT)
            }
            CommitVerdict.UNVERIFIED -> false to when {
                committed == null -> "${UNVERIFIED_PREFIX}install commit result unavailable; package state was not confirmed"
                installed != null -> "${UNVERIFIED_PREFIX}package is installed with the backed-up identity, but the install result was not confirmed: ${committed.output}".take(MAX_OUTPUT)
                listed == true -> "${UNVERIFIED_PREFIX}package is installed, but its identity could not be read back"
                else -> "${UNVERIFIED_PREFIX}install commit result unavailable; package state was not confirmed"
            }
        }
    }

    /** Identity of an APK file, read from its own manifest and signing block. */
    private fun archivedIdentity(apk: File): BackupIntegrity.ApkIdentity? =
        context.packageManager.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)?.let { archived ->
            val signers = BackupIntegrity.certificateFingerprints(
                archived.signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
            )
            if (signers.isEmpty()) null else BackupIntegrity.ApkIdentity(archived.packageName, archived.longVersionCode, signers)
        }

    /** A 1 GB APK at a conservative 2 MB/s still finishes inside the deadline. */
    private fun writeTimeout(bytes: Long): Long = (120_000L + bytes / 2048L).coerceAtMost(600_000L)

    private fun enforceOwner() {
        if (Binder.getCallingUid() != ownerUid) throw SecurityException("caller is not the owning app")
    }

    private companion object {
        const val MAX_EVENTS_PER_READ = 500
        const val MAX_HISTORY_PER_READ = 2_000
        const val MAX_HISTORY_SLOTS = 8
        /**
         * A page stops short of half the binder transaction's limit, counted in characters: a string
         * takes up to two bytes for each of them there, so this many stay within 512 KB.
         */
        const val MAX_PAGE_CHARS = 256 * 1024
        const val FIRST_MAKER_OP = 1_000
        const val PER_USER_RANGE = 100_000
        const val MAX_OUTPUT = 2_000
        /** The AppOps dump on a busy phone can pass the default shell cap; this read is worth more room. */
        const val APP_OPS_DUMP_CHARS = 16_000_000
        /** One system log line; the vendor's refusal is a single short sentence. */
        const val MAX_VENDOR = 200
        const val DIAGNOSTIC_LOG_BYTES = 48 * 1024L
        const val UNVERIFIED_PREFIX = "UNVERIFIED: "
        /** Failure kinds the app turns into its own statuses; stripped before the text reaches the UI. */
        const val BACKUP_UNVERIFIED_PREFIX = "BACKUP_UNVERIFIED: "
        const val NOT_APPLIED_PREFIX = "NOT_APPLIED: "
        /** Well past the app's own wait for a stop (30 s) between finishRecording and shutdown. */
        const val STOPPED_EXIT_MS = 60_000L
        /** Takes a preinstalled app off the whole phone, which "remove" never does. */
        const val REMOVE_SYSTEM = "removeSystem"
        /** The change reached one user where the whole phone was asked for; the app records it as such. */
        const val SCOPE_USER = "user"
        val PACKAGE_NAME = ProbeProtocol.PACKAGE_NAME
    }
}

internal enum class PmVerdict { CLEAN, DENIED, FAILED, AMBIGUOUS }

internal enum class CommitVerdict { DONE, NOT_APPLIED, UNVERIFIED }

/**
 * What the answer to `pm install-commit` means for a restored backup, once the package was looked
 * up. [installed] is whether the app can read the package back; [listed] is what the user's package
 * dump says (asked only when the package could not be read back, so null otherwise); [identityMatches]
 * says whether the read-back package is the backup's app, null when it could not be read.
 *
 * A package that is installed with another identity did not come from this commit: [CommitVerdict.NOT_APPLIED].
 * A package that is installed with the backed-up identity is [CommitVerdict.DONE] only when the commit
 * reported Success and its answer was not cut short, otherwise unconfirmed. A package that is not
 * installed is only [CommitVerdict.NOT_APPLIED] when the command explicitly failed (non-zero exit, a
 * refusal the phone named, or a Failure line) — a commit that timed out or said nothing useful might
 * still have been rolled back or still be settling, so it is [CommitVerdict.UNVERIFIED].
 */
internal fun commitVerdict(
    exitCode: Int?, output: String, truncated: Boolean = false,
    installed: Boolean, listed: Boolean?, identityMatches: Boolean?
): CommitVerdict {
    if (installed) {
        if (identityMatches == false) return CommitVerdict.NOT_APPLIED
        if (exitCode == null) return CommitVerdict.UNVERIFIED
        val reported = exitCode == 0 && !truncated && output.contains("Success", ignoreCase = true)
        return if (reported) CommitVerdict.DONE else CommitVerdict.UNVERIFIED
    }
    if (listed == true) return CommitVerdict.UNVERIFIED
    if (exitCode == null) return CommitVerdict.UNVERIFIED
    val failed = exitCode != 0 || PackageChangeFailure.fromCommandOutput(output.trim()) != null ||
        output.contains("Failure", ignoreCase = true)
    return if (failed) CommitVerdict.NOT_APPLIED else CommitVerdict.UNVERIFIED
}

/**
 * The app token the monitor is attached to. The app may have dropped a greeting that arrived after
 * its own wait (and the attachment with it) while this side still holds the token; an app start
 * asking for another offer therefore drops the attachment first, so the offer is sent again instead
 * of being taken for unnecessary. Kept apart from [ProbeService] so the state rules are tested on a
 * plain JVM, where the binder stub cannot be built.
 */
internal class Attachment {
    @Volatile private var token: IBinder? = null

    val isAttached: Boolean get() = token != null

    @Synchronized fun adopt(token: IBinder) {
        this.token = token
    }

    /** Clears the attachment when it is still [token] (the app process died): true when it was. */
    @Synchronized fun clearIf(token: IBinder): Boolean {
        if (this.token !== token) return false
        this.token = null
        return true
    }

    @Synchronized fun drop() {
        token = null
    }
}

/**
 * Reads a package command's exit code ([exitCode] is null when it never answered: timeout, no process)
 * and output. A clear refusal or a non-zero exit is a failure; a command that never answered, or exited 0
 * with failure-looking text, is [PmVerdict.AMBIGUOUS] and has to be settled by reading the state back.
 */
internal fun classifyPm(exitCode: Int?, output: String): PmVerdict = when {
    PackageChangeFailure.fromCommandOutput(output.trim()) != null -> PmVerdict.DENIED
    exitCode == null -> PmVerdict.AMBIGUOUS
    exitCode != 0 -> PmVerdict.FAILED
    listOf("Failure", "Error", "Exception").any { output.contains(it) } -> PmVerdict.AMBIGUOUS
    else -> PmVerdict.CLEAN
}

/**
 * What a user's installed list says after an uninstall reported success: nothing when it no longer
 * names the app, [PackageChangeFailure.NOT_APPLIED] when it still does, and
 * [PackageChangeFailure.UNVERIFIED] when the list could not be read at all.
 */
internal fun absenceFailure(listed: String?, pkg: String): PackageChangeFailure? = when {
    listed == null -> PackageChangeFailure.UNVERIFIED
    AppAccess.packageLines(listed).contains(pkg) -> PackageChangeFailure.NOT_APPLIED
    else -> null
}
