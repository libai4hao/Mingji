// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class BackupIntegrityTest {
    private lateinit var root: File
    private lateinit var backup: File
    private val packageName = "com.example.target"
    private val cert = byteArrayOf(1, 2, 3, 4)
    private val signer = BackupIntegrity.sha256(cert)
    private val versionCode = 42L
    private lateinit var trustedMetadata: String

    @Before fun setUp() {
        root = Files.createTempDirectory("mingji-backup-test").toFile()
        backup = File(root, packageName).apply { mkdirs() }
        writeApk("base.apk", "base-apk-content".toByteArray())
        writeApk("split_config.en.apk", "split-apk-content".toByteArray())
        trustedMetadata = writeMetadata()
    }

    @After fun tearDown() { root.deleteRecursively() }

    @Test fun acceptsExactPackageVersionSignerAndDigests() {
        val verified = verify()
        assertNotNull(verified)
        assertEquals(listOf("base.apk", "split_config.en.apk"), verified!!.apks.map { it.name })
        assertEquals(setOf("base.apk", "split_config.en.apk"), verified.records.keys)
        assertEquals(versionCode, verified.versionCode)
        assertEquals(setOf(signer), verified.signerSha256)
    }

    @Test fun rejectsChangedApkBytes() {
        File(backup, "base.apk").writeText("modified")
        assertNull(verify())
    }

    @Test fun externalSidecarIsNotTheTrustedIdentitySource() {
        File(backup, "meta.json").writeText(JSONObject().put("packageName", "com.attacker.app").toString())
        assertNotNull(verify())
    }

    @Test fun rejectsWrongApkPackageVersionAndSigner() {
        assertNull(BackupIntegrity.verify(backup, packageName, trustedMetadata) {
            BackupIntegrity.ApkIdentity("com.attacker.app", versionCode, listOf(signer))
        })
        assertNull(BackupIntegrity.verify(backup, packageName, trustedMetadata) {
            BackupIntegrity.ApkIdentity(packageName, versionCode + 1, listOf(signer))
        })
        assertNull(BackupIntegrity.verify(backup, packageName, trustedMetadata) {
            BackupIntegrity.ApkIdentity(packageName, versionCode, listOf(BackupIntegrity.sha256(byteArrayOf(9))))
        })
    }

    @Test fun rejectsLegacyMetadataWithoutSchemaAndIdentity() {
        trustedMetadata = JSONObject().put("label", "Old backup").toString()
        assertNull(verify())
    }

    @Test fun rejectsUnexpectedApkAndPathTraversal() {
        writeApk("extra.apk", "unexpected".toByteArray())
        assertNull(verify())

        trustedMetadata = JSONObject().put("schema", BackupIntegrity.SCHEMA)
                .put("packageName", packageName).put("versionCode", versionCode)
                .put("signerSha256", org.json.JSONArray(listOf(signer)))
                .put("apkFiles", org.json.JSONArray().put(JSONObject()
                    .put("name", "../outside.apk").put("size", 1).put("sha256", "0".repeat(64))))
                .toString()
        assertNull(verify())
    }

    @Test fun metadataContainsIdentityAndPerFileHashes() {
        val metadata = JSONObject(File(backup, "meta.json").readText())
        assertEquals(BackupIntegrity.SCHEMA, metadata.getInt("schema"))
        assertEquals(packageName, metadata.getString("packageName"))
        assertEquals(versionCode, metadata.getLong("versionCode"))
        assertEquals(signer, metadata.getJSONArray("signerSha256").getString(0))
        assertEquals(2, metadata.getJSONArray("apkFiles").length())
        assertTrue(metadata.getJSONArray("apkFiles").getJSONObject(0).getString("sha256").matches(Regex("[0-9a-f]{64}")))
        assertFalse(metadata.getString("label").isBlank())
    }

    private fun verify() = BackupIntegrity.verify(backup, packageName, trustedMetadata) {
        BackupIntegrity.ApkIdentity(packageName, versionCode, listOf(signer))
    }

    private fun writeApk(name: String, bytes: ByteArray) {
        File(backup, name).writeBytes(bytes)
    }

    private fun writeMetadata(): String {
        val records = backup.listFiles { file -> file.name.endsWith(".apk") }.orEmpty().map {
            BackupIntegrity.ApkRecord(it.name, it.length(), BackupIntegrity.sha256(it))
        }
        val metadata = BackupIntegrity.metadata(packageName, "Target", 12345, 1000, versionCode, listOf(signer), records).toString()
        File(backup, "meta.json").writeText(metadata)
        return metadata
    }
}
