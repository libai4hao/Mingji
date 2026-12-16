// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread

/**
 * The installation files of an app the user added, for the copy the app keeps before it uninstalls
 * one. The paths come from the package manager and never from the caller: the caller names one of
 * them by index and by the token tied to this exact installation, so a package replaced between the
 * listing and the copy is refused instead of backed up under the wrong name.
 */
internal class PackageApks(private val context: Context) {
    private val pm = context.packageManager

    /** JSON {"pkg","uid","versionCode","token","names":[…],"sizes":[…]} for the calling user. */
    fun describe(pkg: String, uid: Int, user: Int): String = installed(pkg, uid, user).describe()

    /** One APK of that same installation, streamed through a pipe so no path reaches the app. */
    fun open(pkg: String, uid: Int, user: Int, index: Int, token: String): ParcelFileDescriptor {
        val apk = installed(pkg, uid, user).select(index, token)
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        thread(isDaemon = true, name = "apk-copy") {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writer).use { out ->
                    apk.inputStream().use { it.copyTo(out, COPY_CHUNK) }
                }
            } catch (_: IOException) {
                // A short read ends the copy early; the app compares what it received with the size.
            }
        }
        return reader
    }

    private fun installed(pkg: String, uid: Int, user: Int): ApkSet {
        require(PackageInventory.acceptsName(pkg) && user >= 0 && uid / PER_USER_RANGE == user && uid % PER_USER_RANGE >= 10_000)
        // The monitor runs as the shell, in user 0. Never read that user's copy on another's behalf.
        val info = if (user == 0) pm.getPackageInfo(pkg, 0) else {
            val number = Int::class.javaPrimitiveType!!
            PackageManager::class.java.getMethod("getPackageInfoAsUser", String::class.java, number, number)
                .invoke(pm, pkg, 0, user) as PackageInfo
        }
        val app = requireNotNull(info.applicationInfo) { "no application info" }
        require(info.packageName == pkg && app.packageName == pkg && app.uid == uid) { "the package identity changed" }
        require(app.flags and ApplicationInfo.FLAG_INSTALLED != 0) { "the package is not installed" }
        // Apps the user added only: the system brings its own back, and a persistent app cannot go.
        require(app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP or
            ApplicationInfo.FLAG_PERSISTENT) == 0) { "not an app the user added" }
        val splits = app.splitSourceDirs.orEmpty()
        require(splits.size == info.splitNames.orEmpty().size) { "the split list does not match the app" }
        val paths = listOfNotNull(app.sourceDir) + splits
        return ApkSet(pkg, uid, info.firstInstallTime, info.lastUpdateTime, info.longVersionCode, paths.map(::File))
    }

    private companion object {
        const val PER_USER_RANGE = 100_000
        const val COPY_CHUNK = 128 * 1024
    }
}

/**
 * One installation's APKs: base first, then its splits, in the order the package manager named.
 * The token covers the installation and the files themselves, so any change invalidates it.
 */
internal class ApkSet(
    private val pkg: String, private val uid: Int, installed: Long, updated: Long, private val version: Long,
    private val files: List<File>
) {
    private val names = files.map { it.name }
    private val sizes = files.map { it.length() }
    private val token: String

    init {
        require(files.isNotEmpty() && files.distinct().size == files.size) { "one file per APK" }
        require(files.all { it.isAbsolute && it.isFile && it.extension == "apk" } && sizes.all { it > 0L }) {
            "each APK is an existing non-empty file"
        }
        val identity = JSONArray().put(pkg).put(uid).put(installed).put(updated).put(version)
            .put(JSONArray(names)).put(JSONArray(sizes)).put(JSONArray(files.map { it.absolutePath })).toString()
        token = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()))
    }

    fun describe(): String = JSONObject().put("pkg", pkg).put("uid", uid).put("versionCode", version)
        .put("token", token).put("names", JSONArray(names)).put("sizes", JSONArray(sizes)).toString()

    fun select(index: Int, expectedToken: String): File {
        require(expectedToken == token && index in files.indices) { "not an APK of this installation" }
        return files[index]
    }
}
