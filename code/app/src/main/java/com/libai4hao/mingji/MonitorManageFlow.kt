// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.util.ignoringFailure
import android.content.Context
import android.os.Process
import androidx.core.graphics.drawable.toBitmap
import com.libai4hao.mingji.access.Access
import com.libai4hao.mingji.access.AccessMethod
import com.libai4hao.mingji.data.AppBackups
import com.libai4hao.mingji.data.BackupApks
import com.libai4hao.mingji.data.ManageAction
import com.libai4hao.mingji.data.Management
import com.libai4hao.mingji.data.MingjiStorage
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.PackageFacts
import com.libai4hao.mingji.data.ShellPackage
import com.libai4hao.mingji.probe.IProbeService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** One user has this many UIDs in the range Android assigns to apps. */
internal const val PER_USER_RANGE = 100_000

private const val TAG = "MingjiManage"

/**
 * How long a change waits for another one to finish; past it the change is not attempted at all and
 * is recorded as BUSY. It does not bound the change itself once started.
 */
internal const val MANAGE_LOCK_TIMEOUT_MS = 120_000L

/**
 * The management-action flow split out of [MonitorController]: whether an action is offered now,
 * backing an app up before it is uninstalled, carrying the change out through the monitor (as root
 * when the chosen way holds root), reading the package state back when the answer is lost (ADR 0002)
 * and recording every attempt in the audit log (ADR 0005). The controller owns the lock, the
 * package facts and the refresh after a change; this class owns the order of the steps between them.
 */
