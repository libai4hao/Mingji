// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import android.os.IBinder

/** Contract shared by the app and the shell-identity monitor started from the same APK. */
object ProbeProtocol {
    /**
     * 37: readDiscreteHistory reports an explicit status instead of an empty page on failure.
     * 38: the app proved the monitor with challenge(nonce) before it attached or sent anything.
     * 39: the app adopts a monitor only after it greets the one-time token handed over in one-way
     * attach, and that call comes from the shell uid.
     * 40: capabilities() reports what this phone and configuration let the monitor see.
     * 41: configure may carry the app's public key ("spoolKey"); events the monitor keeps are then
     * sealed under a per-segment AES key wrapped with it, and the page carries the wrapped keys.
     * 42: trace and proc gap notes may carry "until": the stretch a break in the record covers runs
     * from "t" to "until", one note per stretch (repeats merge); a note without it is a break of
     * unknown stretch, as before.
     */
    const val VERSION = 42
    const val STOP_PARTIAL_TRACE = "partial_trace"
    /**
     * A note with this state says call tracing (and, while the profile collects them, packet
     * bytes) missed records: the tracer failed at the step in its reason ("trace read", "trace
     * start"), two sessions left a real gap between them ("trace gap"), or the kernel's ftrace ring
     * buffer dropped events ("trace lost"). Breaks whose stretch is known carry "until" besides "t"
     * — from the first moment missed to where records were kept again (or tracing stopped), one
     * note per stretch with repeats merged; "trace lost" and the write/drain/kill failures have no
     * known stretch and carry only "t". With "trace lost" the calls that were recorded stay. The
     * note says nothing about whether the monitor ran, so the coverage walk leaves it out of its
     * arithmetic and counts it apart.
     */
    const val TRACE_GAP = "trace"
    /**
     * A note with this state says watching process starts broke off (the event log reader ended)
     * and was not restarted at once: process starts in this stretch are missing. It carries "until"
     * besides "t" — from the reader ending to the next reader that stayed up (or the watch stopped)
     * — once per stretch with repeats merged. Like [TRACE_GAP] it says nothing about whether the
     * monitor ran, so the coverage walk leaves it out of its arithmetic and counts it apart.
     */
    const val PROC_GAP = "proc"
    /**
     * Written by the app when a collection profile takes effect (its reason is the profile id) and
     * when a session opens: which data the monitor collected from then on. It says nothing about
     * whether the monitor ran, so the coverage walk leaves it out of its arithmetic like [TRACE_GAP].
     */
    const val COLLECTION_CHANGED = "profile"
    /**
     * Written by the app: a JSON snapshot of what this phone and the configuration in effect let the
     * monitor see (see IProbeService.capabilities). Like [COLLECTION_CHANGED] it says nothing about
     * whether the monitor ran, so the coverage walk leaves it out of its arithmetic.
     */
    const val CAPABILITY = "capability"
    /** On an alive note: the device slept since the previous note, so the gap is not an interruption. */
    const val ALIVE_AFTER_SLEEP = "slept"
    const val SHELL_UID = 2000
    const val MAIN_CLASS = "com.libai4hao.mingji.probe.ProbeMain"
    const val PROCESS_NAME = "mingji_probe"
    const val ACTION_READY = "com.libai4hao.mingji.action.PROBE_READY"
    /** Only holders of DUMP (the shell) may deliver the monitor binder; the shell-uid greeting proves it is the monitor. */
    const val SENDER_PERMISSION = "android.permission.DUMP"
    const val EXTRA_BINDER = "probe_binder"
    const val EXTRA_UID = "probe_uid"
    const val EXTRA_PROTOCOL = "probe_protocol"
    const val EXTRA_SOURCE = "probe_source"
    const val EXTRA_UPDATED_AT = "probe_updated_at"
    /** The one call the monitor makes on the app's token right after attach. */
    const val TOKEN_HELLO = IBinder.FIRST_CALL_TRANSACTION
    /** How long the app waits for that call before it drops the offered binder. */
    const val HANDSHAKE_TIMEOUT_MS = 3_000L

    fun dataDirectory(packageName: String): String = "/data/local/tmp/$packageName"

    /**
     * A package name as the system writes one: at least two segments of letters, digits and underscores.
     * Everything the monitor writes goes under a path built from this name, so a name that is not one —
     * with a slash, a pair of dots, a space — must not get as far as building that path.
     */
    internal val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

    /**
     * The looser shape for names read out of system output, where one segment is possible: the framework
     * package is named `android`. Never use it for a name that becomes a path or a shell argument.
     */
    internal val COMPONENT_PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)*")

    /**
     * Core components management never changes: the framework itself and the packages without which
     * the phone cannot boot, unlock, call or be set up again. The app's `rules/manage.json` lists the
     * same names for its own refusal; the monitor checks this copy again so a request that reaches it
     * another way is still refused. A contract test keeps the two lists equal.
     */
    val NEVER_CHANGE_PACKAGES: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.shell",
        "com.android.keychain",
        "com.android.location.fused",
        "com.android.inputdevices",
        "com.android.server.telecom",
        "com.android.providers.telephony",
        "com.android.se",
        "com.android.nfc",
        "com.android.bluetooth"
    )

    fun isPackageName(name: String): Boolean = PACKAGE_NAME.matches(name)

    fun isComponentPackageName(name: String): Boolean = COMPONENT_PACKAGE_NAME.matches(name)

    /**
     * Whether a call on the app's token is the monitor greeting it: the HELLO code, from the shell
     * uid. The uid is the kernel's record of who made the call, so a binder offered by an app that
     * only holds DUMP cannot produce it. An app that can make calls as the shell (an authorised
     * Shizuku client) can, and is as trusted as the monitor itself.
     */
    fun isMonitorGreeting(code: Int, callingUid: Int): Boolean =
        code == TOKEN_HELLO && callingUid == SHELL_UID
}

/** Machine-readable reasons returned by package management commands. */
enum class PackageChangeFailure {
    PERMISSION_DENIED, NOT_APPLIED, UNVERIFIED,
    /** The restore was refused before installing anything: no trusted manifest, or the APKs differ from it. */
    BACKUP_UNVERIFIED,
    /** The updates were taken off for every user and the app is still installed. */
    RESET_ONLY,
    /** The phone refuses changes to this app; the vendor's own refusal is quoted as evidence. */
    VENDOR_BLOCKED,
    /** The installer reports the change blocked by the phone's policy, without naming the app as protected. */
    POLICY_BLOCKED;

    companion object {
        private val permissionDenial = Regex(
            """^(?:Error:\s*)?(?:(?:java\.lang\.)?Security\s*Exception|Permission Denial|Permission denied)(?::|\.|$)""",
            RegexOption.IGNORE_CASE
        )
        private const val ROOT_ONLY_REMOVAL = "Failure [only root can delete system app for a particular user]"

        fun fromCommandOutput(output: String): PackageChangeFailure? = PERMISSION_DENIED.takeIf {
            output.lineSequence().any { line ->
                val message = line.trim()
                message.equals(ROOT_ONLY_REMOVAL, ignoreCase = true) || permissionDenial.containsMatchIn(message)
            }
        }
    }
}
