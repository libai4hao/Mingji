// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import com.libai4hao.mingji.util.ignoringFailure
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.libai4hao.mingji.probe.BackupIntegrity
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Installation files of apps deleted from here, kept so they can be installed again. Only the APKs
 * are kept: an app's own data lives where nothing but the app (or root) can read it.
 *
 * Backups sit in this app's external files, backups/<package>/, where the monitor (as the shell)
 * can read them to install; nothing else can. Each holds the APKs, meta.json and icon.png.
 */
class AppBackups(private val context: Context) {
    data class Backup(val pkg: String, val label: String, val uid: Int, val t: Long, val bytes: Long, val dir: File)

    // Asked of the system when a backup is first used, not when this is built.
    private val root: File? by lazy { context.getExternalFilesDir(null)?.let { File(it, "backups") } }
    // The authoritative manifest stays in app-private storage; the shell-side Probe receives it
    // over the owner-UID-checked Binder call when a restore is requested.
    private val identities = File(context.filesDir, "backup-identities")

    @Synchronized
    fun list(): List<Backup> {
        val base = root ?: return emptyList()
        val dirs = base.listFiles { f -> f.isDirectory }.orEmpty()
        dirs.map { it.name }.filter { it.startsWith(PREVIOUS) }
            .map { it.removePrefix(PREVIOUS) }.filter(Management::isPackageName).forEach { restorePrevious(base, it) }
        return base.listFiles { f -> f.isDirectory && Management.isPackageName(f.name) }.orEmpty()
            .mapNotNull { read(it, it.name) }.sortedByDescending { it.t }
    }

    @Synchronized
    fun get(pkg: String): Backup? = if (Management.isPackageName(pkg)) root?.let { base ->
        restorePrevious(base, pkg)
        read(File(base, pkg), pkg)
    } else null

