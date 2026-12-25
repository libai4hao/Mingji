// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import com.libai4hao.mingji.util.ignoringFailure
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption
import kotlin.system.exitProcess

/**
 * app_process entry point of the shell-identity monitor.
 *
 * Arguments: package name, protocol version, APK path. Exit code 0 tells the supervisor to stop
 * (intentional stop, duplicate instance, changed APK); any other exit lets it restart.
 */
object ProbeMain {
    /** One package lookup; short, so an updated app's new monitor does not wait long for the old one to go. */
    private const val PACKAGE_CHECK_INTERVAL_MS = 5_000L
    /** How long a new monitor waits for the previous one to release the lock, e.g. right after an update. */
    private const val LOCK_WAIT_MS = 10_000L
    /** How often the monitor notes that it is alive, so the app can tell covered time from gaps. */
    private const val HEARTBEAT_MS = 5 * 60_000L
    /**
     * How often the wall clock is looked at for the heartbeat. A delayed runnable runs on uptimeMillis,
     * which does not advance while the device sleeps, so the heartbeat is due by the wall clock and
     * checked from a short tick, rather than delayed for the whole sleep.
     */
    private const val HEARTBEAT_TICK_MS = 60_000L
    /** Deep sleep between two heartbeats from which the later one says the gap was sleep, not a stop. */
    private const val SLEPT_MS = 60_000L
    /** Left by a second start that found this monitor running, asking it to offer itself again. */
    private const val REOFFER_FILE = "reoffer"
    @Volatile private var spool: EventSpool? = null
    private val offerDelaysMs = longArrayOf(0, 700, 2_000, 5_000, 10_000)
    /**
     * After the first offers, how often an unanswered monitor offers itself again: an app that was
     * killed or frozen through the first ones still finds it when it comes back, without a new start.
     */
    private const val OFFER_REPEAT_MS = 30_000L
    /** The app's states in which it is in use, so an offer it missed is sent again at once. */
    private val appInUse = setOf("top", "fgsvc", "fg")
    /** Kept referenced: a collected observer stops watching. */
    @Volatile private var reofferWatch: android.os.FileObserver? = null

