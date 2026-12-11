package com.newoether.agora.developer

import java.io.DataInputStream
import java.io.InputStream
import java.security.MessageDigest

/** Verify a path of real commit objects from the approved new tip to the old tip.
 * A guest exit code or a replace/graft view cannot authorize a non-fast-forward update. */
internal fun verifyProjectGitAncestry(input: InputStream, old: String, new: String) {
    validateGitHubSha(old)
    validateGitHubSha(new)
    val reachable = hashSetOf(new)
    val stream = DataInputStream(input.buffered())
    var remaining = 8 * 1024 * 1024
    repeat(4096) {
        if (old in reachable) return
        val sizeText = StringBuilder()
        while (true) {
            val byte = stream.read()
            if (byte == 10) break
            require(byte in 48..57 && sizeText.length < 8) { "Invalid commit proof" }
            sizeText.append(byte.toChar())
        }
        val count = sizeText.toString().toInt()
        require(count in 1..minOf(remaining, 1024 * 1024))
        remaining -= count
        val raw = ByteArray(count)
        stream.readFully(raw)
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update("commit $count\u0000".toByteArray())
        val oid = digest.digest(raw).joinToString("") { "%02x".format(it) }
        if (reachable.remove(oid)) {
            val lines = raw.toString(Charsets.ISO_8859_1).lineSequence().iterator()
            require(lines.hasNext() && lines.next().matches(Regex("tree [0-9a-f]{40}")))
            while (lines.hasNext()) {
                val line = lines.next()
                if (!line.startsWith("parent ")) break
                reachable.add(validateGitHubSha(line.removePrefix("parent ")))
            }
        }
    }
    check(old in reachable) { "Fast-forward proof exceeds limit" }
}
