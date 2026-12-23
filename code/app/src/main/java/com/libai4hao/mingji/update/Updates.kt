// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.update

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.libai4hao.mingji.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest

/**
 * A newer release, as its release.json describes it: the APK to fetch, its exact size and SHA-256,
 * and its notes in English and Simplified Chinese.
 */
data class ReleaseInfo(
    val tag: String,
    val versionName: String,
    val apkUrl: String,
    val apkName: String,
    val sizeBytes: Long,
    val sha256: String,
    val notes: Map<String, String>
) {
    /** The notes in the app's language: Chinese for any zh locale, English otherwise. */
    fun notesFor(languageTag: String): String =
        notes[if (languageTag.substringBefore('-').equals("zh", ignoreCase = true)) "zh" else "en"].orEmpty().trim()
}

/** What checking found. */
sealed interface UpdateCheck {
    /** No repository is configured in this build, so nothing is ever asked. */
    data object Disabled : UpdateCheck
    data class UpToDate(val version: String) : UpdateCheck
    data class Available(val release: ReleaseInfo) : UpdateCheck
    /** The repository has no release yet. */
    data object NoRelease : UpdateCheck
    data class Failed(val reason: String) : UpdateCheck
}

/**
 * The newest of the releases read from several manifest sources. Each pair carries the source's
 * manifest body so the caller can cache exactly the one it selected. Null means no source answered.
 */
internal fun pickNewestRelease(candidates: List<Pair<String, ReleaseInfo>>): Pair<String, ReleaseInfo>? =
    candidates.reduceOrNull { best, candidate ->
        if (VersionComparator.isNewer(candidate.second.tag, best.second.tag)) candidate else best
    }

/**
 * The manifest to act on: a fresh one older than the one already cached (a stale CDN copy, or the only
 * source that answered) must not replace it, or a known newer release would drop out of sight.
 */
internal fun keepNewerManifest(
    fresh: Pair<String, ReleaseInfo>, cached: Pair<String, ReleaseInfo>?
): Pair<String, ReleaseInfo> =
    if (cached != null && VersionComparator.isNewer(cached.second.tag, fresh.second.tag)) cached else fresh

/** Reads at most [limit] bytes; a longer body is refused rather than held in memory. */
internal fun readBoundedBytes(input: java.io.InputStream, limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        if (out.size() + n > limit) throw IOException("body larger than $limit bytes")
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

/** Reads at most [limit] bytes as UTF-8 text; a longer body is refused rather than held in memory. */
internal fun readBounded(input: java.io.InputStream, limit: Int): String =
    readBoundedBytes(input, limit).toString(Charsets.UTF_8)

/** Stale files in the update directory: everything but the file being resumed. */
internal fun staleUpdateFiles(files: List<File>, target: File): List<File> = files.filter { it != target }

/**
 * Whole-file gate: size, SHA-256 and the injected upgrade check must all pass. [isUpgrade] is injected
 * so the gate can be tested without PackageManager.
 */
internal fun verifyDownload(file: File, info: ReleaseInfo, isUpgrade: (File) -> Boolean): Boolean {
    if (file.length() != info.sizeBytes) return false
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    val hex = digest.digest().joinToString("") { "%02x".format(it) }
    return hex == info.sha256 && isUpgrade(file)
}

/**
 * The release manifest, checked before anything in it is trusted: the tag is v + the version, the
 * package is this app, the APK is an asset of this repository's release, and size, digest and both
 * languages' notes are present. Anything else is rejected as a whole.
 */
object ReleaseManifest {
    private val SHA256 = Regex("[a-fA-F0-9]{64}")
    private val ASSET = Regex("[A-Za-z0-9._-]+\\.apk")

    fun parse(json: String, repository: String, packageName: String, currentVersion: String): ReleaseInfo {
        val o = JSONObject(json)
        val tag = o.getString("tag")
        val version = o.getString("version_name")
        val apk = o.getString("apk")
        val size = o.getLong("size_bytes")
        val sha = o.getString("sha256")
        val notesObject = o.getJSONObject("release_notes")
        val notes = listOf("en", "zh").associateWith { notesObject.optString(it) }
        require(VersionComparator.isValid(currentVersion) && VersionComparator.isValid(version)) { "invalid version" }
        require(version == version.trim().removePrefix("v").removePrefix("V") && tag == "v$version") { "tag does not match version" }
        require(o.getString("package") == packageName) { "release is for another package" }
        require(ASSET.matches(apk) && size > 0 && SHA256.matches(sha)) { "invalid APK asset, size or digest" }
        require(notes.values.none { it.isBlank() }) { "release notes missing a language" }
        return ReleaseInfo(tag, version, "https://github.com/$repository/releases/download/$tag/$apk", apk, size, sha.lowercase(), notes)
    }
}

/** One open response to an update request: what the check and the download need to read it. */
interface UpdateConnection {
    val responseCode: Int
    /** Whether the response that actually arrived (after redirects) is still HTTPS. */
    val isHttps: Boolean
    fun header(name: String): String?
    fun inputStream(): java.io.InputStream
    fun disconnect()
}

/** Opens update requests; tests substitute a fake to drive check and download without a network. */
interface UpdateFetcher {
    fun open(url: String, readMs: Int, rangeStart: Long, connectMs: Int): UpdateConnection
}

/** HTTPS only, following GitHub's redirect to its download host; identifies only as the app. */
internal object HttpUpdateFetcher : UpdateFetcher {
    override fun open(url: String, readMs: Int, rangeStart: Long, connectMs: Int): UpdateConnection {
        require(url.startsWith("https://")) { "updates are fetched over HTTPS only" }
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectMs
            readTimeout = readMs
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("User-Agent", "Mingji-AppUpdate/${BuildConfig.VERSION_NAME}")
            if (rangeStart > 0L) setRequestProperty("Range", "bytes=$rangeStart-")
        }
        return object : UpdateConnection {
            override val responseCode: Int get() = connection.responseCode
            override val isHttps: Boolean get() = connection.url.protocol == "https"
            override fun header(name: String): String? = connection.getHeaderField(name)
            override fun inputStream(): java.io.InputStream = connection.inputStream
            override fun disconnect() = connection.disconnect()
        }
    }
}

