// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.update

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.KeyPair
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The update flow end to end with a fake network: check reads and caches a manifest, and a download
 * whose first response stops halfway resumes from the exact byte already on disk with a Range request.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val repository = "libai4hao/Mingji"
    private val manifestUrl = "https://github.com/$repository/releases/latest/download/release.json"
    private val manifestSigUrl = "$manifestUrl.sig"
    private val keyPair: KeyPair =
        java.security.KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val keys = listOf(ManifestKey("test-key", keyPair.public))
    private fun signatureFor(body: String): String =
        ManifestSignature.sign(body.toByteArray(Charsets.UTF_8), keyPair.private, "test-key")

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

    private fun updates(fetcher: UpdateFetcher) = Updates(
        app, repository, mirrors = emptyList(), manifestKeys = keys, fetcher = fetcher,
        verifyDownloaded = { file, release -> verifyDownload(file, release) { true } }
    )

    @Test
    fun checkReadsTheManifestAndOffersTheNewerRelease() = runBlocking {
        val body = manifest("v9.9.9")
        val fetcher = FakeFetcher { url, _ ->
            when (url) {
                manifestUrl -> FakeConnection(200, body.toByteArray())
                manifestSigUrl -> FakeConnection(200, signatureFor(body).toByteArray())
                else -> throw IOException("unexpected $url")
            }
        }
        val updates = updates(fetcher)
        val check = updates.check()
        assertTrue(check is UpdateCheck.Available)
        val release = (check as UpdateCheck.Available).release
        assertEquals("v9.9.9", release.tag)
        assertEquals("9.9.9", release.versionName)
        assertEquals("v9.9.9", updates.cached()?.tag)
    }

    @Test
    fun aDownloadCutHalfwayResumesWithTheRangeItAlreadyHas() = runBlocking {
        val payload = ByteArray(800) { (it % 251).toByte() }
        val half = 320
        val apkUrl = "https://github.com/$repository/releases/download/v9.9.9/mingji-9.9.9.apk"
        val release = ReleaseInfo(
            tag = "v9.9.9", versionName = "9.9.9", apkUrl = apkUrl, apkName = "mingji-9.9.9.apk",
            sizeBytes = payload.size.toLong(), sha256 = sha256(payload), notes = mapOf("en" to "n", "zh" to "说")
        )
        val fetcher = FakeFetcher { url, range ->
            if (url != apkUrl) throw IOException("unexpected $url")
            if (range == 0L) FakeConnection(200, payload.copyOfRange(0, half))
            else FakeConnection(206, payload.copyOfRange(range.toInt(), payload.size),
                mapOf("Content-Range" to "bytes $range-${payload.size - 1}/${payload.size}"))
        }
        val progress = mutableListOf<Long>()
        val file = updates(fetcher).download(release) { received, _ -> progress += received }
        assertNotNull(file)
        assertArrayEquals(payload, File(file!!.path).readBytes())
        assertEquals(listOf(0L, half.toLong()), fetcher.ranges)
        assertEquals(payload.size.toLong(), progress.last())
    }

    @Test
    fun aDirectMirrorSuppliesThePackageButNotTheReleaseNotes() = runBlocking {
        val payload = ByteArray(800) { (it % 251).toByte() }
        val mirror = Mirror("direct", "direct", "https://mirror.example/release.json", "https://mirror.example/mingji-9.9.9.apk", "")
        val opened = mutableListOf<String>()
        val body = manifest("v9.9.9")
        val fetcher = FakeFetcher { url, _ ->
            opened += url
            when (url) {
                manifestUrl -> FakeConnection(200, body.toByteArray())
                manifestSigUrl -> FakeConnection(200, signatureFor(body).toByteArray())
                mirror.manifest -> FakeConnection(404, ByteArray(0))
                mirror.apk -> FakeConnection(200, payload)
                else -> throw IOException("unexpected $url")
            }
        }
        val updates = Updates(app, repository, mirrors = listOf(mirror), manifestKeys = keys, fetcher = fetcher,
            verifyDownloaded = { _, _ -> true })
        val check = updates.check() as UpdateCheck.Available
        assertEquals(listOf(mirror.manifest, manifestUrl, manifestSigUrl), opened)
        val file = updates.download(check.release) { _, _ -> }
        assertNotNull(file)
        assertEquals(listOf(mirror.manifest, manifestUrl, manifestSigUrl, mirror.apk), opened)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class FakeFetcher(private val handler: (String, Long) -> UpdateConnection) : UpdateFetcher {
        val ranges = mutableListOf<Long>()
        override fun open(url: String, readMs: Int, rangeStart: Long, connectMs: Int): UpdateConnection {
            ranges += rangeStart
            return handler(url, rangeStart)
        }
    }

    private class FakeConnection(
        override val responseCode: Int,
        private val body: ByteArray,
        private val headers: Map<String, String> = emptyMap(),
        override val isHttps: Boolean = true
    ) : UpdateConnection {
        override fun header(name: String): String? = headers[name]
        override fun inputStream() = ByteArrayInputStream(body)
        override fun disconnect() = Unit
    }
}