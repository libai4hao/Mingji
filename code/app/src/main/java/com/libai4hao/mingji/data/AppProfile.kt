// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.util.ignoringFailure
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * What an installed app is, as Android itself describes it: its versions and SDK levels, signing
 * certificates and the other apps signed alike, its native libraries and its declared components.
 * Nothing is interpreted: names are shown as the package declares them.
 */
data class AppProfile(
    val pkg: String,
    val versionName: String?,
    val versionCode: Long,
    val targetSdk: Int,
    val minSdk: Int,
    val installedAt: Long,
    val updatedAt: Long,
    /** Bytes of the APK and its splits; null when they could not be read. */
    val apkBytes: Long?,
    val splits: Int,
    val sharedUserId: String?,
    /** Other packages running under the same UID. */
    val sharedUidPeers: List<String>,
    val cleartextTraffic: Boolean,
    val debuggable: Boolean,
    /** SHA-256 of each signing certificate, as upper-case hex pairs joined by colons. */
    val signers: List<String>,
    /** Other installed packages signed by the same certificates. */
    val sameSigner: List<String>,
    /** Native libraries as "abi/name.so"; null when the APKs could not be read. */
    val nativeLibraries: List<String>?,
    val requestedPermissions: List<String>,
    val components: List<Component>
) {
    enum class Kind(val id: String) { ACTIVITY("activity"), SERVICE("service"), RECEIVER("receiver"), PROVIDER("provider") }

    /** [enabled] is the state now, a change made at runtime included; [boot] marks a receiver of the boot broadcasts. */
    data class Component(val kind: Kind, val name: String, val exported: Boolean, val enabled: Boolean, val boot: Boolean = false)

    fun toJson(): JSONObject = JSONObject()
        .put("package", pkg).put("version_name", versionName).put("version_code", versionCode)
        .put("target_sdk", targetSdk).put("min_sdk", minSdk).put("installed_at", Csv.time(installedAt)).put("updated_at", Csv.time(updatedAt))
        .put("apk_bytes", apkBytes).put("splits", splits).put("shared_user_id", sharedUserId)
        .put("shared_uid_packages", JSONArray(sharedUidPeers)).put("uses_cleartext_traffic", cleartextTraffic)
        .put("debuggable", debuggable).put("signing_sha256", JSONArray(signers)).put("same_signer_packages", JSONArray(sameSigner))
        .put("native_libraries", nativeLibraries?.let(::JSONArray)).put("requested_permissions", JSONArray(requestedPermissions))
        .put("components", JSONArray(components.map {
            JSONObject().put("kind", it.kind.id).put("name", it.name).put("exported", it.exported).put("enabled", it.enabled)
                .put("boot_receiver", it.boot)
        }))

    companion object {
        private val cache = HashMap<String, AppProfile>()
        private var signerIndex: Pair<Int, Map<String, List<String>>>? = null

        /**
         * Reads [pkg] for this user; null when it is not installed or hidden from this app. Kept until
         * the app is updated, so it opens again at once.
         */
        fun read(pm: PackageManager, pkg: String): AppProfile? {
            val base = runCatching {
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_PERMISSIONS or
                    PackageManager.MATCH_DISABLED_COMPONENTS)
            }.getOrNull() ?: return null
            synchronized(cache) { cache[pkg]?.takeIf { it.updatedAt == base.lastUpdateTime }?.let { return it } }
            val app = base.applicationInfo ?: return null
            // Read kind by kind: an app with many components can be too large to pass in one answer. Asked once
            // with the disabled ones and once without, the system itself says which are off, in two calls, not one per component.
            fun names(flag: Int, pick: (PackageInfo) -> Array<out ComponentInfo>?): List<ComponentInfo> =
                runCatching { pick(pm.getPackageInfo(pkg, flag)).orEmpty().toList() }.getOrDefault(emptyList())
            val boot = listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED).flatMap { action ->
                runCatching {
                    pm.queryBroadcastReceivers(Intent(action).setPackage(pkg), PackageManager.MATCH_DISABLED_COMPONENTS)
                        .mapNotNull { it.activityInfo?.name }
                }.getOrDefault(emptyList())
            }.toSet()
            fun components(flag: Int, kind: Kind, pick: (PackageInfo) -> Array<out ComponentInfo>?): List<Component> {
                // A disabled app lists none as on; its components then say what the app declares.
                val on = if (app.enabled) names(flag, pick).mapTo(HashSet()) { it.name } else null
                return names(flag or PackageManager.MATCH_DISABLED_COMPONENTS, pick).map { c ->
                    Component(kind, c.name, c.exported, on?.contains(c.name) ?: c.enabled, kind == Kind.RECEIVER && c.name in boot)
                }
            }
            val components = components(PackageManager.GET_ACTIVITIES, Kind.ACTIVITY) { it.activities } +
                components(PackageManager.GET_SERVICES, Kind.SERVICE) { it.services } +
                components(PackageManager.GET_RECEIVERS, Kind.RECEIVER) { it.receivers } +
                components(PackageManager.GET_PROVIDERS, Kind.PROVIDER) { it.providers }
            val apks = listOfNotNull(app.sourceDir) + app.splitSourceDirs.orEmpty()
            val sizes = apks.map { runCatching { java.io.File(it).length().takeIf { n -> n > 0 } }.getOrNull() }
            val signers = signers(base)
            return AppProfile(
                pkg = pkg,
                versionName = base.versionName,
                versionCode = base.longVersionCode,
                targetSdk = app.targetSdkVersion,
                minSdk = app.minSdkVersion,
                installedAt = base.firstInstallTime,
                updatedAt = base.lastUpdateTime,
                apkBytes = if (sizes.isNotEmpty() && sizes.all { it != null }) sizes.sumOf { it ?: 0L } else null,
                splits = app.splitSourceDirs?.size ?: 0,
                sharedUserId = base.sharedUserId,
                sharedUidPeers = runCatching { pm.getPackagesForUid(app.uid).orEmpty().filter { it != pkg }.sorted() }.getOrDefault(emptyList()),
                cleartextTraffic = app.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC != 0,
                debuggable = app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
                signers = signers,
                sameSigner = signers.flatMap { signedBy(pm)[it].orEmpty() }.filter { it != pkg }.distinct().sorted(),
                nativeLibraries = nativeLibraries(apks, app.nativeLibraryDir),
                requestedPermissions = base.requestedPermissions.orEmpty().toList(),
                components = components
            ).also { synchronized(cache) { cache[pkg] = it } }
        }

        /**
         * Every installed package by the certificates it is signed with, read once and again only when
         * the system says some package changed since.
         */
        private fun signedBy(pm: PackageManager): Map<String, List<String>> = synchronized(this) {
            val known = signerIndex
            if (known != null && pm.getChangedPackages(known.first) == null) return known.second
            val sequence = pm.getChangedPackages(0)?.sequenceNumber ?: 0
            val all = runCatching { pm.getInstalledPackages(PackageManager.GET_SIGNING_CERTIFICATES) }.getOrDefault(emptyList())
            val index = HashMap<String, MutableList<String>>()
            all.forEach { info -> signers(info).forEach { index.getOrPut(it) { ArrayList() } += info.packageName } }
            signerIndex = sequence to index
            index
        }

        private fun signers(info: PackageInfo): List<String> {
            val signing = info.signingInfo ?: return emptyList()
            val certificates = if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
            return certificates.orEmpty().map { digest(it.toByteArray()) }.distinct()
        }

        /** The .so entries of the APKs, as "abi/name.so"; the extracted copies when the APKs cannot be opened. */
        internal fun nativeLibraries(apks: List<String>, extracted: String?): List<String>? {
            val found = sortedSetOf<String>()
            var read = false
            for (path in apks) {
                ignoringFailure {
                    ZipFile(path).use { zip ->
                        read = true
                        zip.entries().asSequence().map { it.name }.mapNotNull(::libraryEntry).forEach { found += it }
                    }
                }
            }
            if (read) return found.toList()
            val dir = extracted?.let { java.io.File(it) }?.takeIf { it.isDirectory } ?: return null
            return dir.listFiles().orEmpty().filter { it.name.endsWith(".so") }.map { "${dir.name}/${it.name}" }.sorted()
        }

        /** "lib/arm64-v8a/libfoo.so" as "arm64-v8a/libfoo.so"; null for anything else. */
        internal fun libraryEntry(name: String): String? {
            val parts = name.split('/')
            return if (parts.size == 3 && parts[0] == "lib" && parts[2].endsWith(".so") && parts[1].isNotEmpty()) "${parts[1]}/${parts[2]}" else null
        }

        private fun digest(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(":") { "%02X".format(it) }
    }
}
