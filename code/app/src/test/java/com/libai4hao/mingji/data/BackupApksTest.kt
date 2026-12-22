// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

/** What the app accepts as the monitor's listing of an installation's APKs. */
class BackupApksTest {
    private fun answer(pkg: String = PKG, uid: Int = UID, token: String = "tok",
                       names: List<String>? = listOf("base.apk", "split_config.arm64_v8a.apk"),
                       sizes: List<Long>? = listOf(1_000L, 200L)): String =
        JSONObject().put("pkg", pkg).put("uid", uid)
            .put("versionCode", 42)
            .put("token", token)
            .put("names", names?.let { JSONArray(it) })
            .put("sizes", sizes?.let { JSONArray(it) })
            .toString()

    @Test
    fun aListingOfThisAppAndThisUidIsRead() {
        val listing = parseApkListing(answer(), PKG, UID)
        assertEquals("tok", listing?.token)
        assertEquals(listOf("base.apk", "split_config.arm64_v8a.apk"), listing?.names)
        assertEquals(listOf(1_000L, 200L), listing?.sizes)
    }

    @Test
    fun aListingOfAnotherAppOrUidIsRefused() {
        assertNull(parseApkListing(answer(pkg = "com.other.app"), PKG, UID))
        assertNull(parseApkListing(answer(uid = 10_999), PKG, UID))
    }

    @Test
    fun aListingWithoutATokenIsRefused() {
        assertNull(parseApkListing(answer(token = ""), PKG, UID))
    }

    @Test
    fun aNameWithoutItsSizeIsRefused() {
        assertNull(parseApkListing(answer(sizes = listOf(1_000L)), PKG, UID))
    }

    @Test
    fun anEntryTheParserWouldDropVoidsTheListing() {
        // Both arrays must line up index for index; an empty name or a non-positive size means the
        // monitor's answer is not a listing this app may copy from.
        assertNull(parseApkListing(answer(names = listOf("base.apk", ""), sizes = listOf(1_000L)), PKG, UID))
        assertNull(parseApkListing(answer(names = listOf("base.apk"), sizes = listOf(1_000L, 0L)), PKG, UID))
        assertNull(parseApkListing(answer(sizes = null), PKG, UID))
    }

    @Test
    fun aNameThatIsNotAnApkFileNameIsRefused() {
        assertNull(parseApkListing(answer(names = listOf("base.apk", "../evil")), PKG, UID))
    }

    @Test
    fun anAnswerThatIsNotJsonLeadsToNoListing() {
        assertNull(parseApkListing("not json", PKG, UID))
        assertNull(parseApkListing(null, PKG, UID))
    }

    private companion object {
        const val PKG = "com.example.chat"
        const val UID = 10_123
    }
}
