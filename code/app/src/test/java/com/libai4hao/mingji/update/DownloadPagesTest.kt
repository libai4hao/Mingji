// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A download page is a convenience beside the update, not the update itself: one unusable entry is
 * left out instead of taking the others down, and a file with no list is simply no page to offer.
 */
class DownloadPagesTest {
    private fun page(
        id: String = "lanzou",
        name: String = "蓝奏云",
        enabled: Boolean = true,
        url: String = "https://host.lanzoub.com/iabc"
    ) = """{"id":"$id","name":"$name","enabled":$enabled,"url":"$url"}"""

    private fun config(vararg pages: String) = """{"mirrors":[],"downloadPages":[${pages.joinToString(",")}]}"""

    @Test fun pagesAreKeptInOrder() {
        val pages = Mirrors.parsePages(config(page(), page(id = "pan123", name = "123 云盘", url = "https://www.123pan.com/s/abc")))
        assertEquals(listOf("lanzou", "pan123"), pages.map { it.id })
        assertEquals("蓝奏云", pages.first().name)
        assertEquals("host.lanzoub.com", pages.first().host)
        assertEquals("www.123pan.com", pages[1].host)
    }

    @Test fun aDisabledPageIsLeftOut() {
        val pages = Mirrors.parsePages(config(page(), page(id = "pan123", enabled = false)))
        assertEquals(listOf("lanzou"), pages.map { it.id })
    }

    @Test fun aPageWithoutHttpsIsLeftOut() {
        val pages = Mirrors.parsePages(config(page(url = "http://host.lanzoub.com/iabc"), page(id = "ok")))
        assertEquals(listOf("ok"), pages.map { it.id })
    }

    @Test fun aPageWithoutNameOrIdIsLeftOut() {
        val pages = Mirrors.parsePages(config(page(name = ""), page(id = ""), page(id = "ok")))
        assertEquals(listOf("ok"), pages.map { it.id })
    }

    @Test fun aRepeatedIdIsLeftOut() {
        val pages = Mirrors.parsePages(config(page(url = "https://first.example/a"), page(url = "https://second.example/b")))
        assertEquals(1, pages.size)
        assertEquals("first.example", pages.single().host)
    }

    @Test fun noListMeansNoPages() {
        assertTrue(Mirrors.parsePages(config()).isEmpty())
        assertTrue(Mirrors.parsePages("""{"mirrors":[]}""").isEmpty())
        assertTrue(Mirrors.parsePages("""{}""").isEmpty())
        assertTrue(Mirrors.parsePages("not json at all").isEmpty())
        assertTrue(Mirrors.parsePages("").isEmpty())
    }

    @Test fun thePublishedManifestNamesItsOwnPages() {
        val pages = Mirrors.parseReleasePages("""{"tag":"v0.15.9","download_pages":[${page()}]}""")
        assertEquals(listOf("lanzou"), pages.map { it.id })
        assertEquals("host.lanzoub.com", pages.single().host)
    }

    @Test fun aManifestWithoutTheListHasNoPages() {
        assertTrue(Mirrors.parseReleasePages("""{"tag":"v0.15.9"}""").isEmpty())
        assertTrue(Mirrors.parseReleasePages("""{"download_pages":"nope"}""").isEmpty())
        assertTrue(Mirrors.parseReleasePages("not json at all").isEmpty())
    }

    @Test fun theManifestsAddressWinsOverTheOneBuiltIn() {
        val published = listOf(DownloadPage("lanzou", "蓝奏云", "https://new.lanzoub.com/new"))
        val builtIn = listOf(
            DownloadPage("lanzou", "蓝奏云", "https://old.lanzoub.com/old"),
            DownloadPage("pan123", "123 云盘", "https://www.123pan.com/s/abc")
        )
        val merged = Mirrors.merge(published, builtIn)
        assertEquals(listOf("lanzou", "pan123"), merged.map { it.id })
        assertEquals("new.lanzoub.com", merged.first().host)
    }
}
