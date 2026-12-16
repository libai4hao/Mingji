// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import android.content.Intent
import android.content.IntentSender
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.VersionedPackage
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

internal data class RemovalTarget(val uid: Int, val version: Long, val updated: Boolean)

internal data class RemovalResult(val failure: PackageChangeFailure?, val detail: String)

private const val DELETE_KEEP_DATA = 1
private const val DELETE_SYSTEM_APP = 4

/**
 * Uninstalls a preinstalled app of the whole phone, and on request first rolls every user back to the
 * factory version. Omitting DELETE_SYSTEM_APP reverts the shared APK instead of deleting it, so that
 * flag is only ever used for the removal the user asked for, never for the rollback.
 *
 * Each step is read back rather than trusted: a rollback that left the app on an updated version is
 * reported as one, and a removal the phone did not carry out is not reported as success.
 */
internal fun removeSystemApp(
    keepData: Boolean, resetUpdates: Boolean,
    target: () -> RemovalTarget?, installed: () -> Boolean?,
    uninstall: (Long, Int) -> RemovalResult
): RemovalResult {
    require(!resetUpdates || !keepData) { "removing updates clears app data" }
    val unknown = RemovalResult(PackageChangeFailure.UNVERIFIED, "Package state unavailable")
    var current = target() ?: return unknown
    if (resetUpdates) {
        if (!current.updated) return RemovalResult(PackageChangeFailure.NOT_APPLIED, "No system update")
        val reset = uninstall(current.version, 0)
        val factory = target()
        if (factory == null || factory.uid != current.uid || factory.updated) {
            return if (reset.failure != null) reset else unknown
        }
        if (reset.failure != null) return RemovalResult(PackageChangeFailure.RESET_ONLY, reset.detail)
        current = factory
    }
    val result = uninstall(current.version, DELETE_SYSTEM_APP or (if (keepData) DELETE_KEEP_DATA else 0))
    return when (installed()) {
        false -> RemovalResult(null, result.detail)
        null -> RemovalResult(PackageChangeFailure.UNVERIFIED, result.detail)
        true -> when {
            // The app is still there after the rollback: say what did happen, not what was asked for.
            resetUpdates -> RemovalResult(PackageChangeFailure.RESET_ONLY, result.detail)
            result.failure != null -> result
            else -> RemovalResult(PackageChangeFailure.NOT_APPLIED, result.detail)
        }
    }
}

/**
 * The framework's installer, reached from the shell process. Every method is resolved before the
 * first request is made, so a phone whose interfaces differ fails without having changed anything.
 */
internal class SystemInstaller(private val pkg: String, private val user: Int) {
    private val service = PackageEnabledBinder.connect()
    private val number = Int::class.javaPrimitiveType!!
    private val info = service.method(
        "getPackageInfo", String::class.java,
        if (Build.VERSION.SDK_INT >= 33) Long::class.javaPrimitiveType!! else number, number
    )
    private val installer = service.method("getPackageInstaller").invoke(service.remote)
    private val delete = Class.forName("android.content.pm.IPackageInstaller").getMethod(
        "uninstall", VersionedPackage::class.java, String::class.java, number, IntentSender::class.java, number
    )

    /** The installed system app as this user sees it, or null when it is not one. */
    fun target(): RemovalTarget? {
        val flags: Any = if (Build.VERSION.SDK_INT >= 33) 0L else 0
        val item = info.invoke(service.remote, pkg, flags, user) as? PackageInfo ?: return null
        val app = item.applicationInfo ?: return null
        if (item.packageName != pkg || app.flags and ApplicationInfo.FLAG_SYSTEM == 0 ||
            app.flags and ApplicationInfo.FLAG_INSTALLED == 0
        ) return null
        return RemovalTarget(
            app.uid, item.longVersionCode, app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
        )
    }

    /** One removal request; the installer answers through [StatusReceiver] or not at all. */
    fun uninstall(version: Long, flags: Int): RemovalResult {
        val receiver = StatusReceiver()
        try {
            delete.invoke(installer, VersionedPackage(pkg, version), null, flags, receiver.sender(), user)
        } catch (error: InvocationTargetException) {
            val cause = error.targetException
            return RemovalResult(
                if (cause is SecurityException) PackageChangeFailure.PERMISSION_DENIED else PackageChangeFailure.UNVERIFIED,
                cause.toString()
            )
        } catch (error: ReflectiveOperationException) {
            return RemovalResult(PackageChangeFailure.UNVERIFIED, error.toString())
        }
        val intent = receiver.results.poll(30, TimeUnit.SECONDS)
            ?: return RemovalResult(PackageChangeFailure.UNVERIFIED, "PackageInstaller timeout")
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val failure = when (status) {
            PackageInstaller.STATUS_SUCCESS -> null
            PackageInstaller.STATUS_FAILURE_BLOCKED -> PackageChangeFailure.POLICY_BLOCKED
            // The phone is waiting for someone to answer a dialog; the monitor cannot.
            PackageInstaller.STATUS_PENDING_USER_ACTION, Int.MIN_VALUE -> PackageChangeFailure.UNVERIFIED
            else -> PackageChangeFailure.fromCommandOutput(message) ?: PackageChangeFailure.NOT_APPLIED
        }
        return RemovalResult(failure, "PackageInstaller ($status) $message")
    }

    /** IIntentSender.send starts with the result code and an Intent; each request gets its own endpoint. */
    private class StatusReceiver : Binder() {
        val results = ArrayBlockingQueue<Intent>(1)

        fun sender(): IntentSender {
            val parcel = Parcel.obtain()
            try {
                parcel.writeStrongBinder(this)
                parcel.setDataPosition(0)
                return IntentSender.CREATOR.createFromParcel(parcel)
            } finally {
                parcel.recycle()
            }
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != IBinder.FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            data.enforceInterface("android.content.IIntentSender")
            data.readInt()
            data.readTypedObject(Intent.CREATOR)?.let { results.offer(it) }
            return true
        }
    }
}