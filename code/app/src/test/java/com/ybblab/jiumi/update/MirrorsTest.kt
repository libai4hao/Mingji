// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.ybblab.jiumi.update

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
        id: String = "lanzou",
        provider: String = "lanzou",
        enabled: Boolean = true,
        manifest: String = "https://example.lanzou.com/iabc",
        apk: String = "https://example.lanzou.com/iabd",
        code: String = ""
    ) = """{"id":"$id","provider":"$provider","enabled":$enabled,"manifest":"$manifest","apk":"$apk","code":"$code"}"""

    private fun config(vararg entries: String) = """{"mirrors":[${entries.joinToString(",")}]}"""

    @Test fun orderIsKept() {
        val mirrors = Mirrors.parse(config(entry(id = "pan123", provider = "pan123"), entry(id = "github", provider = "github", manifest = "", apk = "")))
        assertEquals(listOf("pan123", "github"), mirrors.map { it.id })
        assertEquals("pan123", mirrors.first().provider)
    }

    @Test fun aDisabledEntryIsLeftOut() {
        val mirrors = Mirrors.parse(
            config(
                entry(id = "github", provider = "github", manifest = "", apk = ""),
                entry(id = "lanzou", enabled = false)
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

    @Test fun aDirectEntryNeedsHttpsAddresses() {
        assertTrue(Mirrors.parse(config(entry(provider = "direct", manifest = "https://host/release.json", apk = "https://host/a.apk"))).single().hasApk)
        assertThrows(IllegalArgumentException::class.java) {
            Mirrors.parse(config(entry(provider = "direct", manifest = "http://host/release.json", apk = "https://host/a.apk")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Mirrors.parse(config(entry(provider = "direct", manifest = "https://host/r.json", apk = "")))
        }
    }

    @Test fun anUnknownProviderIsRefused() {
        val e = assertThrows(IllegalArgumentException::class.java) { Mirrors.parse(config(entry(provider = "mega"))) }
        assertTrue(e.message.orEmpty().contains("mega"))
    }

    @Test fun aRepeatedIdIsRefused() {
        assertThrows(IllegalArgumentException::class.java) {
            Mirrors.parse(config(entry(id = "same"), entry(id = "same", provider = "direct", manifest = "https://h/r.json", apk = "https://h/a.apk")))
        }
    }

    @Test fun anEntryWithoutIdIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { Mirrors.parse(config(entry(id = ""))) }
    }

    @Test fun aListWithNothingEnabledIsRefused() {
        assertThrows(IllegalArgumentException::class.java) {
            Mirrors.parse(config(entry(enabled = false), entry(id = "pan123", provider = "pan123", enabled = false)))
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