/**
 * Checks for, downloads and installs a newer release. A check reads one file, release.json, published
 * with each GitHub release (never GitHub's API): when the user asks, and on opening the app at most
 * every six hours unless turned off. The APK comes from the same release, is downloaded only when the
 * user chooses to, and is installed only if its size, digest, package and signing key match.
 */
class Updates(
    private val context: Context,
    private val repository: String = BuildConfig.REPOSITORY,
    private val mirrors: List<Mirror>? = null,
    /** Tests supply their own keys; a build trusts the public keys shipped in its assets. */
    private val manifestKeys: List<ManifestKey>? = null,
    private val fetcher: UpdateFetcher = HttpUpdateFetcher,
    /** Tests substitute the whole-file gate so no signed APK is needed. */
    private val verifyDownloaded: ((File, ReleaseInfo) -> Boolean)? = null
) {
    private fun acceptsDownload(apk: File, release: ReleaseInfo): Boolean =
        verifyDownloaded?.invoke(apk, release) ?: verifyDownload(apk, release, ::isUpgradeOfThisApp)
    /** Read on first use: the list is a small asset, and a build without one falls back to GitHub. */
    private val configured by lazy { mirrors ?: Mirrors.builtIn(context) }
    /** The keys a manifest signature must verify against; an empty list means no manifest is trusted. */
    private val trustedKeys: List<ManifestKey> by lazy { manifestKeys ?: ManifestSignature.builtIn(context) }
    /** Off when no repository is named: nothing then publishes a manifest this build would trust. */
    val enabled: Boolean get() = repository.isNotBlank()
    val currentVersion: String get() = BuildConfig.VERSION_NAME
    private val updateDir get() = File(context.cacheDir, "updates")
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    /** Checking on its own, at most every few hours, when the app is opened; on unless turned off. */
    var autoCheck: Boolean
        get() = prefs.getBoolean(KEY_AUTO, true)
        set(value) { prefs.edit().putBoolean(KEY_AUTO, value).apply() }

    /** The newer release the last check found, still newer than this app; null when there is none. */
    fun cached(): ReleaseInfo? = prefs.getString(KEY_MANIFEST, null)?.let { body ->
        runCatching { ReleaseManifest.parse(body, repository, context.packageName, currentVersion) }.getOrNull()
            ?.takeIf { VersionComparator.isNewer(it.tag, currentVersion) }
    }

    /**
     * Where a person can fetch this app by hand: the pages the last manifest named, with this build's
     * own list filling in a platform the manifest does not name yet. Read from the cached manifest
     * rather than from an [UpdateCheck.Available], because the pages belong to the published release
     * as much as to a newer one: an app already up to date still has to say where it can be fetched.
     * A new package gets a new share link, and only the manifest published with it knows the address.
     */
    fun pages(): List<DownloadPage> {
        val published = prefs.getString(KEY_MANIFEST, null)?.let { Mirrors.parseReleasePages(it) }.orEmpty()
        return Mirrors.merge(published, Mirrors.pages(context))
    }

    /**
     * The check made when the app is opened: none when turned off or when the last one was recent,
     * in which case its finding stands. One small file, so GitHub's limits are never near.
     */
    suspend fun checkIfDue(): ReleaseInfo? {
        if (!enabled || !autoCheck) return null
        if (System.currentTimeMillis() - prefs.getLong(KEY_CHECKED_AT, 0L) in 0 until AUTO_INTERVAL_MS) return cached()
        return (check() as? UpdateCheck.Available)?.release
    }

    /** Whether the release [version] was already shown on opening the app; it is offered there once. */
    fun announced(version: String) = prefs.getString(KEY_ANNOUNCED, null) == version
    fun markAnnounced(version: String) { prefs.edit().putString(KEY_ANNOUNCED, version).apply() }

    suspend fun check(): UpdateCheck = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext UpdateCheck.Disabled
        val candidates = mutableListOf<Pair<String, ReleaseInfo>>()
        var lastError: Exception? = null
        // One budget for the whole check, shared out over the sources still to come: a source that
        // hangs must not eat the time the next one needs, and the last source is always asked.
        val sources = manifestSources()
        val deadline = System.currentTimeMillis() + READ_MANIFEST_MS
        for ((index, url) in sources.withIndex()) {
            val left = deadline - System.currentTimeMillis()
            if (left < 1) {
                lastError = SocketTimeoutException("update check ran out of time")
                break
            }
            val share = (left / (sources.size - index)).toInt()
            try {
                val manifestBudget = (share / 2).coerceAtLeast(1)
                val bytes = readManifest(url, manifestBudget)
                val signature = readSignature("$url.sig", (share - manifestBudget).coerceAtLeast(1))
                if (!ManifestSignature.verify(bytes, signature, trustedKeys)) {
                    throw ManifestUnsigned(url)
                }
                val body = bytes.toString(Charsets.UTF_8)
                candidates += body to ReleaseManifest.parse(body, repository, context.packageName, currentVersion)
            } catch (e: ManifestMissing) {
                // This source has no release at all; the next one is tried before giving up.
                continue
            } catch (e: Exception) {
                android.util.Log.w(TAG, "update check failed at $url: ${e.javaClass.simpleName}: ${e.message}")
                lastError = e
            }
        }
        val picked = pickNewestRelease(candidates)
        if (picked == null) {
            return@withContext if (lastError != null) {
                UpdateCheck.Failed(lastError.message ?: lastError.javaClass.simpleName)
            } else {
                // Every source said there is no release: drop what was cached and remember the check.
                prefs.edit().remove(KEY_MANIFEST).putLong(KEY_CHECKED_AT, System.currentTimeMillis()).apply()
                UpdateCheck.NoRelease
            }
        }
        val cachedPair = prefs.getString(KEY_MANIFEST, null)?.let { old ->
            runCatching { old to ReleaseManifest.parse(old, repository, context.packageName, currentVersion) }.getOrNull()
        }
        val (body, release) = keepNewerManifest(picked, cachedPair)
        prefs.edit().putString(KEY_MANIFEST, body).putLong(KEY_CHECKED_AT, System.currentTimeMillis()).apply()
        val newer = VersionComparator.isNewer(release.tag, currentVersion)
        UpdateNotice.available.value = release.takeIf { newer }
        return@withContext if (newer) UpdateCheck.Available(release) else UpdateCheck.UpToDate(currentVersion)
    }

    /**
     * The manifest sources: this repository's own release, and any direct mirror that names a
     * manifest of its own. Every one of them is trusted only after its detached signature verifies
     * against a key built into the app, so a mirror can carry the manifest safely when GitHub is
     * unreachable; a source whose signature is missing or wrong is skipped and the next one asked.
     */
    private fun manifestSources(): List<String> {
        if (repository.isBlank()) return emptyList()
        return buildList {
            configured.forEach { mirror ->
                if (mirror.provider == "direct" && mirror.manifest.startsWith("https://")) add(mirror.manifest)
            }
            add(githubManifest)
        }.distinct()
    }

    private val githubManifest get() = "https://github.com/$repository/releases/latest/download/release.json"

    /** Reads one manifest's exact bytes, saying plainly whether the source has no release or could not be read. */
    private fun readManifest(url: String, timeoutMs: Int): ByteArray {
        val c = fetcher.open(url, timeoutMs, 0L, timeoutMs)
        try {
            val code = c.responseCode
            requireHttps(c)
            return when {
                code == HttpURLConnection.HTTP_NOT_FOUND -> throw ManifestMissing(url)
                code in 200..299 -> c.inputStream().use { readBoundedBytes(it, MAX_MANIFEST_BYTES) }
                else -> throw IOException("HTTP $code")
            }
        } finally {
            c.disconnect()
        }
    }

    /** Reads the detached signature published beside a manifest; a missing one is a failure of that source. */
    private fun readSignature(url: String, timeoutMs: Int): String {
        val c = fetcher.open(url, timeoutMs, 0L, timeoutMs)
        try {
            val code = c.responseCode
            requireHttps(c)
            return when {
                code in 200..299 -> c.inputStream().use { readBounded(it, MAX_SIGNATURE_BYTES) }
                else -> throw IOException("HTTP $code for signature")
            }
        } finally {
            c.disconnect()
        }
    }

    /**
     * Fetches [release]'s APK, reporting bytes received of the expected total, and returns it once its
     * size, SHA-256, package and signing key are those expected; null and nothing kept otherwise. A
     * connection that drops keeps what arrived so the next attempt resumes with a Range request;
     * bytes are never trusted until the whole file matches the manifest.
     */
    suspend fun download(release: ReleaseInfo, onProgress: (Long, Long) -> Unit): File? = withContext(Dispatchers.IO) {
        if (!updateDir.isDirectory && !updateDir.mkdirs()) return@withContext null
        val target = File(updateDir, release.apkName)
        staleUpdateFiles(updateDir.listFiles().orEmpty().toList(), target).forEach { it.delete() }
        for (url in apkSources(release)) {
            repeat(3) { attempt ->
                val ok = runCatching { fetchInto(url, release, target, onProgress) }.getOrDefault(false)
                if (ok) return@withContext target
                if (target.length() > release.sizeBytes) target.delete()
                if (attempt < 2) kotlinx.coroutines.delay(1_000L * (attempt + 1))
            }
        }
        target.delete()
        null
    }

    private fun fetchInto(url: String, release: ReleaseInfo, target: File,
                          onProgress: (Long, Long) -> Unit): Boolean {
        var existing = if (target.isFile) target.length() else 0L
        if (existing > release.sizeBytes) { target.delete(); existing = 0L }
        if (existing == release.sizeBytes) {
            if (acceptsDownload(target, release)) return true
            target.delete(); existing = 0L
        }
        val connection = fetcher.open(url, READ_FILE_MS, existing, CONNECT_MS)
        try {
            val code = connection.responseCode
            requireHttps(connection)
            val append = when (code) {
                HttpURLConnection.HTTP_PARTIAL -> {
                    val start = contentRangeStart(connection.header("Content-Range"))
                    if (existing == 0L || start != existing) {
                        target.delete()
                        throw IOException("unexpected Content-Range")
                    }
                    true
                }
                HttpURLConnection.HTTP_OK -> { target.delete(); existing = 0L; false }
                416 -> { target.delete(); throw IOException("HTTP 416") }
                else -> throw IOException("HTTP $code")
            }
            var received = existing
            onProgress(received, release.sizeBytes)
            connection.inputStream().use { input ->
                FileOutputStream(target, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        received += n
                        if (received > release.sizeBytes) {
                            output.close()
                            target.delete()
                            throw IOException("larger than the release says")
                        }
                        output.write(buffer, 0, n)
                        onProgress(received, release.sizeBytes)
                    }
                }
            }
            // A connection that ends early leaves the part on disk so the next attempt can resume.
            if (received < release.sizeBytes || target.length() != release.sizeBytes) {
                throw IOException("download ended at $received of ${release.sizeBytes} bytes")
            }
        } finally {
            connection.disconnect()
        }
        val ok = acceptsDownload(target, release)
        if (!ok) target.delete()
        return ok
    }

    /** The APK URLs, in the order the configuration puts them, with the release's own last. */
    private fun apkSources(release: ReleaseInfo): List<String> = buildList {
        configured.forEach { mirror ->
            when (mirror.provider) {
                "github" -> if (repository.isNotBlank()) add(release.apkUrl)
                "direct" -> if (mirror.hasApk) add(mirror.apk)
                else -> Unit
            }
        }
        add(release.apkUrl)
    }.distinct()

    /** The system lets this app open the installer only once the user has allowed it. */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun allowInstallIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Checks [apk] against [release] before handing it to the system installer. */
    fun install(apk: File, release: ReleaseInfo): Boolean = runCatching {
        if (!acceptsDownload(apk, release)) return false
        if (!isUpgradeOfThisApp(apk)) return false
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        // ClipData carries the same read grant on installers that hand the file to a second stage.
        intent.clipData = ClipData.newRawUri(apk.name, uri)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    /** Same package, a higher version, installable here, and signed by exactly the installed app's keys. */
    private fun isUpgradeOfThisApp(apk: File): Boolean = runCatching {
        val pm = context.packageManager
        val candidate = pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES) ?: return false
        if (candidate.packageName != context.packageName) return false
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val minSdk = candidate.applicationInfo?.minSdkVersion ?: return false
        if (candidate.longVersionCode <= installed.longVersionCode || minSdk > android.os.Build.VERSION.SDK_INT ||
            !VersionComparator.isNewer(candidate.versionName.orEmpty(), installed.versionName.orEmpty())) return false
        sameSigners(installed.signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty(),
            candidate.signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty())
    }.getOrDefault(false)

    /**
     * Checks the scheme again once the response is in. HttpURLConnection does not itself follow a
     * redirect that changes protocol, but an HTTP client is free to (and another implementation or a
     * test connection may), so the URL asked for is not enough to keep the fetch encrypted.
     */
    private fun requireHttps(connection: UpdateConnection) {
        if (!connection.isHttps) throw IOException("updates are fetched over HTTPS only")
    }

    private companion object {
        const val TAG = "Updates"
        const val KEY_AUTO = "auto_check"
        const val KEY_MANIFEST = "manifest"
        const val KEY_CHECKED_AT = "checked_at"
        const val KEY_ANNOUNCED = "announced"
        const val AUTO_INTERVAL_MS = 6 * 60 * 60 * 1000L
        const val CONNECT_MS = 8_000
        const val READ_MANIFEST_MS = 12_000
        /** A release manifest is a few kilobytes; anything near this is not one. */
        const val MAX_MANIFEST_BYTES = 256 * 1024
        /** A signature file is three short lines. */
        const val MAX_SIGNATURE_BYTES = 4 * 1024
        const val READ_FILE_MS = 45_000
    }
}

/** A source that answered, and holds no release at all: not an error, just nothing there yet. */
internal class ManifestMissing(url: String) : IOException("no release at $url")

/** A manifest whose signature is missing, malformed, made by an unknown key, or does not match its bytes. */
internal class ManifestUnsigned(url: String) : IOException("manifest signature rejected at $url")

/** The first byte position of a 206 Content-Range header, or null when it is not a usable range. */
internal fun contentRangeStart(header: String?): Long? {
    val match = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""").matchEntire(header?.trim().orEmpty()) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    return start.takeIf { end >= it }
}

/** The candidate is signed by exactly the installed app's signers, no more and no fewer. */
internal fun sameSigners(installed: List<ByteArray>, candidate: List<ByteArray>): Boolean =
    installed.isNotEmpty() && installed.size == candidate.size &&
        installed.all { expected -> candidate.any { it.contentEquals(expected) } } &&
        candidate.all { actual -> installed.any { it.contentEquals(actual) } }

/** The newer release found, for the whole app: the Settings tab and its About row mark it. */
object UpdateNotice {
    val available = MutableStateFlow<ReleaseInfo?>(null)
}
