// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

/** Runs [block] for its side effects and keeps going when it throws, for best-effort cleanup and notices. */
internal inline fun ignoringFailure(block: () -> Unit) {
    try {
        block()
    } catch (_: Throwable) {
        // Deliberately ignored: a failure here must not interrupt the surrounding flow.
    }
}

/** Receiver form of [ignoringFailure], for closing a handle that may be null or already closed. */
internal inline fun <T> T.ignoringFailure(block: T.() -> Unit) {
    try {
        block()
    } catch (_: Throwable) {
        // Deliberately ignored: a failure here must not interrupt the surrounding flow.
    }
}