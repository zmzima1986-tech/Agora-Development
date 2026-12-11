package com.newoether.agora.sandbox

import com.newoether.agora.util.SHELL_COMMAND_MAX_BYTES

private val prefixes = listOf("github_pat_", "ghp_", "gho_", "ghu_", "ghs_", "ghr_", "sk-", "-----BEGIN ")

internal fun validateTerminalRequest(command: String, timeout: Int) {
    require(command.isNotBlank() && '\u0000' !in command && command.toByteArray().size <= SHELL_COMMAND_MAX_BYTES)
    require(timeout in 1_000..86_400_000)
    requireCredentialFreeCommand(command)
}

internal fun requireCredentialFreeCommand(command: String) {
    require(prefixes.none { it in command }) { "Credentials and PEM blocks cannot be stored in a terminal command" }
}

/** Hold possible credential prefixes across chunks before exposing any byte to the journal. */
internal class TerminalSecretFilter {
    private var pending = ""
    private var token = false
    private var pem = false

    fun accept(chunk: String): String {
        if (pem) return ""
        val text = pending + chunk
        pending = ""
        return buildString {
            var i = 0
            while (i < text.length) {
                val ch = text[i]
                if (token) {
                    if (ch.isLetterOrDigit() || ch in "_-.") { i++; continue }
                    token = false
                }
                val marker = prefixes.firstOrNull { text.startsWith(it, i) }
                if (marker != null) {
                    append("[redacted]")
                    if (marker.startsWith("-----")) { pem = true; break }
                    token = true
                    i += marker.length
                } else if (text.length - i < 12 && prefixes.any { it.startsWith(text.substring(i)) }) {
                    pending = text.substring(i)
                    break
                } else { append(ch); i++ }
            }
        }
    }

    fun finish() = pending.also { pending = "" }
}

/** For complete bounded text, including remote build logs; streaming jobs keep a filter per stream. */
internal fun redactTerminalSecrets(text: String): String {
    val filter = TerminalSecretFilter()
    return filter.accept(text) + filter.finish()
}

/** Streaming exact-value masking, even for an opaque credential with an unfamiliar prefix. */
internal class KnownCredentialFilter(private val secret: String) {
    init { require(secret.isNotEmpty() && secret.length <= 4096) }
    private var pending = ""
    fun accept(chunk: String): String {
        val text = pending + chunk
        var cursor = 0
        return buildString {
            while (true) {
                val at = text.indexOf(secret, cursor)
                if (at < 0) break
                append(text, cursor, at)
                append("[redacted]")
                cursor = at + secret.length
            }
            var keep = minOf(secret.length - 1, text.length - cursor)
            while (keep > 0 && !text.regionMatches(text.length - keep, secret, 0, keep)) keep--
            append(text, cursor, text.length - keep)
            pending = text.takeLast(keep)
        }
    }

    // A partial credential at EOF is deliberately suppressed, not exposed.
    fun finish(): String {
        val hadPending = pending.isNotEmpty()
        pending = ""
        return if (hadPending) "[redacted]" else ""
    }
}
