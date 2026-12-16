// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

/**
 * The vendor's own refusal, when it writes one into the system log.
 *
 * Only the two ColorOS lines below are recognised. A generic "delete failed" or a non-zero exit says
 * nothing about protection, so nothing is reported for it: the point is to show the vendor's own
 * sentence when it exists, not to guess protection from a failure that every phone can produce.
 */
internal object PackageProtection {
    /** epoch seconds, three digits of milliseconds, pid, uid, level, message. */
    private val line = Regex("""(\d+)\.(\d{3})\s+(\d+)\s+\d+\s+W\s+(.+)""")

    /** The line itself when the log holds the vendor's refusal for [pkg] inside [start]..[end]. */
    fun evidence(log: String, pid: Int, pkg: String, disable: Boolean, start: Long, end: Long): String? {
        val expected = if (disable) "OplusForbidHideOrDisableManager: Cannot disable protect app $pkg"
        else "OplusForbidUninstallAppManager: Cannot uninstall customize protect app $pkg"
        return expected.takeIf { refusal ->
            log.lineSequence().any { raw ->
                val match = line.matchEntire(raw.trim()) ?: return@any false
                val (seconds, millis, source, message) = match.destructured
                source == pid.toString() && message == refusal &&
                    (seconds.toLongOrNull() ?: return@any false) * 1000 + millis.toLong() in start..end
            }
        }
    }

    /**
     * Asks the system log for that refusal, from [start] until now. The system server's own pid is
     * required, so a line another process wrote cannot pass for the vendor's. Anything unreadable —
     * no pid, a logcat that refuses, a buffer already rolled over — reads as no evidence.
     */
    fun query(pkg: String, disable: Boolean, start: Long): String? = runCatching {
        val pid = Shell.run(listOf("pidof", "system_server"), timeoutMs = 1_000).output.trim().toIntOrNull()
            ?: return@runCatching null
        val end = System.currentTimeMillis()
        val log = Shell.run(
            listOf(
                "logcat", "-d", "-b", "system", "--pid=$pid", "-v", "epoch", "-t", "256",
                "OplusForbidHideOrDisableManager:W", "OplusForbidUninstallAppManager:W", "*:S"
            ),
            timeoutMs = 1_500
        )
        if (log.exitCode != 0) null else evidence(log.output, pid, pkg, disable, start, end)
    }.getOrNull()
}
