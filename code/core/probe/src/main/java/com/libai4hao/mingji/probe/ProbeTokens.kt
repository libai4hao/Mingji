// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

/**
 * The tokens used to prove a monitor binder: [current] is the token written to the latest shell launch
 * config, [active] is the token of the monitor that last answered a challenge. A launch command can be
 * generated without the monitor it starts ever running; keeping [active] lets the still-running monitor
 * keep answering until a new one proves itself.
 */
internal data class ProbeTokens(val current: String?, val active: String?) {
    /** Tokens to try against a challenge, current first, without duplicates. */
    fun candidates(): List<String> = listOfNotNull(current, active?.takeIf { it != current })

    /** A fresh launch config is written; the last accepted token stays valid until a new monitor answers. */
    fun launched(fresh: String): ProbeTokens = ProbeTokens(current = fresh, active = active)

    /** A monitor answered with [matched]: it becomes active, while a newer pending launch token is kept. */
    fun accepted(matched: String): ProbeTokens = ProbeTokens(current = current ?: matched, active = matched)

    companion object {
        /** Reads saved preferences; a record written before active tokens existed keeps its current token valid. */
        fun from(current: String?, active: String?): ProbeTokens = ProbeTokens(current, active ?: current)
    }
}