    fun icon(pkg: String): Bitmap? = get(pkg)?.let { b -> File(b.dir, ICON).takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) } }

    /**
     * Copies the APKs the monitor lists for [app] before replacing any existing recovery copy. The
     * files come through the monitor's pipe, and each one must match the size it was listed with.
     */
    @Synchronized
    internal fun create(app: ApplicationInfo, label: String, icon: Bitmap?, apks: BackupApks?): Backup? {
        val base = root ?: return null
        val pkg = app.packageName
        if (!Management.isPackageName(pkg)) return null
        if (apks == null || apks.count !in 1..32) return null
        val dir = File(base, pkg)
        val staged = File(base, ".new-$pkg")
        val previous = File(base, "$PREVIOUS$pkg")
        restorePrevious(base, pkg)
        if (previous.exists()) return null
        if (!identities.exists() && !identities.mkdirs()) return null
        val stagedIdentity = File(identities, ".$pkg.new")
        val trustedIdentity = File(identities, "$pkg.json")
        staged.deleteRecursively()
        stagedIdentity.delete()
        if (!staged.mkdirs()) return null
        var identityCommitted = false
        return try {
            val pm = context.packageManager
            val installed = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            val signerHashes = BackupIntegrity.certificateFingerprints(
                installed.signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
            )
            if (signerHashes.isEmpty() || installed.longVersionCode < 0L) return null

            val records = ArrayList<BackupIntegrity.ApkRecord>(apks.count)
            val names = HashSet<String>()
            for (index in 0 until apks.count) {
                val name = if (index == 0) "base.apk" else apks.name(index)
                if (!name.matches(APK_NAME) || !names.add(name)) return null
                val expected = apks.size(index)
                val copied = File(staged, name)
                val bytes = apks.open(index)?.use { input -> copied.outputStream().use { input.copyTo(it) } } ?: return null
                // A short read means the copy stopped early; never archive a different app's bytes.
                if (bytes != expected || copied.length() != expected) return null
                val archived = pm.getPackageArchiveInfo(copied.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES) ?: return null
                val archivedSigners = BackupIntegrity.certificateFingerprints(
                    archived.signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
                )
                if (archived.packageName != pkg || archived.longVersionCode != installed.longVersionCode ||
                    archivedSigners != signerHashes) return null
                records += BackupIntegrity.ApkRecord(name, copied.length(), BackupIntegrity.sha256(copied))
            }
            if ("base.apk" !in names) return null
            icon?.let { b -> ignoringFailure { File(staged, ICON).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } }
            val metadata = BackupIntegrity.metadata(pkg, label, app.uid, System.currentTimeMillis(),
                installed.longVersionCode, signerHashes, records)
            val manifest = metadata.toString()
            File(staged, META).writeText(manifest)
            stagedIdentity.writeText(manifest)
            if (dir.exists() && !move(dir, previous)) return null
            if (previous.exists()) {
                // Keep the identity the old backup was committed with so a failed new backup can
                // still be recognized and rolled back after the new identity is committed.
                val oldIdentity = trustedIdentity.takeIf { it.isFile }?.readText(Charsets.UTF_8) ?: return null
                File(identities, "$PREVIOUS$pkg.json").writeText(oldIdentity)
            }
            if (!move(staged, dir)) return null
            if (!replace(stagedIdentity, trustedIdentity)) {
                dir.deleteRecursively()
                if (previous.exists()) move(previous, dir)
                return null
            }
            identityCommitted = true
            read(dir, pkg)
        } catch (_: Exception) {
            null
        } finally {
            staged.deleteRecursively()
            stagedIdentity.delete()
            if (identityCommitted) {
                restorePrevious(base, pkg)
            } else if (previous.exists()) {
                dir.deleteRecursively()
                move(previous, dir)
            }
            if (!previous.exists()) File(identities, "$PREVIOUS$pkg.json").delete()
        }
    }

    /** Trusted restore manifest; intentionally not read from external/shared storage. */
    @Synchronized
    fun identity(pkg: String): String? {
        if (!Management.isPackageName(pkg)) return null
        val file = File(identities, "$pkg.json")
        return runCatching {
            file.takeIf { it.isFile && it.length() in 1..(64 * 1024L) }?.readText(Charsets.UTF_8)
        }.getOrNull()
    }

    @Synchronized
    fun delete(pkg: String) {
        if (!Management.isPackageName(pkg)) return
        // Deleted by path, not through get(): a backup whose metadata no longer matches its identity
        // is hidden from list()/get() and would otherwise stay on disk with no way to remove it.
        root?.let { File(it, pkg).deleteRecursively() }
        root?.let { File(it, "$PREVIOUS$pkg").deleteRecursively() }
        File(identities, "$pkg.json").delete()
        File(identities, "$PREVIOUS$pkg.json").delete()
    }

    /** Restores the previous complete backup if the process died between the two renames. */
    private fun restorePrevious(base: File, pkg: String) {
        val dir = File(base, pkg)
        val previous = File(base, "$PREVIOUS$pkg")
        val previousIdentity = File(identities, "$PREVIOUS$pkg.json")
        val oldIdentity = previousIdentity.takeIf { it.isFile && it.length() in 1..(64 * 1024L) }
            ?.readText(Charsets.UTF_8)
        if (!previous.exists()) {
            previousIdentity.delete()
            return
        }
        val currentReadable = read(dir, pkg) != null
        // Without a saved previous identity (a crash before it was written, or a backup carried over
        // from an older build), the trusted identity still names the old backup when the new one
        // never committed, so it is accepted as the expected identity as well.
        val previousIdentityReadable = oldIdentity?.takeIf { read(previous, pkg, it) != null }
            ?: runCatching {
                File(identities, "$pkg.json").takeIf { it.isFile && it.length() in 1..(64 * 1024L) }
                    ?.let { trusted -> trusted.readText(Charsets.UTF_8).takeIf { read(previous, pkg, it) != null } }
            }.getOrNull()
        when {
            currentReadable -> {
                previous.deleteRecursively()
                previousIdentity.delete()
            }
            previousIdentityReadable != null -> {
                // The trusted identity may already point at the broken new backup; restore the old one.
                // The identity is written before the directory moves: if the write fails the old backup
                // stays where it is and the next attempt can still find it. A failed move or delete never
                // discards the previous backup; only a failed restore check does.
                val identityRestored = runCatching {
                    File(identities, "$pkg.json").writeText(previousIdentityReadable)
                }.isSuccess
                if (identityRestored && (!dir.exists() || dir.deleteRecursively()) && move(previous, dir)) {
                    previousIdentity.delete()
                }
            }
            else -> {
                previous.deleteRecursively()
                previousIdentity.delete()
            }
        }
    }

    /** The external metadata is only a transaction marker; the private copy is authoritative. */
    private fun matchesIdentity(dir: File, pkg: String, expectedIdentity: String? = null): Boolean = runCatching {
        val external = File(dir, META)
        val trusted = expectedIdentity ?: File(identities, "$pkg.json").takeIf { it.isFile }?.readText(Charsets.UTF_8)
        // Byte lengths, not String.length: the manifest carries the app label, which may be non-ASCII.
        val trustedBytes = trusted?.toByteArray(Charsets.UTF_8)?.size?.toLong()
        external.isFile && trustedBytes != null && trustedBytes in 1..(64 * 1024L) &&
            external.length() in 1..(64 * 1024L) && external.length() == trustedBytes &&
            external.readText(Charsets.UTF_8) == trusted
    }.getOrDefault(false)

    private fun move(from: File, to: File): Boolean = runCatching {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }.isSuccess

    private fun replace(from: File, to: File): Boolean = runCatching {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }.isSuccess

    private fun read(dir: File, pkg: String, expectedIdentity: String? = null): Backup? {
        if (!matchesIdentity(dir, pkg, expectedIdentity)) return null
        val metadata = File(dir, META)
        if (!metadata.isFile || metadata.length() !in 1..(64 * 1024L)) return null
        val meta = runCatching { JSONObject(metadata.readText(Charsets.UTF_8)) }.getOrNull() ?: return null
        val apks = dir.listFiles { f -> f.name.endsWith(".apk") }.orEmpty()
        if (apks.size !in 1..32 || apks.none { it.name == "base.apk" } || apks.any { !it.isFile || it.length() == 0L }) return null
        return Backup(dir.name, meta.optString("label", dir.name), meta.optInt("uid", -1), meta.optLong("t"), apks.sumOf { it.length() }, dir)
    }

    private companion object {
        const val PREVIOUS = ".previous-"
        const val META = "meta.json"
        const val ICON = "icon.png"
        val APK_NAME = Regex("[A-Za-z0-9._-]+\\.apk")
    }
}
