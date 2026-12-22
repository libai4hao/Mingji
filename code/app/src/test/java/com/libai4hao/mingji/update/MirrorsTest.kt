// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mirror list is a configuration file, so the app has to refuse a bad one outright: a typo there
 * would otherwise decide quietly where updates come from.
 */
class MirrorsTest {
    private fun entry(
        id: String = "m2",
        provider: String = "direct",
        enabled: Boolean = true,
        manifest: String = "https://host/release.json",
        apk: String = "https://host/a.apk",
        code: String = ""
    ) = """{"id":"$id","provider":"$provider","enabled":$enabled,"manifest":"$manifest","apk":"$apk","code":"$code"}"""

    private fun config(vararg entries: String) = """{"mirrors":[${entries.joinToString(",")}]}"""

    @Test fun orderIsKept() {
        val mirrors = Mirrors.parse(config(entry(), entry(id = "github", provider = "github", manifest = "", apk = "")))
        assertEquals(listOf("m2", "github"), mirrors.map { it.id })
        assertEquals("direct", mirrors.first().provider)
    }

    @Test fun aDisabledEntryIsLeftOut() {
        val mirrors = Mirrors.parse(
            config(
                entry(id = "github", provider = "github", manifest = "", apk = ""),
                entry(id = "m2", enabled = false)
            )
        )
        assertEquals(listOf("github"), mirrors.map { it.id })
    }

    @Test fun theGithubEntryNeedsNoAddresses() {
        val mirror = Mirrors.parse(config(entry(id = "github", provider = "github", manifest = "", apk = ""))).single()
        assertTrue(mirror.hasManifest)
        assertTrue(mirror.hasApk)
        assertTrue(Mirrors.parse(config(entry(id = "github", provider = "github", manifest = "", apk = ""))).isNotEmpty())
    }

    /** A mirror supplies the package alone: an address that is there must be HTTPS, and a package is required. */
    @Test fun aDirectEntryNeedsAnHttpsApkAddress() {
        assertTrue(Mirrors.parse(config(entry(manifest = "https://host/release.json", apk = "https://host/a.apk"))).single().hasApk)
        assertTrue(Mirrors.parse(config(entry(manifest = ""))).single().hasApk)
        assertThrows(IllegalArgumentException::class.java) { Mirrors.parse(config(entry(apk = ""))) }
        assertThrows(IllegalArgumentException::class.java) { Mirrors.parse(config(entry(manifest = "", apk = ""))) }
        assertThrows(IllegalArgumentException::class.java) {
            Mirrors.parse(config(entry(manifest = "http://host/release.json", apk = "https://host/a.apk")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Mirrors.parse(config(entry(manifest = "https://host/r.json", apk = "http://host/a.apk")))
        }
    }

    @Test fun anUnknownProviderIsRefused() {
        val e = assertThrows(IllegalArgumentException::class.java) { Mirrors.parse(config(entry(provider = "mega"))) }
        assertTrue(e.message.orEmpty().contains("mega"))
    }

    /** A platform whose page only a browser can fetch is not a mirror; the list refuses the name. */
    @Test fun aPlatformWithoutAResolverIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { Mirrors.parse(config(entry(provider = "lanzou"))) }
        assertThrows(IllegalArgumentException::class.java) { Mirrors.parse(config(entry(provider = "pan123"))) }
    }

    @Test fun aRepeatedIdIsRefused() {
        assertThrows(IllegalArgumentException::class.java) {
            Mirrors.parse(config(entry(id = "same"), entry(id = "same", provider = "direct")))
        }
    }

    @Test fun anEntryWithoutIdIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { Mirrors.parse(config(entry(id = ""))) }
    }

    @Test fun aListWithNothingEnabledIsRefused() {
        assertThrows(IllegalArgumentException::class.java) {
            Mirrors.parse(config(entry(enabled = false), entry(id = "m3", enabled = false)))
        }
    }

    @Test fun anEmptyListIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { Mirrors.parse("""{"mirrors":[]}""") }
        assertThrows(IllegalArgumentException::class.java) { Mirrors.parse("""{}""") }
    }

    @Test fun theFallbackIsGithubAlone() {
        val fallback = Mirrors.githubOnly()
        assertEquals(1, fallback.size)
        assertEquals("github", fallback.single().provider)
        assertFalse(fallback.single().manifest.isNotEmpty())
    }
}
