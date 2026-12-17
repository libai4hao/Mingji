package com.libai4hao.mingji.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateVerifyTest {
    @get:Rule val temp = TemporaryFolder()

    private fun info(size: Long = 3L, sha: String = SHA_ABC) =
        ReleaseInfo("v1.0.0", "1.0.0", "https://example.com/app.apk", "app.apk", size, sha, mapOf("en" to "notes"))

    private fun file(text: String = "abc") =
        temp.newFile("app-${text.hashCode()}.apk").apply { writeText(text) }

    @Test fun verifyDownload_matchingFilePasses() {
        assertTrue(verifyDownload(file(), info(), isUpgrade = { true }))
    }

    @Test fun verifyDownload_wrongSizeFails() {
        assertFalse(verifyDownload(file(), info(size = 4L), isUpgrade = { true }))
    }

    @Test fun verifyDownload_wrongDigestFails() {
        assertFalse(verifyDownload(file(), info(sha = "0".repeat(64)), isUpgrade = { true }))
    }

    @Test fun verifyDownload_rejectedUpgradeFails() {
        assertFalse(verifyDownload(file(), info(), isUpgrade = { false }))
    }

    private companion object {
        const val SHA_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}
