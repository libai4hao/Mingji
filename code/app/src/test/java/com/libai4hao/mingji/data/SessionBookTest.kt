// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionBookTest {
    private val rows = mutableListOf<MingjiStore.Session>()
    private var nextId = 1L
    private val book = SessionBook(
        sessions = { rows.toList() },
        startSession = { t -> val id = nextId++; rows.add(0, MingjiStore.Session(id, t, null)); id },
        endSession = { id, t ->
            rows.forEachIndexed { i, s -> if (s.id == id) rows[i] = s.copy(end = t) }
        }
    )

    @Test fun `opens one when none is open`() {
        assertTrue(book.open(1000))
        assertEquals(1, rows.size)
        assertEquals(1000, rows[0].start)
        assertNull(rows[0].end)
    }

    @Test fun `does not open a second`() {
        book.open(1000)
        assertFalse(book.open(2000))
        assertEquals(1, rows.size)
        assertEquals(1, book.changesSoFar)
    }

    @Test fun `ends the open session`() {
        book.open(1000)
        assertEquals(1, book.endAll(3000))
        assertEquals(3000L, rows[0].end)
        assertFalse(book.hasOpenSession())
    }

    @Test fun `ending nothing changes nothing`() {
        assertEquals(0, book.endAll(5000))
        assertEquals(0, book.changesSoFar)
    }

    @Test fun `ends every open session`() {
        book.open(1000)
        rows.add(MingjiStore.Session(9, 1200, null))
        assertEquals(2, book.endAll(4000))
        assertTrue(rows.all { it.end == 4000L })
        assertEquals(2, book.changesSoFar)
    }

    @Test fun `counts each opening and ending once`() {
        book.open(1000)
        book.endAll(2000)
        book.open(3000)
        assertEquals(3, book.changesSoFar)
    }

    @Test fun `a report begun before a change is not shown`() {
        book.open(1000)
        val snapshot = book.changesSoFar
        assertTrue(book.unchangedSince(snapshot))
        book.endAll(2000)
        assertFalse(book.unchangedSince(snapshot))
    }

    @Test fun `a report begun after the latest change is shown`() {
        book.open(1000)
        book.endAll(2000)
        assertTrue(book.unchangedSince(book.changesSoFar))
    }
}