internal class MonitorManageFlow(
    private val context: Context,
    private val store: MingjiStorage,
    private val access: Access,
    private val backups: AppBackups,
    private val lock: Mutex,
    private val lockTimeoutMs: Long,
    private val managed: (String) -> MonitorController.Managed?,
    private val ensureMonitor: () -> IProbeService?,
    private val shellPackages: () -> List<ShellPackage>,
    private val invalidateCatalog: () -> Unit,
    private val appsChanged: () -> Unit,
    private val refresh: () -> Unit
) {
    /**
     * Carries out [action] on [pkg] through the monitor, which alone may change packages, and
     * records it. A monitor that is not running is left that way and the answer is
     * [MonitorController.ManageStatus.NO_MONITOR]: changing an app never starts one. An app deleted
     * from here is first backed up, so it can be installed again.
     */
    suspend fun manage(
        pkg: String, action: ManageAction, resetUpdates: Boolean = false
    ): MonitorController.ManageResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        // Only removing a preinstalled app for this user keeps app data; every other action runs
        // without -k, and the audit row records that same flag.
        val keepData = Management.keepDataFor(action)
        var auditUid = -1
        // Every attempt is kept, including failures and ones that never ran, so a high-risk action
        // can always be traced afterwards: when, what, how it ended, who ran it, how far it reached.
        fun record(answer: MonitorController.ManageResult, identity: String? = null, detail: String? = null): MonitorController.ManageResult {
            val ok = answer.status == MonitorController.ManageStatus.DONE ||
                answer.status == MonitorController.ManageStatus.DISABLED || answer.status == MonitorController.ManageStatus.REMOVED
            // A store that will not take the row must not hide the outcome of the action that already ran.
            runCatching {
                store.insertUserAction(
                    MingjiStore.UserAction(
                        started, auditUid, pkg,
                        if (ok) Management.recordedAction(action, answer.scope) else action.id,
                        ok = ok, result = answer.status.name, identity = identity,
                        scope = Management.recordedScope(action, answer.scope), detail = detail,
                        requested = action.id, keepData = keepData, resetUpdates = resetUpdates
                    )
                )
            }.onFailure { android.util.Log.w(TAG, "audit row not recorded", it) }
            return answer
        }
        val first = managed(pkg)
        auditUid = first?.facts?.uid ?: first?.backup?.uid ?: -1
        if (first?.let { action in it.actions } != true) {
            return@withContext record(MonitorController.ManageResult(MonitorController.ManageStatus.FAILED))
        }
        // Rolling back updates clears every user's data and only fits a whole-phone removal.
        if (resetUpdates && (keepData || action != ManageAction.REMOVE_SYSTEM ||
                first.facts?.updatedSystemApp != true)
        ) return@withContext record(MonitorController.ManageResult(MonitorController.ManageStatus.FAILED))
        val service = ensureMonitor() ?: return@withContext record(MonitorController.ManageResult(MonitorController.ManageStatus.NO_MONITOR))
        // Waiting for another change is bounded by [lockTimeoutMs]: past it this change is not
        // attempted at all and is recorded as BUSY. Once the lock is held, the change runs to its own
        // end without a timeout around it: its blocking steps are bounded by the monitor's command
        // timeouts (each `pm`/`cmd` call has one) and a lost answer is settled by reading the package
        // state back. A change that ran is therefore never reported as BUSY nor audited twice. A
        // timeout that lands just as the lock is handed over is settled with [Mutex.holdsLock]: the
        // lock is released and the change is recorded as BUSY, having never started.
        val owner = Any()
        val acquired = try {
            withTimeoutOrNull(lockTimeoutMs) {
                lock.lock(owner)
                true
            }
        } catch (e: CancellationException) {
            if (lock.holdsLock(owner)) lock.unlock(owner)
            throw e
        }
        if (acquired != true) {
            if (lock.holdsLock(owner)) lock.unlock(owner)
            return@withContext record(MonitorController.ManageResult(MonitorController.ManageStatus.BUSY))
        }
        return@withContext try {
            val m = managed(pkg) ?: return@withContext record(MonitorController.ManageResult(MonitorController.ManageStatus.FAILED))
            auditUid = m.facts?.uid ?: m.backup?.uid ?: auditUid
            if (action !in m.actions) return@withContext record(MonitorController.ManageResult(MonitorController.ManageStatus.FAILED))
            if (action == ManageAction.UNINSTALL) {
                val pm = context.packageManager
                val app = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                    ?: return@withContext record(MonitorController.ManageResult(MonitorController.ManageStatus.FAILED))
                val icon = runCatching { pm.getApplicationIcon(app).toBitmap(192, 192) }.getOrNull()
                // The monitor names and streams the APKs; the app never reads a path of its own.
                val apks = BackupApks.read(service, pkg, app.uid)
                    ?: return@withContext record(MonitorController.ManageResult(MonitorController.ManageStatus.BACKUP_NOT_CREATED))
                backups.create(app, app.loadLabel(pm).toString(), icon, apks)
                    ?: return@withContext record(MonitorController.ManageResult(MonitorController.ManageStatus.BACKUP_NOT_CREATED))
            }
            val backupIdentity = if (action == ManageAction.REINSTALL) {
                backups.identity(pkg)
                    ?: return@withContext record(MonitorController.ManageResult(MonitorController.ManageStatus.BACKUP_UNAVAILABLE))
            } else ""
            val response = changePackage(service, pkg, action, backupIdentity, resetUpdates, m.facts)
            val ok = response?.optBoolean("ok") == true
            // Set when the phone carried the change out for one user where the whole phone was asked for.
            val scope = response?.optString("scope")?.takeIf { it.isNotEmpty() }
            val stillInstalled = if (action == ManageAction.UNINSTALL && !ok) runCatching {
                JSONObject(service.packageState(pkg, false)).opt("installed") as? Boolean
            }.getOrNull() else null
            if (ok && action == ManageAction.REINSTALL) backups.delete(pkg)
            invalidateCatalog()
            val named = manageStatusFor(response?.optString("failure"))
            val status = named.takeUnless { it == MonitorController.ManageStatus.FAILED }
                ?: if (action == ManageAction.UNINSTALL && !ok && stillInstalled != true) {
                    MonitorController.ManageStatus.UNVERIFIED
                } else MonitorController.ManageStatus.FAILED
            if (ok || status == MonitorController.ManageStatus.UNVERIFIED ||
                status == MonitorController.ManageStatus.RESET_ONLY
            ) ignoringFailure { shellPackages().let { } }
            appsChanged()
            refresh()
            // The record keeps the change the phone made, not the one asked for, so a narrowed removal
            // does not later read as the whole phone's; `requested` in the row keeps the original
            // action. A lost answer can only have come from the shell path: root answers always
            // come back, even when the command timed out, so an identity is recorded whenever the
            // change was attempted; attempts that never ran leave it empty.
            val identity = response?.let { Management.recordedIdentity(it.optBoolean("root")) }
            val detail = ManageAnswers.detailOf(response)
            if (!ok) return@withContext record(
                MonitorController.ManageResult(
                    status,
                    asRoot = response?.optBoolean("root") == true,
                    // The phone maker's own refusal, when it wrote one; otherwise left empty.
                    vendor = response?.optString("vendor")?.takeIf { it.isNotEmpty() },
                    scope = scope
                ),
                identity, detail
            )
            val running = response.opt("running") as? Boolean
            val result = when (action) {
                ManageAction.DISABLE -> MonitorController.ManageResult(MonitorController.ManageStatus.DISABLED, running, scope = scope)
                ManageAction.REMOVE -> MonitorController.ManageResult(MonitorController.ManageStatus.REMOVED, running, scope = scope)
                else -> MonitorController.ManageResult(MonitorController.ManageStatus.DONE, scope = scope)
            }
            record(result, identity, detail)
        } finally {
            lock.unlock(owner)
        }
    }

    /**
     * Freezes, unfreezes, removes for this user or restores [pkg] as root when the chosen way holds
     * root, which the shell may not do for every app; otherwise, and for uninstalling and reinstalling
     * apps the user added (which the shell may always do), the monitor makes the change as the shell.
     * The answer has the monitor's shape: {"ok","output","failure"?,"running"?}.
     */
    fun changePackage(
        service: IProbeService, pkg: String, action: ManageAction, backupIdentity: String = "",
        resetUpdates: Boolean = false, before: PackageFacts? = null
    ): JSONObject? {
        val rootSelected = access.method.value.let {
            it == AccessMethod.ROOT || (it == AccessMethod.SHIZUKU && access.shizuku.refresh().root)
        }
        val result = ManageAnswers.changeAsRoot(
            service, pkg, action, Process.myUid() / PER_USER_RANGE, rootSelected, access::asRoot
        ) ?: runCatching {
            JSONObject(service.managePackage(action.id, pkg, backupIdentity, Management.keepDataFor(action), resetUpdates))
        }.getOrNull()
        if (result != null) return result
        // A disconnected probe may have already sent the change. Do not start another attempt: read the
        // package state back and report what it says, as after any other change (ADR 0002).
        return ManageAnswers.lostAnswer(service, pkg, action, resetUpdates, before)
    }
}
