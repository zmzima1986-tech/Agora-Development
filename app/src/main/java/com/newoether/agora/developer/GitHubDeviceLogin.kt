// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.developer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.io.ByteArrayOutputStream

private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")

/** Official fine-grained PAT template: no secret, all requested permissions visible on GitHub. */
internal fun githubTokenTemplate(repository: String): String {
    val owner = repository.trim().substringBefore('/')
    val target = owner.takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}")) && '/' in repository }
    return "https://github.com/settings/personal-access-tokens/new" +
        "?name=Agora+Developer&expires_in=30&contents=write&actions=write&workflows=write&pull_requests=write" +
        (target?.let { "&target_name=" + encode(it) } ?: "")
}

internal fun validGitHubClientId(value: String) = value.matches(Regex("[A-Za-z0-9.]{8,100}"))

internal class GitHubDeviceCode(
    val userCode: String, internal val deviceCode: String, val interval: Long, val expiresIn: Long,
    internal val startedAt: Long,
)

internal sealed interface GitHubDevicePoll {
    data object Pending : GitHubDevicePoll
    data class SlowDown(val interval: Long) : GitHubDevicePoll
    class Granted(val token: String) : GitHubDevicePoll
    data class Failed(val reason: String) : GitHubDevicePoll
}

internal fun parseGitHubDevicePoll(json: JSONObject, interval: Long): GitHubDevicePoll =
    when (json.optString("error")) {
        "authorization_pending" -> GitHubDevicePoll.Pending
        "slow_down" -> GitHubDevicePoll.SlowDown(maxOf(interval + 5, json.optLong("interval", 0)))
        "access_denied" -> GitHubDevicePoll.Failed("GitHub authorization declined")
        "expired_token" -> GitHubDevicePoll.Failed("GitHub authorization expired")
        "device_flow_disabled" -> GitHubDevicePoll.Failed("Device flow is disabled for this GitHub App")
        "incorrect_client_credentials" -> GitHubDevicePoll.Failed("GitHub App client ID is not configured correctly")
        "" -> {
            val token = json.optString("access_token")
            if (token.startsWith("ghu_") && token.length in 10..512 &&
                token.none(Char::isWhitespace) && json.optString("token_type").equals("bearer", true)) {
                GitHubDevicePoll.Granted(token)
            } else GitHubDevicePoll.Failed("GitHub did not return an App user token")
        }
        else -> GitHubDevicePoll.Failed("GitHub authorization failed")
    }

/** GitHub App device flow; public client ID only, token never enters the shell or model. */
internal class GitHubDeviceLogin(private val clientId: String) {
    init { require(validGitHubClientId(clientId)) }
    suspend fun start(): GitHubDeviceCode {
        val json = post("/login/device/code", mapOf("client_id" to clientId))
        val code = json.optString("user_code")
        val device = json.optString("device_code")
        val interval = json.optLong("interval", 5)
        val expiry = json.optLong("expires_in")
        require(json.optString("verification_uri") == "https://github.com/login/device" &&
            code.matches(Regex("[A-Z0-9]{4}-[A-Z0-9]{4}")) && device.length in 20..512 &&
            interval in 1..120 && expiry in 1..1800) { "GitHub device login unavailable or invalid response" }
        return GitHubDeviceCode(code, device, interval, expiry, System.nanoTime())
    }
    suspend fun await(code: GitHubDeviceCode): String {
        var interval = code.interval
        while (true) {
            val remaining = code.expiresIn * 1000 - (System.nanoTime() - code.startedAt) / 1_000_000
            check(remaining > interval * 1000) { "GitHub authorization expired" }
            delay(interval * 1000)
            val json = post("/login/oauth/access_token", mapOf("client_id" to clientId,
                "device_code" to code.deviceCode, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"))
            when (val result = parseGitHubDevicePoll(json, interval)) {
                GitHubDevicePoll.Pending -> Unit
                is GitHubDevicePoll.SlowDown -> {
                    check(result.interval in 1..120) { "GitHub authorization rate limited" }
                    interval = result.interval
                }
                is GitHubDevicePoll.Granted -> return result.token
                is GitHubDevicePoll.Failed -> error(result.reason)
            }
        }
    }

    private suspend fun post(path: String, fields: Map<String, String>): JSONObject = runInterruptible(Dispatchers.IO) {
        require(path in setOf("/login/device/code", "/login/oauth/access_token"))
        val connection = URL("https://github.com$path").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setRequestProperty("User-Agent", "Agora-Developer")
            val body = fields.entries.joinToString("&") { encode(it.key) + "=" + encode(it.value) }.toByteArray()
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            check(connection.responseCode in 200..299) { "GitHub authorization HTTP ${connection.responseCode}" }
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(output.size() + count <= 65_536) { "GitHub authorization response too large" }
                    output.write(buffer, 0, count)
                }
            }
            // Never propagate JSON parser messages containing the access/refresh token.
            runCatching { JSONObject(output.toString("UTF-8")) }.getOrElse { error("Invalid GitHub authorization response") }
        } finally { connection.disconnect() }
    }
}
