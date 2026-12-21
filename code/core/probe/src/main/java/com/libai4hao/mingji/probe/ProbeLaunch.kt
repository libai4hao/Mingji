// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

/**
 * Shell commands that start and stop the monitor. The monitor runs from the installed APK as
 * the shell user and is detached from the ADB session, so it keeps running after ADB closes.
 */
object ProbeLaunch {
    private const val LOG_ROTATE_BYTES = 262_144
    private const val RESTART_DELAY_SECONDS = 5
    private const val SECOND_RESTART_DELAY_SECONDS = 30
    private const val MAX_RESTART_DELAY_SECONDS = 300
    /** A monitor that ran at least this long counts as settled; its next exit starts the backoff over. */
    private const val SETTLED_SECONDS = 60
    /** The ADB shell's SELinux context. */
    private const val SHELL_CONTEXT = "u:r:shell:s0"

    /**
     * A small supervisor restarts the monitor after a crash. Exit code 0 means an intentional stop,
     * a duplicate, or a changed APK, and ends the supervisor. It also ends when the APK is gone or
     * developer options are turned off, so the user's switch always wins. Rapid exits back off
     * (5 s, then 30 s, then 300 s) so a crash caused by a maker's changed output does not turn into
     * a hot restart loop; a monitor that ran for a minute resets the backoff.
     */
    fun startCommand(
        apkPath: String,
        packageName: String,
        config: String,
        stopWhenDeveloperOff: Boolean = true
    ): String {
        require(ProbeProtocol.isPackageName(packageName)) { "invalid package" }
        val dir = ProbeProtocol.dataDirectory(packageName)
        val log = "$dir/probe.log"
        // Started through a root manager, the shell keeps the manager's SELinux context, which the system
        // may refuse what it allows the ADB shell. The monitor takes the ADB shell's context, as over ADB,
        // and opens its output again: what it was handed belongs to the old context. Where the policy
        // refuses the change it runs as before, and its log says so.
        val shellContext = "case \"\$(cat /proc/self/attr/current 2>/dev/null)\" in $SHELL_CONTEXT*) ;; " +
            "*) echo -n $SHELL_CONTEXT 2>/dev/null >/proc/self/attr/current || " +
            "echo \"\$(date +%s) supervisor: kept context \$(cat /proc/self/attr/current)\" ;; esac; " +
            "exec </dev/null >>$log 2>&1; "
        val developerGuard = if (stopWhenDeveloperOff) {
            "[ \"\$(settings get global development_settings_enabled 2>/dev/null)\" != 0 ] || break; "
        } else ""
        val supervisor = shellContext + "fails=0; while :; do " +
            "t0=\$(date +%s); " +
            "app_process /system/bin --nice-name=${ProbeProtocol.PROCESS_NAME} ${ProbeProtocol.MAIN_CLASS} " +
            "$packageName ${ProbeProtocol.VERSION} \"\$CLASSPATH\"; " +
            "rc=\$?; t1=\$(date +%s); elapsed=\$((t1 - t0)); " +
            "echo \"\$t1 supervisor: monitor exited rc=\$rc after \${elapsed}s\"; " +
            "[ \$rc -eq 0 ] && break; " +
            "if [ \$elapsed -ge $SETTLED_SECONDS ]; then fails=0; else fails=\$((fails + 1)); fi; " +
            "if [ \$fails -le 1 ]; then delay=$RESTART_DELAY_SECONDS; " +
            "elif [ \$fails -eq 2 ]; then delay=$SECOND_RESTART_DELAY_SECONDS; " +
            "else delay=$MAX_RESTART_DELAY_SECONDS; fi; " +
            "echo \"\$(date +%s) supervisor: restart in \${delay}s (fast exit \$fails)\"; " +
            "sleep \$delay; " +
            "[ -f \"\$CLASSPATH\" ] || break; " +
            developerGuard +
            "done"
        return buildString {
            append("export CLASSPATH=${quote(apkPath)}; ")
            append("umask 077; mkdir -p $dir && chmod 700 $dir || exit 1; ")
            // The probe restores this before starting any watchers, including on a supervisor restart.
            append("config_tmp=\$(mktemp $dir/.launch-config.XXXXXX) || exit 1; ")
            append("printf '%s' ${quote(config)} > \"\$config_tmp\" && mv -f \"\$config_tmp\" $dir/config.json || exit 1; ")
            append("[ -f $log ] && [ \"\$(wc -c <$log 2>/dev/null || echo 0)\" -gt $LOG_ROTATE_BYTES ] && mv -f $log $log.1; ")
            // setsid detaches from the one-shot ADB shell so closing ADB does not hang it up.
            append("(setsid sh -c ${quote(supervisor)} </dev/null >>$log 2>&1 &); ")
            // Return only once the monitor exists. If the shell returned at once, the ADB session
            // would close and could take the background job down before it detached (Android 16).
            append("i=0; until pidof ${ProbeProtocol.PROCESS_NAME} >/dev/null 2>&1; do ")
            append("[ \$i -lt 50 ] || { tail -n 20 $log 2>/dev/null; exit 2; }; sleep 0.1; i=\$((i+1)); done; exit 0")
        }
    }

    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
