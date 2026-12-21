// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Runs a platform command; tests substitute a fake to feed package-management branches known answers. */
internal interface ShellRunner {
    fun run(
        command: List<String>,
        stdin: String? = null,
        timeoutMs: Long = 10_000,
        stdinFile: java.io.File? = null,
        stdinStream: java.io.InputStream? = null,
        digest: MessageDigest? = null,
        /** Characters kept before setting [Shell.Result.truncated]; a bulk dump may ask for more. */
        maxOutputChars: Int = Shell.MAX_OUTPUT_CHARS
    ): Shell.Result
}

/**
 * Runs a short platform command as the shell user, with a deadline and bounded output.
 *
 * Input is streamed from [stdinFile] or [stdinStream]; when [digest] is given, the bytes actually
 * written to the command are hashed as they are sent, so a caller can prove that the data the
 * command received is the data it verified without reading the file twice.
 */
internal object Shell : ShellRunner {
    class Result(
        val exitCode: Int,
        val output: String,
        val truncated: Boolean,
        /** False when the command stopped reading and part of the input was never sent. */
        val inputDelivered: Boolean = true
    )
    class StartFailed(cause: java.io.IOException) : java.io.IOException(cause)

    /**
     * Default output cap in characters. A StringBuilder holds UTF-16, so this is up to 16 MB here,
     * and the final String copy can double that for a moment. Bulk reads that ask for more say so at
     * their call site.
     */
    const val MAX_OUTPUT_CHARS = 8_000_000

    override fun run(
        command: List<String>,
        stdin: String?,
        timeoutMs: Long,
        stdinFile: java.io.File?,
        stdinStream: java.io.InputStream?,
        digest: MessageDigest?,
        maxOutputChars: Int
    ): Result {
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).start()
        } catch (error: java.io.IOException) {
            throw StartFailed(error)
        }
        // Fed from its own thread, so a command that writes while it reads cannot stall on a full pipe.
        val delivered = java.util.concurrent.atomic.AtomicBoolean(false)
        val feeder = Thread {
            try {
                process.outputStream.use { out ->
                    if (stdin != null) out.write(stdin.toByteArray())
                    val source = stdinStream ?: stdinFile?.inputStream()
                    source?.use { input ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count > 0) {
                                digest?.update(buffer, 0, count)
                                out.write(buffer, 0, count)
                            }
                        }
                    }
                }
                delivered.set(true)
            } catch (_: Throwable) {
                delivered.set(false)
            }
        }.apply { start() }
        val output = StringBuilder()
        var truncated = false
        var readError: Throwable? = null
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().use { r ->
                    val buffer = CharArray(8192)
                    while (true) {
                        val n = r.read(buffer)
                        if (n < 0) break
                        val available = (maxOutputChars - output.length).coerceAtLeast(0)
                        output.append(buffer, 0, minOf(n, available))
                        if (n > available) truncated = true
                    }
                }
            }.onFailure { readError = it }
        }.apply { start() }
        if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            reader.join(1_000)
            feeder.join(1_000)
            throw IllegalStateException("${command.first()} timed out")
        }
        reader.join(2_000)
        feeder.join(5_000)
        check(!reader.isAlive) { "command output did not finish" }
        readError?.let { throw IllegalStateException("command output could not be read", it) }
        return Result(process.exitValue(), output.toString(), truncated, delivered.get())
    }
}
