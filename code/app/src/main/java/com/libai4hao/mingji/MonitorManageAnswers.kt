// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import android.content.pm.PackageManager
import com.libai4hao.mingji.data.ManageAction
import com.libai4hao.mingji.data.Management
import com.libai4hao.mingji.data.PackageFacts
import com.libai4hao.mingji.probe.IProbeService
import com.libai4hao.mingji.probe.PackageChangeFailure
import com.libai4hao.mingji.probe.ProbeProtocol
import org.json.JSONObject

/**
 * Turns a package-management reply (or its absence) into the answer the management log records:
 * how the reply's output and vendor line are kept, what a lost reply says once the state is read
 * back, and how the root path checks its own work. Kept apart from [MonitorController] so these
 * rules can be reasoned about and tested without starting a monitor.
 */
internal object ManageAnswers {
    private const val ROOT_COMMAND_MS = 60_000L
    private const val MAX_COMMAND_OUTPUT = 4_000

    /** The monitor's output and the phone maker's refusal line, bounded for the audit log. */
    fun detailOf(r: JSONObject?): String? {
        r ?: return null
        val output = r.optString("output").takeIf { it.isNotEmpty() }
        val vendor = r.optString("vendor").takeIf { it.isNotEmpty() && it != output }
        return listOfNotNull(output, vendor).joinToString("\n").take(MAX_COMMAND_OUTPUT).ifEmpty { null }
    }

    /**
     * The answer to a change whose own answer was lost, decided by the state read back. A state that
     * could not be read is unconfirmed, and so is the one the action asked for: the monitor's own account
     * of what it did is missing, so nothing is recorded as done. A state that is exactly as it was was
     * never changed; any other did not take effect as asked.
     */
    fun lostAnswer(
        service: IProbeService, pkg: String, action: ManageAction,
        resetUpdates: Boolean, before: PackageFacts?
    ): JSONObject {
        fun unverified() = JSONObject().put("ok", false).put("failure", PackageChangeFailure.UNVERIFIED.name)
        val state = runCatching { JSONObject(service.packageState(pkg, false)) }.getOrNull() ?: return unverified()
        // The monitor writes "enabled" as the integer pm state, and leaves the key out when it has none
        // (PackageDump.kt; ProbeService.packageState). A missing field is an unreadable state, not a "no".
        val installed = state.opt("installed") as? Boolean ?: return unverified()
        val enabled = (state.opt("enabled") as? Number)?.toInt()
        val suspended = state.opt("suspended") as? Boolean
        val needsEnabled = action == ManageAction.DISABLE || action == ManageAction.ENABLE
        if (needsEnabled && enabled == null) return unverified()
        if (action == ManageAction.UNSUSPEND && suspended == null) return unverified()
        val failure = lostFailure(action, installed, enabled, suspended, resetUpdates, before)
        return JSONObject().put("ok", false).apply { failure?.let { put("failure", it.name) } }
    }

    /** The failure a read-back state implies, or null when the state is exactly the one before the change. */
    fun lostFailure(
        action: ManageAction, installed: Boolean?, enabled: Int?, suspended: Boolean?,
        resetUpdates: Boolean, before: PackageFacts?
    ): PackageChangeFailure? {
        val reached = when (action) {
            ManageAction.DISABLE -> enabled != null && Management.isDisabled(enabled)
            ManageAction.ENABLE -> enabled == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            ManageAction.UNSUSPEND -> suspended == false
            ManageAction.UNINSTALL, ManageAction.REMOVE, ManageAction.REMOVE_SYSTEM -> installed != true
            ManageAction.RESTORE, ManageAction.REINSTALL -> installed == true
        }
        val unchanged = before != null && installed == before.installed && enabled != null &&
            Management.isDisabled(enabled) == before.disabled && suspended == before.suspendedByShell
        return when {
            reached -> PackageChangeFailure.UNVERIFIED
            // The updates were taken off for every user, and the app is still there.
            action == ManageAction.REMOVE_SYSTEM && resetUpdates && installed == true -> PackageChangeFailure.RESET_ONLY
            unchanged -> null
            else -> PackageChangeFailure.NOT_APPLIED
        }
    }

    /**
     * pm disable as root sets the system's own DISABLED state, which the shell cannot set and some
     * phones refuse the shell's DISABLED_USER for; some phones refuse the shell removing their
     * preinstalled apps too. The same commands as the shell's run as root, for this user only, and the
     * monitor then reads the result back. Freeze and enable keep verifying after an uncertain Root response.
     *
     * Returns null when the action is not run as root (or the package name is not safe to put in a
     * command, or the package is on the monitor's never-change list, which the shell path would refuse
     * with POLICY_BLOCKED as well), meaning the caller should use the shell path.
     */
    fun changeAsRoot(
        service: IProbeService, pkg: String, action: ManageAction, user: Int,
        rootSelected: Boolean, runAsRoot: (String, Long) -> String?
    ): JSONObject? {
        if (!Management.isPackageName(pkg) || pkg in ProbeProtocol.NEVER_CHANGE_PACKAGES) return null
        val command = when (action) {
            ManageAction.DISABLE -> "pm disable --user $user $pkg"
            ManageAction.ENABLE -> "pm enable --user $user $pkg"
            ManageAction.REMOVE -> "pm uninstall -k --user $user $pkg"
            ManageAction.RESTORE -> "cmd package install-existing --user $user $pkg"
            else -> return null
        }
        val checkRunning = action == ManageAction.DISABLE || action == ManageAction.REMOVE
        if (!rootSelected) return null
        val output = runAsRoot(command, ROOT_COMMAND_MS)
        // null means the root request may have timed out or lost its response after execution.
        // Keep this path authoritative: verify the resulting state below, but never fall back to
        // a second shell command while the first root command's outcome is uncertain.
        val result = JSONObject().put("output", output.orEmpty().take(MAX_COMMAND_OUTPUT)).put("root", true)
        output?.let(PackageChangeFailure::fromCommandOutput)?.let { return result.put("ok", false).put("failure", it.name) }
        val state = runCatching { JSONObject(service.packageState(pkg, checkRunning)) }.getOrNull()
            ?: return result.put("ok", false).put("failure", PackageChangeFailure.UNVERIFIED.name)
        fun unverified() = result.put("ok", false).put("failure", PackageChangeFailure.UNVERIFIED.name)
        val installed = state.opt("installed") as? Boolean ?: return unverified()
        val enabled = (state.opt("enabled") as? Number)?.toInt()
        if ((action == ManageAction.DISABLE || action == ManageAction.ENABLE) && enabled == null) return unverified()
        val applied = when (action) {
            ManageAction.DISABLE -> installed && Management.isDisabled(enabled)
            ManageAction.ENABLE -> installed && enabled == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            ManageAction.REMOVE -> !installed
            else -> installed
        }
        if (!applied) return result.put("ok", false).put("failure",
            if (output == null) PackageChangeFailure.UNVERIFIED.name else PackageChangeFailure.NOT_APPLIED.name)
        return result.put("ok", true).apply { (state.opt("running") as? Boolean)?.let { put("running", it) } }
    }
}