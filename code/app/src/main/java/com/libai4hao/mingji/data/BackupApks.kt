// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import android.os.ParcelFileDescriptor
import com.libai4hao.mingji.probe.IProbeService
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream

/** What the monitor says about one installation: a token, and a name and size per APK. */
internal data class ApkListing(val pkg: String, val uid: Int, val token: String, val names: List<String>, val sizes: List<Long>) {
    val count: Int get() = names.size
}

/**
 * Reads the monitor's answer to packageApks. A listing names this app and this uid, carries a
 * token, and has one size per name; anything else is not a listing this app may copy from.
 */
internal fun parseApkListing(answer: String?, pkg: String, uid: Int): ApkListing? {
    val json = answer?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
    if (json.optString("pkg") != pkg || json.optInt("uid", -1) != uid) return null
    val token = json.optString("token").takeIf { it.isNotEmpty() } ?: return null
    val nameArray = json.optJSONArray("names") ?: return null
    val sizeArray = json.optJSONArray("sizes") ?: return null
    val names = strings(nameArray)
    val sizes = longs(sizeArray)
    // A dropped entry would shift the index a later open() uses, so any malformed one voids the
    // whole listing rather than shortening it.
    if (names.size != nameArray.length() || sizes.size != sizeArray.length()) return null
    if (names.isEmpty() || names.size != sizes.size) return null
    if (names.any { !it.matches(APK_NAME) }) return null
    return ApkListing(pkg, uid, token, names, sizes)
}

/**
 * The installation files of an app about to be uninstalled, as the monitor lists them: names and
 * sizes only, plus a stream per index. The app never learns a path, and a package replaced between
 * the listing and the copy answers a different token, so the backup stops instead of archiving
 * something other than the app it was told about.
 */
internal class BackupApks private constructor(
    private val service: IProbeService,
    val listing: ApkListing
) {
    val count: Int get() = listing.count

    fun name(index: Int): String = listing.names[index]

    fun size(index: Int): Long = listing.sizes[index]

    fun open(index: Int): InputStream? {
        if (index !in listing.names.indices) return null
        return runCatching {
            ParcelFileDescriptor.AutoCloseInputStream(
                service.openPackageApk(listing.pkg, listing.uid, index, listing.token)
            )
        }.getOrNull()
    }

    companion object {
        /** The listing for [pkg] as this user installed it, or null when it cannot be had. */
        fun read(service: IProbeService, pkg: String, uid: Int): BackupApks? {
            val answer = runCatching { service.packageApks(pkg, uid) }.getOrNull()
            val listing = parseApkListing(answer, pkg, uid) ?: return null
            return BackupApks(service, listing)
        }
    }
}

private val APK_NAME = Regex("[A-Za-z0-9._-]+\\.apk")

private fun strings(array: JSONArray?): List<String> =
    (0 until (array?.length() ?: 0)).mapNotNull { array?.optString(it)?.takeIf(String::isNotEmpty) }

private fun longs(array: JSONArray?): List<Long> =
    (0 until (array?.length() ?: 0)).mapNotNull { index -> array?.optLong(index, -1L)?.takeIf { it > 0L } }
