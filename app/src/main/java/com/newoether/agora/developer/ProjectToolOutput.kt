package com.newoether.agora.developer

import com.newoether.agora.sandbox.SandboxManager
import org.json.JSONObject

internal object ProjectToolOutput {
    fun job(raw: String): String = JSONObject(raw).apply {
        remove("output")
        remove("command")
        remove("description")
    }.toString()

    fun command(result: SandboxManager.SandboxResult): String = JSONObject().apply {
        put("exit_code", result.exitCode)
        if (result.exitCode != 0) put("failed", true)
        fun excerpt(key: String, raw: String) {
            val text = com.newoether.agora.sandbox.redactTerminalSecrets(raw)
            if (text.length <= 4096) put(key, text)
            else {
                put(key, text.take(1024) + "\n[…]\n" + text.takeLast(3072))
                put("${key}_omitted_chars", text.length - 4096)
            }
        }
        excerpt("output", result.stdout)
        if (result.stderr.isNotEmpty()) excerpt("stderr", result.stderr)
        result.warning?.let { excerpt("warning", it) }
    }.toString()
}
