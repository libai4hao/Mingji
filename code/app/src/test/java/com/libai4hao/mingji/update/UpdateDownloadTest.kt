// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A resumed download only appends when the server names the exact byte it was asked to continue from. */
class UpdateDownloadTest {
    @Test fun aContentRangeNamesTheFirstByte() {
        assertEquals(0L, contentRangeStart("bytes 0-1023/6015033"))
        assertEquals(2048L, contentRangeStart("bytes 2048-6015032/6015033"))
        assertEquals(2048L, contentRangeStart("bytes 2048-4095/*"))
    }

    @Test fun aMalformedOrMissingContentRangeIsRejected() {
        assertNull(contentRangeStart(null))
        assertNull(contentRangeStart(""))
        assertNull(contentRangeStart("bytes */6015033"))
        assertNull(contentRangeStart("bytes 10-5/100"))
        assertNull(contentRangeStart("items 0-10/100"))
    }
}