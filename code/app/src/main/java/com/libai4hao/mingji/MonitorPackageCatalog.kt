// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.util.ignoringFailure
import android.os.SystemClock
import android.util.AtomicFile
import com.libai4hao.mingji.data.ShellCatalog
import com.libai4hao.mingji.data.ShellPackage
import com.libai4hao.mingji.probe.IProbeService
import org.json.JSONObject
import java.io.File

/**
 * The package list as the monitor sees it: read fresh while it runs and kept in an atomic file, so
 * the Apps tab stays complete on phones that hide apps from one another after the monitor stops.
 *
 * Kept out of [MonitorController] so the controller only asks for the list and invalidates its age;
 * the file format, freshness window and atomic write live here.
 */
internal class ShellCatalogCache(
    filesDir: File,
    private val service: () -> IProbeService?,
    /** Called whenever a complete list was read from the monitor, so UID owners can be rebuilt. */
    private val onComplete: (ShellCatalog) -> Unit = {}
) {
    private val file = AtomicFile(File(filesDir, SHELL_PACKAGES_FILE))
    private val refreshLock = Any()

    /** When the monitor last listed the packages; cleared by each change, so the next list asks again. */
    @Volatile private var readAt = 0L

    fun packages(): List<ShellPackage> = read().packages

    fun read(): ShellCatalog = synchronized(refreshLock) {
        val cached = json()
        service()?.let { monitor ->
            ignoringFailure {
                val json = ShellCatalog.retainCompleteSections(JSONObject(monitor.listPackages()), cached)
                val parsed = ShellCatalog.parse(json)
                if (parsed.packages.isNotEmpty() || parsed.modules.orEmpty().isNotEmpty()) {
                    write(json)
                    if (json.optBoolean("packagesComplete")) onComplete(parsed)
                    readAt = SystemClock.elapsedRealtime()
                    return@synchronized parsed
                }
            }
        }
        cached?.let { runCatching { ShellCatalog.parse(it) }.getOrNull() } ?: ShellCatalog()
    }

    /** The list last saved to disk, never asking the monitor. */
    fun kept(): ShellCatalog =
        runCatching { json()?.let(ShellCatalog::parse) }.getOrNull() ?: ShellCatalog()

    fun keptPackages(): List<ShellPackage> = kept().packages

    fun json(): JSONObject? = synchronized(file) {
        runCatching { JSONObject(file.readFully().decodeToString()) }.getOrNull()
    }

    /**
     * Whether the Apps tab should ask the running monitor again. Its list costs a few shell commands,
     * so it is read once a minute at most, and after every change made here.
     */
    fun stale(): Boolean = service() != null &&
        (readAt == 0L || SystemClock.elapsedRealtime() - readAt > SHELL_LIST_MAX_AGE_MS)

    fun invalidateAge() {
        readAt = 0L
    }

    /** Rebuilds UID ownership from the saved list at startup without asking the monitor. */
    fun restoreIndex() = synchronized(refreshLock) {
        val cached = json()
        if (cached?.optBoolean("packagesComplete", true) == true) {
            runCatching { ShellCatalog.parse(cached) }.getOrNull()?.let(onComplete)
        }
    }

    private fun write(json: JSONObject) = synchronized(file) {
        val out = file.startWrite()
        try {
            out.write(json.toString().encodeToByteArray())
            file.finishWrite(out)
        } catch (error: Exception) {
            file.failWrite(out)
            throw error
        }
    }

    private companion object {
        const val SHELL_PACKAGES_FILE = "shell_packages.json"
        const val SHELL_LIST_MAX_AGE_MS = 60_000L
    }
}