    @Volatile private var lock: FileLock? = null
    /** Child processes are not ended by exitProcess; they are destroyed explicitly. */
    private val children = java.util.Collections.synchronizedSet(HashSet<java.lang.Process>())

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            if (Process.myUid() != ProbeProtocol.SHELL_UID) exit(0, "refusing to run as uid ${Process.myUid()}")
            if (args.size != 3 || args[1].toIntOrNull() != ProbeProtocol.VERSION) exit(0, "unexpected arguments")
            val packageName = args[0]
            // Before this name is turned into the directory the monitor writes into, or used to look the
            // package up: only a real package name gets past here.
            if (!ProbeProtocol.isPackageName(packageName)) exit(0, "argument is not a package name")
            val apkPath = args[2]
            if (!acquireLock(packageName)) exit(0, "another monitor is already running; asked it to offer again")
            // A signal ends app_process without cleanup and orphans its watcher; the supervisor's
            // restart (or the next start) removes it. Only this monitor's own command line matches.
            removeOrphanedWatchers()
            // The framework asks for Looper.getMainLooper() (the handler below, and calls into it), so a
            // plain prepare() would leave it null. The method is deprecated for apps, not for app_process.
            @Suppress("DEPRECATION")
            Looper.prepareMainLooper()
            val context = ShellContext.create()
            val identity = PackageIdentity.capture(context, packageName)
            if (identity.sourcePath != apkPath) exit(0, "APK no longer matches the installed package")
            val handler = Handler(Looper.getMainLooper())
            val dataDirectory = File(ProbeProtocol.dataDirectory(packageName))
            val spool = EventSpool(dataDirectory).also { this.spool = it }
            // The configuration on disk carries the app's public key: take it before anything is
            // recorded, so the start note is sealed as soon as the app has ever configured a key.
            runCatching {
                val configFile = File(dataDirectory, "config.json")
                if (configFile.exists()) {
                    JSONObject(configFile.readText()).optString("spoolKey").takeIf { it.isNotEmpty() }?.let(spool::setEncryptionKey)
                }
            }.onFailure { log("spool key not restored: ${it.javaClass.simpleName}") }
            recordState("start", "launch")
            val states = UidStates(context).also { it.start() }
            val accessWatcher = AccessWatcher(context, spool, states)
            val connectionWatcher = ConnectionWatcher(spool, states).also { it.start() }
            val tracer = PerfettoTracer(packageName, spool, states, connectionWatcher,
                register = { children += it }, unregister = { children -= it })
            tracer.start()
            lateinit var service: ProbeService
            val offer = BinderOffer(context, packageName, identity, handler) { service }
            val ready = java.util.concurrent.atomic.AtomicBoolean(false)
            val eventLog = EventLogWatcher(spool, packageName, register = { children += it }, unregister = { children -= it }) {
                handler.post {
                    if (ready.get() && service.isRecording && !service.isAttached) offer.offerUntilAttached()
                }
            }
            service = ProbeService(context, packageName, identity.uid, dataDirectory, spool,
                listOf(accessWatcher, tracer, connectionWatcher, eventLog)) {
                offer.offerUntilAttached()
            }
            service.restoreConfiguration()
            ready.set(true)
            eventLog.start()
            // The app coming into use is when it needs the monitor; offer then rather than wait for a round.
            states.onChange = { uid, state ->
                if (uid == identity.uid && state in appInUse) handler.post { if (service.isRecording && !service.isAttached) offer.offerUntilAttached() }
            }
            watchReoffer(dataDirectory, handler) {
                // A start while this one has stopped recording is for a new monitor: leave it the lock.
                if (!service.isRecording) exit(0, "stopped; a new start takes over")
                // The app only starts a monitor when it has none adopted, so its asking means this
                // side's attachment is stale (the greeting may have arrived after the app gave up
                // waiting): drop it and offer again even if a greeting was sent. An offer skipped
                // here would leave both sides waiting on each other until the app process ends.
                log("asked to offer again; offering anew")
                service.dropAttachment()
                offer.offerUntilAttached()
            }
            offer.offerUntilAttached()
            // The heartbeat is due by the wall clock, not by a delay: uptimeMillis does not advance
            // while the device sleeps, so a delayed one would be hours late after a night of sleep and
            // the app would take the gap for an interruption. A short tick checks the wall clock, and
            // the note says how long the device slept since the previous heartbeat, so sleep is told
            // apart from a monitor that was gone.
            var lastAlive = System.currentTimeMillis()
            var asleepAtLastAlive = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()
            handler.postDelayed(object : Runnable {
                override fun run() {
                    if (!service.isRecording) return
                    val now = System.currentTimeMillis()
                    val asleepNow = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()
                    if (now - lastAlive >= HEARTBEAT_MS) {
                        val slept = asleepNow - asleepAtLastAlive
                        recordState("alive", if (slept >= SLEPT_MS) ProbeProtocol.ALIVE_AFTER_SLEEP else null)
                        lastAlive = now
                        asleepAtLastAlive = asleepNow
                    }
                    handler.postDelayed(this, HEARTBEAT_TICK_MS)
                }
            }, HEARTBEAT_TICK_MS)
            handler.postDelayed(object : Runnable {
                override fun run() {
                    if (identity.state(context) != PackageIdentity.State.CURRENT) {
                        recordState("stop", "apk_changed")
                        // Planned handover: the reader is stopped here, not lost, so no process-start
                        // gap is noted for the seconds until the new monitor's reader starts.
                        eventLog.dismiss()
                        exit(0, "APK changed or removed")
                    }
                    // A collector that can no longer record what the configuration asks leaves this monitor
                    // recording part of its sources nowhere, and nothing here brings it back: the
                    // supervisor starts one that can.
                    if (service.isRecording && service.needsRestart()) {
                        exit(1, "collector can no longer record")
                    }
                    handler.postDelayed(this, PACKAGE_CHECK_INTERVAL_MS)
                }
            }, PACKAGE_CHECK_INTERVAL_MS)
            log("monitor started pid=${Process.myPid()} context=${selinuxContext()}")
            Looper.loop()
        } catch (error: Throwable) {
            log("monitor failed: ${error.javaClass.simpleName}: ${error.message}")
            error.printStackTrace()
            exit(1, "crash")
        }
    }

    /**
     * A second start that finds this monitor running leaves [REOFFER_FILE]; answer it as soon as it
     * appears, while that start (and the app waiting on it) still waits.
     */
    private fun watchReoffer(dataDirectory: File, handler: Handler, onAsked: () -> Unit) {
        val reoffer = File(dataDirectory, REOFFER_FILE)
        fun answer() {
            if (reoffer.delete()) onAsked()
        }
        reofferWatch = object : android.os.FileObserver(dataDirectory, CREATE or MOVED_TO) {
            override fun onEvent(event: Int, path: String?) {
                if (path == REOFFER_FILE) handler.post(::answer)
            }
        }.also { it.startWatching() }
        // One left before this monitor started watching.
        handler.post(::answer)
    }

    /** start, alive or stop; the app derives monitored time and interruptions from these. */
    internal fun recordState(state: String, reason: String?) {
        ignoringFailure {
            spool?.append(org.json.JSONObject().put("kind", "monitor").put("state", state).put("reason", reason)
                .put("t", System.currentTimeMillis()))
        }
    }

    internal fun exit(code: Int, reason: String): Nothing {
        log("monitor exit code=$code reason=$reason")
        destroyChildren()
        ignoringFailure { lock?.release() }
        exitProcess(code)
    }

    private fun destroyChildren() {
        synchronized(children) { children.forEach { ignoringFailure { it.destroy() } } }
    }

    private fun removeOrphanedWatchers() {
        File("/proc").listFiles { f -> f.name.all(Char::isDigit) }.orEmpty().forEach { dir ->
            ignoringFailure {
                val args = File(dir, "cmdline").readText().split('\u0000').filter { it.isNotEmpty() }
                val parent = File(dir, "stat").readText().substringAfterLast(')').trim().split(' ')[1]
                if (parent == "1" && args == EventLogWatcher.COMMAND) Process.killProcess(dir.name.toInt())
            }
        }
    }

    /** This process's SELinux context; the shell's is u:r:shell:s0, a root manager's is its own. */
    internal fun selinuxContext(): String =
        runCatching { File("/proc/self/attr/current").readText().trim('\u0000', ' ', '\n') }.getOrDefault("unknown")

    internal fun log(message: String) {
        println("${System.currentTimeMillis() / 1000} $message")
    }

    private fun acquireLock(packageName: String): Boolean {
        val file = File(ProbeProtocol.dataDirectory(packageName), "probe.lock")
        file.parentFile?.mkdirs()
        val channel = FileChannel.open(file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        val deadline = System.currentTimeMillis() + LOCK_WAIT_MS
        var asked = false
        while (true) {
            lock = runCatching { channel.tryLock() }.getOrNull()
            if (lock != null || System.currentTimeMillis() >= deadline) break
            if (!asked) {
                // The app started a monitor because it has none, so the running one has lost touch with
                // it (its offers went unanswered). Ask that one to offer itself again at once; one that
                // is going (after an update) leaves the lock to this one instead.
                ignoringFailure { File(file.parentFile, REOFFER_FILE).createNewFile() }
                asked = true
            }
            Thread.sleep(250)
        }
        if (lock == null) channel.close()
        return lock != null
    }

    /**
     * Delivers the monitor binder only to the app's dynamically registered receiver, so an offer
     * never starts the app process.
     */
    private class BinderOffer(
        private val context: Context,
        private val packageName: String,
        private val identity: PackageIdentity,
        private val handler: Handler,
        private val service: () -> ProbeService
    ) {
        private var round = 0

        /** Offers at once, a few times more over the next seconds, then every [OFFER_REPEAT_MS] until attached. */
        fun offerUntilAttached() {
            val current = ++round
            offerDelaysMs.forEach { delay ->
                handler.postDelayed({ if (current == round && !service().isAttached) send() }, delay)
            }
            handler.postDelayed(object : Runnable {
                override fun run() {
                    if (current != round || service().isAttached) return
                    send()
                    handler.postDelayed(this, OFFER_REPEAT_MS)
                }
            }, offerDelaysMs.last() + OFFER_REPEAT_MS)
        }

        private fun send() {
            val intent = Intent(ProbeProtocol.ACTION_READY)
                .setPackage(packageName)
                // An app frozen in the background holds one pending offer, not one per round.
                .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_REPLACE_PENDING)
                .putExtras(Bundle().apply {
                    putBinder(ProbeProtocol.EXTRA_BINDER, service())
                    putInt(ProbeProtocol.EXTRA_UID, Process.myUid())
                    putInt(ProbeProtocol.EXTRA_PROTOCOL, ProbeProtocol.VERSION)
                    putString(ProbeProtocol.EXTRA_SOURCE, identity.sourcePath)
                    putLong(ProbeProtocol.EXTRA_UPDATED_AT, identity.updatedAt)
                })
            runCatching { context.sendBroadcast(intent) }
                .onFailure { log("binder offer failed: ${it.javaClass.simpleName}: ${it.message}") }
        }
    }
}

/** Identity of the APK this process was started from, including in-place updates. */
internal class PackageIdentity private constructor(
    val packageName: String,
    val sourcePath: String,
    val updatedAt: Long,
    val uid: Int
) {
    enum class State { CURRENT, CHANGED, UNAVAILABLE }

    fun state(context: Context): State = try {
        val installed = capture(context, packageName)
        if (installed.sourcePath == sourcePath && installed.updatedAt == updatedAt) State.CURRENT else State.CHANGED
    } catch (_: Exception) {
        State.UNAVAILABLE
    }

    companion object {
        fun capture(context: Context, packageName: String): PackageIdentity {
            val info = context.packageManager.getPackageInfo(packageName, 0)
            val app = checkNotNull(info.applicationInfo) { "package source unavailable" }
            return PackageIdentity(packageName, app.sourceDir, info.lastUpdateTime, app.uid)
        }
    }
}
