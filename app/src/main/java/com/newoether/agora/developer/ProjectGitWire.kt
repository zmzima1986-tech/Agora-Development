package com.newoether.agora.developer

import android.util.Base64
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Git v0 smart HTTP, single bound GitHub origin. Only the Android process authenticates. */
internal class ProjectGitWire(private val repo: String, private val token: String) {
    init {
        require(validGitHubCredential(token))
        require(repo.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}")) && repo.substringAfter('/') !in setOf(".", ".."))
    }

    private fun open(service: String, advertise: Boolean): HttpURLConnection {
        require(service in setOf("git-upload-pack", "git-receive-pack"))
        val suffix = if (advertise) "info/refs?service=$service" else service
        return (URL("https://github.com/$repo.git/$suffix").openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 15000
            readTimeout = 40000
            val auth = Base64.encodeToString("x-access-token:$token".toByteArray(), Base64.NO_WRAP)
            setRequestProperty("Authorization", "Basic $auth")
            setRequestProperty("Accept", "application/x-$service-" + if (advertise) "advertisement" else "result")
            if (!advertise) {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/x-$service-request")
            }
        }
    }

    private fun body(c: HttpURLConnection, type: String): InputStream {
        check(c.responseCode == 200 && c.contentType?.substringBefore(';') == type) {
            "GitHub smart HTTP rejected the request (HTTP ${c.responseCode})"
        }
        return c.inputStream.buffered()
    }

    fun advertised(branch: String, service: String): String {
        val ref = "refs/heads/" + validateGitHubBranch(branch)
        val c = open(service, true)
        try {
            body(c, "application/x-$service-advertisement").use { input ->
                check(input.packet()?.toString(Charsets.UTF_8) == "# service=$service\n" && input.packet() == null)
                repeat(100000) {
                    val advertised = input.packet()?.toString(Charsets.UTF_8)?.trimEnd('\n')
                        ?: error("Branch is absent on GitHub")
                    if (it == 0 && service == "git-receive-pack") {
                        require("report-status" in advertised.substringAfter('\u0000', "").split(' ')) {
                            "GitHub does not advertise push status"
                        }
                    }
                    val line = advertised.substringBefore('\u0000')
                    if (line.substringAfter(' ') == ref) return validateGitHubSha(line.substringBefore(' '))
                }
                error("Git advertisement exceeds limit")
            }
        } finally { c.disconnect() }
    }

    fun fetch(branch: String, expected: String, pack: File) {
        val sha = validateGitHubSha(expected)
        check(advertised(branch, "git-upload-pack") == sha) { "Remote branch moved" }
        val c = open("git-upload-pack", false)
        try {
            val request = fetchRequest(sha)
            c.setFixedLengthStreamingMode(request.size)
            c.outputStream.use { it.write(request) }
            body(c, "application/x-git-upload-pack-result").use { input ->
                check(input.packet()?.toString(Charsets.UTF_8) == "NAK\n") { "Unsupported Git negotiation" }
                pack.outputStream().use { out -> copyGitBytes(input, out, MAX_PACK) }
            }
        } finally { c.disconnect() }
    }

    fun push(branchName: String, old: String, new: String, pack: File) {
        val branch = validateGitHubBranch(branchName)
        validateGitHubSha(old)
        validateGitHubSha(new)
        require(old != new && old != "0".repeat(40) && new != "0".repeat(40))
        check(advertised(branch, "git-receive-pack") == old) { "Remote branch moved; refresh its SHA" }
        val ref = "refs/heads/$branch"
        val command = updateRequest(branch, old, new)
        val length = pack.length()
        require(length in 32..MAX_PACK)
        val c = open("git-receive-pack", false)
        try {
            c.setFixedLengthStreamingMode(length + command.size)
            c.outputStream.use { out ->
                out.write(command)
                pack.inputStream().use { copyGitBytes(it, out, length) }
            }
            body(c, "application/x-git-receive-pack-result").use { input ->
                requirePushStatus(input, ref)
            }
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            throw java.io.IOException("Push not confirmed. Read the remote branch SHA before retrying.", e)
        } finally { c.disconnect() }
    }

    companion object {
        const val MAX_PACK = 512L * 1024 * 1024
        fun fetchRequest(sha: String) = packet("want ${validateGitHubSha(sha)}\n") + "0000".toByteArray() + packet("done\n")

        fun updateRequest(branch: String, old: String, new: String): ByteArray {
            require(old != new && old != "0".repeat(40) && new != "0".repeat(40))
            val ref = "refs/heads/" + validateGitHubBranch(branch)
            return packet("${validateGitHubSha(old)} ${validateGitHubSha(new)} $ref\u0000report-status\n") + "0000".toByteArray()
        }

        fun requirePushStatus(input: InputStream, ref: String) {
            check(input.packet()?.toString(Charsets.UTF_8) == "unpack ok\n") { "GitHub rejected the pack" }
            check(input.packet()?.toString(Charsets.UTF_8) == "ok $ref\n") { "GitHub rejected the branch update" }
            check(input.packet() == null) { "Unexpected receive-pack status" }
        }

        fun packet(line: String): ByteArray {
            val data = line.toByteArray()
            require(data.size <= 65516)
            return (data.size + 4).toString(16).padStart(4, '0').toByteArray() + data
        }
        fun InputStream.packet(): ByteArray? {
            fun bytes(size: Int): ByteArray {
                val result = ByteArray(size)
                var n = 0
                while (n < size) {
                    val read = read(result, n, size - n)
                    if (read < 0) throw EOFException("Incomplete Git response")
                    n += read
                }
                return result
            }
            val digits = bytes(4).toString(Charsets.US_ASCII)
            require(digits.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
            val n = digits.toInt(16)
            if (n == 0) return null
            require(n in 4..65520)
            return bytes(n - 4)
        }
        fun copyGitBytes(input: InputStream, output: OutputStream, limit: Long) {
            val buf = ByteArray(65536)
            var total = 0L
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val count = input.read(buf)
                if (count < 0) return
                total += count
                require(total <= limit) { "Git transfer exceeds limit" }
                output.write(buf, 0, count)
            }
        }
    }
}
