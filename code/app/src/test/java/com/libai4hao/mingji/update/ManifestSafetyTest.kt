package com.libai4hao.mingji.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class ManifestSafetyTest {
    private fun release(version: String) =
        ReleaseInfo("v$version", version, "https://example.com/app.apk", "app.apk", 3L, "0".repeat(64), mapOf("en" to "n", "zh" to "n"))

    @Test fun olderFreshManifestDoesNotReplaceANewerCachedOne() {
        val cached = "new" to release("1.2.0")
        val fresh = "old" to release("1.1.0")
        assertSame(cached, keepNewerManifest(fresh, cached))
    }

    @Test fun newerOrEqualFreshManifestWins() {
        val cached = "old" to release("1.1.0")
        val fresh = "new" to release("1.2.0")
        assertSame(fresh, keepNewerManifest(fresh, cached))
        val same = "same" to release("1.1.0")
        assertSame(same, keepNewerManifest(same, cached))
    }

    @Test fun noCachedManifestKeepsTheFreshOne() {
        val fresh = "new" to release("1.0.0")
        assertSame(fresh, keepNewerManifest(fresh, null))
    }

    @Test fun boundedReadReturnsABodyWithinTheLimit() {
        assertEquals("{\"a\":1}", readBounded(ByteArrayInputStream("{\"a\":1}".toByteArray()), 64))
    }

    @Test fun boundedReadRefusesABodyOverTheLimit() {
        assertThrows(IOException::class.java) { readBounded(ByteArrayInputStream(ByteArray(100)), 64) }
    }
}
