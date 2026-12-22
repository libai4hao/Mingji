// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppBackupsTest {
    private lateinit var backups: AppBackups
    private lateinit var root: File
    private lateinit var identities: File
    private val pkg = "com.bad.pkg"

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        backups = AppBackups(context)
        root = File(context.getExternalFilesDir(null), "backups").also { it.mkdirs() }
        identities = File(context.filesDir, "backup-identities").also { it.mkdirs() }
    }

    private fun writeBackup(dirName: String, meta: String = "{\"label\":\"Bad\",\"uid\":1000,\"t\":1}", withApk: Boolean = true): File = File(root, dirName).apply {
        mkdirs()
        File(this, "meta.json").writeText(meta)
        if (withApk) File(this, "base.apk").writeBytes(byteArrayOf(1, 2, 3))
    }

    @Test
    fun `list and get reject a backup with no trusted identity`() {
        writeBackup(pkg)
        assertTrue(backups.list().none { it.pkg == pkg })
        assertNull(backups.get(pkg))
    }

    @Test
    fun `list and get accept a backup whose manifest matches its identity`() {
        val dir = writeBackup(pkg)
        File(identities, "$pkg.json").writeText(File(dir, "meta.json").readText())
        assertEquals(1, backups.list().count { it.pkg == pkg })
        backups.get(pkg)!!.let {
            assertEquals(pkg, it.pkg)
            assertEquals(3L, it.bytes)
        }
    }

    @Test
    fun `list and get accept a backup whose non-ascii label matches its identity`() {
        val dir = writeBackup(pkg, "{\"label\":\"微信\",\"uid\":1000,\"t\":1}")
        File(identities, "$pkg.json").writeText(File(dir, "meta.json").readText())
        assertEquals(1, backups.list().count { it.pkg == pkg })
        assertEquals("微信", backups.get(pkg)?.label)
    }

    @Test
    fun `list and get reject a tampered identity`() {
        writeBackup(pkg)
        File(identities, "$pkg.json").writeText("{\"label\":\"Tampered\",\"uid\":1000,\"t\":2}")
        assertTrue(backups.list().none { it.pkg == pkg })
        assertNull(backups.get(pkg))
    }

    @Test
    fun `delete removes a backup that list and get no longer show`() {
        writeBackup(pkg)
        File(identities, "$pkg.json").writeText("{\"label\":\"Tampered\",\"uid\":1000,\"t\":2}")
        backups.delete(pkg)
        assertTrue(File(root, pkg).exists().not())
        assertTrue(File(identities, "$pkg.json").exists().not())
    }

    @Test
    fun `aBrokenNewBackupKeepsThePreviousBackupAndItsIdentity`() {
        val oldMeta = "{\"label\":\"Old\",\"uid\":1000,\"t\":1}"
        val newMeta = "{\"label\":\"New\",\"uid\":1000,\"t\":2}"
        val previous = writeBackup(".previous-$pkg", oldMeta)
        writeBackup(pkg, newMeta, withApk = false)
        File(identities, "$pkg.json").writeText(newMeta)
        File(identities, ".previous-$pkg.json").writeText(oldMeta)

        assertEquals("Old", backups.get(pkg)?.label)
        assertEquals(oldMeta, File(identities, "$pkg.json").readText())
        assertTrue(previous.exists().not())
        assertEquals(1, backups.list().count { it.pkg == pkg })
    }

    @Test
    fun `aPreviousBackupWithoutItsOwnIdentityFileIsStillRestoredAgainstTheTrustedIdentity`() {
        // A crash before the previous identity was written (or a backup left by an older build):
        // no `.previous-<pkg>.json`, and the trusted identity still names the old backup.
        val oldMeta = "{\"label\":\"Old\",\"uid\":1000,\"t\":1}"
        val newMeta = "{\"label\":\"New\",\"uid\":1000,\"t\":2}"
        val previous = writeBackup(".previous-$pkg", oldMeta)
        writeBackup(pkg, newMeta, withApk = false)
        File(identities, "$pkg.json").writeText(oldMeta)

        assertEquals("Old", backups.get(pkg)?.label)
        assertEquals(oldMeta, File(identities, "$pkg.json").readText())
        assertTrue(previous.exists().not())
    }

    @Test
    fun `aReadableNewBackupDropsThePreviousBackupAndItsIdentity`() {
        val oldMeta = "{\"label\":\"Old\",\"uid\":1000,\"t\":1}"
        val newMeta = "{\"label\":\"New\",\"uid\":1000,\"t\":2}"
        val previous = writeBackup(".previous-$pkg", oldMeta)
        writeBackup(pkg, newMeta)
        File(identities, "$pkg.json").writeText(newMeta)
        File(identities, ".previous-$pkg.json").writeText(oldMeta)

        assertEquals("New", backups.get(pkg)?.label)
        assertTrue(previous.exists().not())
        assertTrue(File(identities, ".previous-$pkg.json").exists().not())
    }
}
