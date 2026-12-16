// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * On-disk identity for an APK backup. The app writes this before removing a package; the probe
 * verifies it again immediately before creating an install session.
 */
object BackupIntegrity {
    const val SCHEMA = 2
    private const val MAX_META_BYTES = 64 * 1024L
    private const val MAX_APK_FILES = 32
    private const val MAX_APK_BYTES = 1024L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
    private val packageNamePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
    private val apkNamePattern = Regex("[A-Za-z0-9._-]+\\.apk")

    data class ApkIdentity(val packageName: String, val versionCode: Long, val signerSha256: List<String>)
    data class ApkRecord(val name: String, val size: Long, val sha256: String)

    /**
     * What a verified backup asserts: the manifest the caller must trust, the APK files to install
     * (base first) and the identity every one of them was checked against.
     */
    data class Verified(
        val apks: List<File>,
        val records: Map<String, ApkRecord>,
        val versionCode: Long,
        val signerSha256: Set<String>
    )

    fun hex(bytes: ByteArray): String = bytes.toHex()

    fun certificateFingerprints(certificates: Collection<ByteArray>): List<String> =
        certificates.map(::sha256).distinct().sorted()

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().toHex()
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    fun metadata(
        packageName: String,
        label: String,
        uid: Int,
        timestamp: Long,
        versionCode: Long,
        signerSha256: List<String>,
        apkRecords: List<ApkRecord>
    ): JSONObject {
        require(packageNamePattern.matches(packageName)) { "invalid backup package name" }
        require(versionCode >= 0) { "invalid backup version" }
        require(signerSha256.isNotEmpty() && signerSha256.distinct().all { it.matches(Regex("[0-9a-f]{64}")) }) {
            "missing or invalid backup signing identity"
        }
        require(apkRecords.size in 1..MAX_APK_FILES && apkRecords.any { it.name == "base.apk" } &&
            apkRecords.map { it.name }.distinct().size == apkRecords.size) {
            "invalid backup APK set"
        }
        require(apkRecords.all { it.size in 1..MAX_APK_BYTES && it.name.matches(apkNamePattern) &&
            it.sha256.matches(Regex("[0-9a-f]{64}")) } && apkRecords.sumOf { it.size } <= MAX_TOTAL_BYTES) {
            "invalid backup APK record"
        }
        val files = JSONArray()
        apkRecords.forEach { record ->
            require(apkNamePattern.matches(record.name) && record.size > 0 && record.sha256.matches(Regex("[0-9a-f]{64}")))
            files.put(JSONObject().put("name", record.name).put("size", record.size).put("sha256", record.sha256))
        }
        return JSONObject()
            .put("schema", SCHEMA)
            .put("packageName", packageName)
            .put("label", label)
            .put("uid", uid)
            .put("t", timestamp)
            .put("versionCode", versionCode)
            .put("signerSha256", JSONArray(signerSha256.distinct().sorted()))
            .put("apkFiles", files)
    }

    /** Returns the verified APKs and identity, or null for any missing/mismatched evidence. */
    fun verify(
        directory: File,
        expectedPackage: String,
        trustedMetadata: String,
        inspect: (File) -> ApkIdentity?
    ): Verified? = runCatching {
        require(packageNamePattern.matches(expectedPackage))
        val dir = directory.canonicalFile
        require(dir.isDirectory)
        require(trustedMetadata.toByteArray(Charsets.UTF_8).size in 1..MAX_META_BYTES) { "missing trusted backup identity" }
        // This document is stored in the app's private files directory and passed over the
        // owner-checked Binder call. Do not trust the copy beside the externally readable APKs.
        val meta = JSONObject(trustedMetadata)
        require(meta.optInt("schema", -1) == SCHEMA) { "unsupported backup metadata" }
        require(meta.optString("packageName") == expectedPackage) { "backup package mismatch" }
        val versionCode = meta.optLong("versionCode", -1L)
        require(versionCode >= 0L) { "missing backup version" }
        val signers = meta.optJSONArray("signerSha256") ?: error("missing backup signer")
        val expectedSigners = (0 until signers.length()).map { signers.getString(it) }.toSet()
        require(expectedSigners.isNotEmpty() && expectedSigners.all { it.matches(Regex("[0-9a-f]{64}")) }) {
            "invalid backup signer"
        }

        val entries = meta.optJSONArray("apkFiles") ?: error("missing APK manifest")
        require(entries.length() in 1..MAX_APK_FILES) { "invalid APK manifest" }
        val expectedRecords = LinkedHashMap<String, ApkRecord>()
        var totalBytes = 0L
        for (index in 0 until entries.length()) {
            val entry = entries.getJSONObject(index)
            val name = entry.getString("name")
            val size = entry.getLong("size")
            val hash = entry.getString("sha256")
            require(apkNamePattern.matches(name) && name !in expectedRecords) { "invalid APK filename" }
            require(size in 1..MAX_APK_BYTES && hash.matches(Regex("[0-9a-f]{64}"))) { "invalid APK record" }
            totalBytes = Math.addExact(totalBytes, size)
            require(totalBytes <= MAX_TOTAL_BYTES) { "backup APK set is too large" }
            expectedRecords[name] = ApkRecord(name, size, hash)
        }
        require("base.apk" in expectedRecords) { "backup has no base APK" }

        val listedApks = dir.listFiles().orEmpty().filter { it.name.endsWith(".apk", ignoreCase = true) }
        require(listedApks.all { it.isFile } && listedApks.map { it.name }.toSet() == expectedRecords.keys) {
            "backup APK files do not match manifest"
        }

        val verified = expectedRecords.values.map { record ->
            val file = File(dir, record.name).canonicalFile
            require(file.parentFile == dir && file.isFile && file.length() == record.size) {
                "backup APK size or path mismatch: ${record.name}"
            }
            require(sha256(file) == record.sha256) { "backup APK digest mismatch: ${record.name}" }
            val identity = inspect(file) ?: error("cannot inspect backup APK: ${record.name}")
            require(identity.packageName == expectedPackage) { "backup APK package mismatch: ${record.name}" }
            require(identity.versionCode == versionCode) { "backup APK version mismatch: ${record.name}" }
            require(identity.signerSha256.toSet() == expectedSigners) { "backup APK signer mismatch: ${record.name}" }
            file
        }
        val files = verified.sortedWith(compareBy<File> { if (it.name == "base.apk") 0 else 1 }.thenBy { it.name })
        Verified(files, expectedRecords, versionCode, expectedSigners)
    }.getOrNull()

    private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
}
