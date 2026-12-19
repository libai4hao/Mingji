// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

/** What a package command did, as [classifyPm] judged it. */
internal class PmRun(val ok: Boolean, val output: String, val ambiguous: Boolean)

/** Runs a package command through [shell]; an answer that cannot be trusted is marked [PmRun.ambiguous]. */
internal fun runPackageCommand(shell: ShellRunner, command: List<String>): PmRun {
    val result = runCatching { shell.run(command, timeoutMs = 60_000) }
    val run = result.getOrNull()
    val output = run?.output?.trim() ?: result.exceptionOrNull()?.message.orEmpty()
    val verdict = classifyPm(run?.exitCode, run?.output ?: output)
    return PmRun(ok = verdict == PmVerdict.CLEAN, output = output, ambiguous = verdict == PmVerdict.AMBIGUOUS)
}

/** The outcome the app reports for a package action, after the readback settled an ambiguous command. */
internal data class VerifiedChange(val ok: Boolean, val failure: PackageChangeFailure?)

/**
 * Settles a state change (`unsuspend`, `restore`): a clear failure stands; a clean or ambiguous command
 * is checked against the state the phone now reports. A clear command whose state matches is taken as
 * done, an ambiguous command whose state matches is reported as [PackageChangeFailure.UNVERIFIED]
 * rather than as a success or a failure, a state that does not match is [PackageChangeFailure.NOT_APPLIED],
 * and a state that cannot be read is [PackageChangeFailure.UNVERIFIED] (ADR 0002).
 */
internal fun settlePackageState(run: PmRun, readState: () -> Boolean?): VerifiedChange {
    if (!run.ok && !run.ambiguous) return VerifiedChange(false, null)
    val matches = readState() ?: return VerifiedChange(false, PackageChangeFailure.UNVERIFIED)
    if (!matches) return VerifiedChange(false, PackageChangeFailure.NOT_APPLIED)
    if (!run.ok) return VerifiedChange(false, PackageChangeFailure.UNVERIFIED)
    return VerifiedChange(true, null)
}

/**
 * Settles an absence change (`uninstall`, `remove`): the installed list, not the app's own entry,
 * decides whether it is gone. A listed app is [PackageChangeFailure.NOT_APPLIED]; an unreadable list
 * is [PackageChangeFailure.UNVERIFIED]; a clean or ambiguous command with the app gone follows the
 * same clean-versus-ambiguous rule as [settlePackageState].
 */
internal fun settlePackageAbsence(run: PmRun, listed: String?, pkg: String): VerifiedChange {
    if (!run.ok && !run.ambiguous) return VerifiedChange(false, null)
    absenceFailure(listed, pkg)?.let { return VerifiedChange(false, it) }
    if (!run.ok) return VerifiedChange(false, PackageChangeFailure.UNVERIFIED)
    return VerifiedChange(true, null)
}