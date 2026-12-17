package com.libai4hao.mingji.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class LogExportAtomicTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun failedWriteLeavesTargetEmptyAndRemovesTemp() {
        val target = ByteArrayOutputStream()
        val scratch = File(temp.root, "export.zip")
        val failure = runCatching {
            writeAtomically(target, scratch) { out ->
                out.write("partial".toByteArray())
                throw IllegalStateException("store failed")
            }
        }
        assertFalse(failure.isSuccess)
        assertEquals(0, target.size())
        assertFalse(scratch.exists())
    }

    @Test fun successfulWriteCopiesBytesAndRemovesTemp() {
        val target = ByteArrayOutputStream()
        val scratch = File(temp.root, "export.zip")
        writeAtomically(target, scratch) { it.write("complete".toByteArray()) }
        assertArrayEquals("complete".toByteArray(), target.toByteArray())
        assertFalse(scratch.exists())
    }
}
