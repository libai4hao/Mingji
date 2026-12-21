// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

import com.libai4hao.mingji.util.ignoringFailure
import android.util.Log
import java.io.File

/** Bounded local diagnostics for pairing; never leaves the device. */
class PairingLog(private val file: File) {
    private val pairingEvents = ArrayDeque<String>()

    /** Only pass diagnostic fields suitable for sharing, such as stages and exception types. */
    @Synchronized
    internal fun pairingEvent(message: String) {
        if (pairingEvents.size == MAX_PAIRING_EVENTS) pairingEvents.removeFirst()
        pairingEvents.addLast(message)
        event(message)
    }

    @Synchronized
    internal fun pairingDiagnostics(): String = pairingEvents.joinToString("\n")

    @Synchronized
    fun event(message: String) {
        Log.i(TAG, message)
        ignoringFailure {
            file.parentFile?.mkdirs()
            if (file.length() > MAX_BYTES) file.renameTo(File(file.path + ".1"))
            file.appendText("${System.currentTimeMillis()} $message\n")
        }
    }

    private companion object {
        const val TAG = "MingjiAdb"
        const val MAX_PAIRING_EVENTS = 40
        const val MAX_BYTES = 256 * 1024L
    }
}
