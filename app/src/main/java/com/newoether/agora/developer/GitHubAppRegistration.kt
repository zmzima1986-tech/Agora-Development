// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.developer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.util.UUID

internal fun githubAppManifest(callback: String, name: String): JSONObject =
    JSONObject().put("name", name)
        .put("url", "https://github.com/zmzima1986-tech/Agora-Development")
        .put("public", false)
        .put("redirect_url", callback)
        .put("hook_attributes", JSONObject().put("active", false)
            .put("url", "https://github.com/zmzima1986-tech/Agora-Development"))
        .put("default_permissions", JSONObject().put("contents", "write").put("actions", "write")
            .put("workflows", "write").put("pull_requests", "write")
            .put("repository_creation", "write"))

internal fun githubManifestCallbackCode(target: String, path: String, state: String): String? = runCatching {
    val uri = URI(target)
    if (uri.isAbsolute || uri.rawAuthority != null || uri.rawPath != path || uri.rawFragment != null)
        return@runCatching null
    val pairs = uri.rawQuery.orEmpty().split('&').map {
        val kv = it.split('=', limit = 2)
        require(kv.size == 2)
        URLDecoder.decode(kv[0], "UTF-8") to URLDecoder.decode(kv[1], "UTF-8")
    }
    if (pairs.map { it.first }.toSet().size != pairs.size) return@runCatching null
    val params = pairs.toMap()
    // The callback path itself contains an independent unpredictable, one-use nonce.
    // GitHub documents state, but intermediaries may omit it. Reject any conflicting state.
    // Missing state is accepted only for the exact secret callback path of this registration.
    if (params.containsKey("state") && params["state"] != state) return@runCatching null
    params["code"]?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{16,256}")) }
}.getOrNull()

internal class GitHubRegistrationFailure(val stage: String) : IllegalStateException("GitHub registration: $stage")

private fun html(value: String) = value.replace("&", "&amp;").replace("<", "&lt;")
    .replace(">", "&gt;").replace("\"", "&quot;")

/**
 * Temporary browser handoff on loopback only. No WebView and no GitHub password collection.
 * The callback needs an unguessable path and state, and the server is closed on cancel/timeout.
 */
internal class GitHubAppRegistration : AutoCloseable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 1000 }
    private val route = "/agora/" + UUID.randomUUID()
    private val state = UUID.randomUUID().toString()
    private val scriptNonce = UUID.randomUUID().toString()
    private val host = "127.0.0.1:${server.localPort}"
    val startUrl = "http://$host$route"
    private val callback = "$route/complete/" + UUID.randomUUID()
    private val manifest = githubAppManifest("http://$host$callback", "Agora Developer " + state.take(8))
    private val deadline = System.nanoTime() + 600_000_000_000L
    private var submitted = false

    suspend fun complete(store: GitHubLocalAppStore): GitHubLocalApp = runInterruptible(Dispatchers.IO) {
        while (!server.isClosed && System.nanoTime() < deadline) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val socket = try { server.accept() } catch (_: SocketTimeoutException) { continue }
            socket.use {
                it.soTimeout = 3000
                val target = runCatching { requestTarget(it) }.getOrNull()
                when {
                    target == route -> {
                        val page = """<!doctype html><meta charset="utf-8"><title>Agora Developer</title>
                            <form id="register" action="https://github.com/settings/apps/new?state=$state" method="post">
                            <input type="hidden" name="manifest" value="${html(manifest.toString())}">
                            <button type="submit">Continue to GitHub</button></form>
                            <script nonce="$scriptNonce">document.getElementById('register').submit()</script>""".trimIndent()
                        reply(it, "200 OK", page)
                        submitted = true
                    }
                    target != null && target.substringBefore('?') == callback -> {
                        val code = if (submitted) githubManifestCallbackCode(target, callback, state) else null
                        if (code == null) {
                            runCatching { reply(it, "400 Bad Request", "GitHub callback rejected. Return to Agora and restart connection.") }
                            throw GitHubRegistrationFailure("callback")
                        } else {
                            val registered = try {
                                completeGitHubAppManifest(code).also(store::save)
                            } catch (e: Exception) {
                                runCatching { reply(it, "400 Bad Request", "GitHub registration failed. Return to Agora.") }
                                if (e is GitHubRegistrationFailure) throw e
                                throw GitHubRegistrationFailure("exchange")
                            }
                            // The user explicitly tapped sign-in; GitHub now asks which repository to install on.
                            // No code, token or private key is in the redirect.
                            runCatching { reply(it, "303 See Other", "Continue on GitHub", registered.installUrl) }
                            return@runInterruptible registered
                        }
                    }
                    else -> runCatching { reply(it, "404 Not Found", "Not a GitHub registration callback") }.let { Unit }
                }
            }
        }
        throw GitHubRegistrationFailure("timeout")
    }

    private fun requestTarget(socket: Socket): String {
        val input = socket.getInputStream()
        val limit = System.nanoTime() + 5_000_000_000L
        val line = readLine(input, 8192, limit)
        val parts = line.split(' ')
        require(parts.size == 3 && parts[0] == "GET" && parts[2] in setOf("HTTP/1.0", "HTTP/1.1"))
        var seenHost = false
        var headerBytes = 0
        for (i in 0 until 128) {
            val header = readLine(input, 16384, limit)
            headerBytes += header.length + 2
            require(headerBytes <= 65536)
            if (header.isEmpty()) {
                require(seenHost)
                val target = parts[1]
                if (target.startsWith("/") && !target.startsWith("//")) return target
                // Some browser/proxy combinations send an absolute-form request target.
                val uri = URI(target)
                require(uri.scheme == "http" && uri.host == "127.0.0.1" &&
                    uri.port == server.localPort && uri.rawUserInfo == null && uri.rawFragment == null)
                return uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: "")
            }
            if (header.substringBefore(':').equals("Host", true)) {
                require(!seenHost && header.substringAfter(':').trim() == host)
                seenHost = true
            }
        }
        error("Too many request headers")
    }

    private fun readLine(input: InputStream, max: Int, limit: Long): String {
        val result = StringBuilder()
        while (result.length < max) {
            require(System.nanoTime() < limit)
            val n = input.read()
            require(n >= 0)
            if (n == 10) return result.toString().removeSuffix("\r")
            // HTTP field values may contain obs-text (0x80..0xff), e.g. browser cookies.
            require(n == 9 || n == 13 || n in 32..255 && n != 127)
            result.append(n.toChar())
        }
        error("Request line exceeds limit")
    }

    private fun reply(socket: Socket, status: String, content: String, redirect: String? = null) {
        val body = content.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n" +
            "Content-Security-Policy: default-src 'none'; script-src 'nonce-$scriptNonce'; form-action https://github.com; base-uri 'none'; frame-ancestors 'none'\r\n" +
            (redirect?.let { "Location: $it\r\n" } ?: "") +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply { write(headers.toByteArray(Charsets.US_ASCII)); write(body); flush() }
    }

    override fun close() { server.close() }
}
