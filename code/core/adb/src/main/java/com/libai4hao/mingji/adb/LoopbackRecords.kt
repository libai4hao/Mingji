// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import android.content.Context
import android.provider.Settings

/**
 * The port a boot recorded still means something only in that boot: a restart closes it.
 *
 * [recorded] is the boot the port was written in, and a negative [boot] means the phone would not
 * tell us which boot this is, which is not a fact to trust either.
 */
object LoopbackPortRules {
    val CLASSIC_PORT_RANGE = 49152..65535
    val LOOPBACK_PORT_RANGE = 1..65535

    fun usable(port: Int, boot: Int, recorded: Int, range: IntRange): Int? =
        port.takeIf { it in range && boot >= 0 && recorded == boot }
}

private const val KEY_PERSISTENCE = "adb_persistence"
private const val KEY_LOCAL_PORT = "adb_local_port"
private const val KEY_LOCAL_PORT_BOOT = "adb_local_port_boot"
private const val KEY_LOOPBACK_PORT = "adb_loopback_port"
private const val KEY_LOOPBACK_BOOT = "adb_loopback_boot"

/**
 * Which local ports the app may still find open, and whether it kept one across a connection.
 *
 * A classic listener from an older version is only a marker to close; the loopback port is the one
 * that survives a restart of adbd and can be reused. Both are forgotten when the phone restarts.
 */
internal class LoopbackRecords(context: Context) {
    private val prefs = context.getSharedPreferences("mingji_adb", Context.MODE_PRIVATE)
    private val bootCount: () -> Int = {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }

    fun persistenceEnabled(): Boolean = prefs.getBoolean(KEY_PERSISTENCE, false)

    fun setPersistenceEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY_PERSISTENCE, on).apply()
        if (!on) forgetVerified()
    }

    /** The loopback port verified in this boot, if one was. */
    fun verified(): Int? = LoopbackPortRules.usable(
        prefs.getInt(KEY_LOOPBACK_PORT, -1), bootCount(), prefs.getInt(KEY_LOOPBACK_BOOT, -2), LoopbackPortRules.LOOPBACK_PORT_RANGE
    )

    fun rememberVerified(port: Int) {
        val boot = bootCount()
        if (boot < 0) forgetVerified()
        else prefs.edit().putInt(KEY_LOOPBACK_PORT, port).putInt(KEY_LOOPBACK_BOOT, boot).apply()
    }

    fun forgetVerified() {
        prefs.edit().remove(KEY_LOOPBACK_PORT).remove(KEY_LOOPBACK_BOOT).apply()
    }

    /** A listener from an older version that may still be open, if this boot opened it. */
    fun saved(): Int? = LoopbackPortRules.usable(
        prefs.getInt(KEY_LOCAL_PORT, -1), bootCount(), prefs.getInt(KEY_LOCAL_PORT_BOOT, -2), LoopbackPortRules.CLASSIC_PORT_RANGE
    )

    fun forgetSaved() {
        prefs.edit().remove(KEY_LOCAL_PORT).remove(KEY_LOCAL_PORT_BOOT).apply()
    }
}
