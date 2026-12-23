// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.update

import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The update manifest is acted on only when its detached signature verifies against a key built into
 * the app; a mirror can therefore carry release.json safely, and a bad or missing signature is a
 * skipped source rather than a trusted one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManifestSignatureTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val repository = "libai4hao/Mingji"
    private val manifestUrl = "https://github.com/$repository/releases/latest/download/release.json"
    private val keyPair: KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val keys = listOf(ManifestKey("test-key", keyPair.public))

    private fun manifest(tag: String) = """
        {
          "tag": "$tag",
          "version_name": "${tag.removePrefix("v")}",
          "package": "${app.packageName}",
          "apk": "mingji-${tag.removePrefix("v")}.apk",
          "size_bytes": 800,
          "sha256": "${"a".repeat(64)}",
          "release_notes": {"en": "Notes", "zh": "说明"}
        }
    """.trimIndent()

    private fun sign(bytes: ByteArray, keyId: String = "test-key", privateKey: java.security.PrivateKey = keyPair.private): String =
        ManifestSignature.sign(bytes, privateKey, keyId)

    @Test
    fun theBuildShipsAUsableManifestKey() {
        val builtIn = ManifestSignature.builtIn(app)
        assertTrue(builtIn.isNotEmpty())
        assertTrue(builtIn.all { it.id.isNotBlank() })
    }

    @Test
    fun aValidSignatureFromATrustedKeyIsAccepted() {
        val bytes = manifest("v9.9.9").toByteArray(Charsets.UTF_8)
        assertTrue(ManifestSignature.verify(bytes, sign(bytes), keys))
    }

    @Test
    fun aChangedManifestUnknownKeyIdOrForeignKeyIsRejected() {
        val bytes = manifest("v9.9.9").toByteArray(Charsets.UTF_8)
        val signature = sign(bytes)
        assertFalse(ManifestSignature.verify(manifest("v9.9.8").toByteArray(Charsets.UTF_8), signature, keys))
        assertFalse(ManifestSignature.verify(bytes, sign(bytes, keyId = "other-key"), keys))
        val stranger = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        assertFalse(ManifestSignature.verify(bytes, sign(bytes, privateKey = stranger.private), keys))
    }

    @Test
    fun malformedSignatureTextIsRejected() {
        val bytes = manifest("v9.9.9").toByteArray(Charsets.UTF_8)
        val good = sign(bytes)
        val body = good.lines().filter { it.isNotBlank() }
        assertFalse(ManifestSignature.verify(bytes, "", keys))
        assertFalse(ManifestSignature.verify(bytes, body.drop(1).joinToString("\n"), keys))
        assertFalse(ManifestSignature.verify(bytes, "mingji-manifest-v2\n${body[1]}\n${body[2]}\n", keys))
        assertFalse(ManifestSignature.verify(bytes, "mingji-manifest-v1\n\n${body[2]}\n", keys))
        assertFalse(ManifestSignature.verify(bytes, "mingji-manifest-v1\n${body[1]}\nnot base64!\n", keys))
    }

    @Test
    fun checkAcceptsASignedManifestAndRejectsATamperedOne() = runBlocking {
        val body = manifest("v9.9.9")
        val bytes = body.toByteArray(Charsets.UTF_8)
        val valid = Updates(app, repository, mirrors = emptyList(), manifestKeys = keys, fetcher = FakeFetcher { url, _ ->
            when (url) {
                manifestUrl -> FakeConnection(200, bytes)
                "$manifestUrl.sig" -> FakeConnection(200, sign(bytes).toByteArray())
                else -> throw IOException("unexpected $url")
            }
        }, verifyDownloaded = { _, _ -> true })
        assertTrue(valid.check() is UpdateCheck.Available)
        val tampered = Updates(app, repository, mirrors = emptyList(), manifestKeys = keys, fetcher = FakeFetcher { url, _ ->
            when (url) {
                manifestUrl -> FakeConnection(200, manifest("v9.9.8").toByteArray(Charsets.UTF_8))
                "$manifestUrl.sig" -> FakeConnection(200, sign(bytes).toByteArray())
                else -> throw IOException("unexpected $url")
            }
        }, verifyDownloaded = { _, _ -> true })
        val rejected = tampered.check()
        assertTrue(rejected is UpdateCheck.Failed)
        assertTrue((rejected as UpdateCheck.Failed).reason.contains("signature rejected"))
    }

    @Test
    fun withoutATrustedKeyNoManifestIsAccepted() = runBlocking {
        val bytes = manifest("v9.9.9").toByteArray(Charsets.UTF_8)
        val updates = Updates(app, repository, mirrors = emptyList(), manifestKeys = emptyList(), fetcher = FakeFetcher { url, _ ->
            when (url) {
                manifestUrl -> FakeConnection(200, bytes)
                "$manifestUrl.sig" -> FakeConnection(200, sign(bytes).toByteArray())
                else -> throw IOException("unexpected $url")
            }
        }, verifyDownloaded = { _, _ -> true })
        assertTrue(updates.check() is UpdateCheck.Failed)
    }

    @Test
    fun aSignedMirrorManifestIsUsedWhenGithubIsUnreachable() = runBlocking {
        val mirrorManifest = "https://mirror.example/release.json"
        val mirror = Mirror("mirror", "direct", mirrorManifest, "https://mirror.example/mingji-9.9.9.apk", "")
        val bytes = manifest("v9.9.9").toByteArray(Charsets.UTF_8)
        val opened = mutableListOf<String>()
        val updates = Updates(app, repository, mirrors = listOf(mirror), manifestKeys = keys, fetcher = FakeFetcher { url, _ ->
            opened += url
            when (url) {
                mirrorManifest -> FakeConnection(200, bytes)
                "$mirrorManifest.sig" -> FakeConnection(200, sign(bytes).toByteArray())
                else -> throw IOException("offline $url")
            }
        }, verifyDownloaded = { _, _ -> true })
        assertTrue(updates.check() is UpdateCheck.Available)
        assertEquals(mirrorManifest, opened.first())
    }

    @Test
    fun anUnsignedMirrorManifestIsSkippedAndGithubStillServes() = runBlocking {
        val mirrorManifest = "https://mirror.example/release.json"
        val mirror = Mirror("mirror", "direct", mirrorManifest, "https://mirror.example/mingji-9.9.9.apk", "")
        val bytes = manifest("v9.9.8").toByteArray(Charsets.UTF_8)
        val githubBody = manifest("v9.9.9").toByteArray(Charsets.UTF_8)
        val opened = mutableListOf<String>()
        val updates = Updates(app, repository, mirrors = listOf(mirror), manifestKeys = keys, fetcher = FakeFetcher { url, _ ->
            opened += url
            when (url) {
                mirrorManifest -> FakeConnection(200, bytes)
                "$mirrorManifest.sig" -> FakeConnection(404, ByteArray(0))
                manifestUrl -> FakeConnection(200, githubBody)
                "$manifestUrl.sig" -> FakeConnection(200, sign(githubBody).toByteArray())
                else -> throw IOException("unexpected $url")
            }
        }, verifyDownloaded = { _, _ -> true })
        val check = updates.check()
        assertTrue(check is UpdateCheck.Available)
        assertEquals("v9.9.9", (check as UpdateCheck.Available).release.tag)
        assertTrue(opened.indexOf(mirrorManifest) < opened.indexOf(manifestUrl))
    }

    private class FakeFetcher(private val handler: (String, Long) -> UpdateConnection) : UpdateFetcher {
        override fun open(url: String, readMs: Int, rangeStart: Long, connectMs: Int): UpdateConnection = handler(url, rangeStart)
    }

    private class FakeConnection(
        override val responseCode: Int,
        private val body: ByteArray,
        override val isHttps: Boolean = true
    ) : UpdateConnection {
        override fun header(name: String): String? = null
        override fun inputStream() = ByteArrayInputStream(body)
        override fun disconnect() = Unit
    }
}