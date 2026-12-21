// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.adb

/**
 * Seals and opens the PKCS#8 bytes of the local ADB private key for storage. Production uses
 * [AndroidKeystoreAdbKeyProtector]; tests substitute an in-memory implementation.
 */
internal interface AdbKeyProtector {
    /** Returns the sealed form of [plain]; never the input itself. */
    fun protect(plain: ByteArray): ByteArray

    /** Returns the original bytes for a sealed value made by [protect], or throws if it does not match. */
    fun unprotect(sealed: ByteArray): ByteArray
}