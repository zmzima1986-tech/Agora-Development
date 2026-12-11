package com.newoether.agora.developer

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipFile

/** No archive paths are used as destination paths; exactly one APK is accepted. */
internal object ProjectApkArtifact {
    const val MAX_ARCHIVE_BYTES = 256L * 1024 * 1024
    const val MAX_APK_BYTES = 256L * 1024 * 1024

    fun copyBounded(input: InputStream, output: OutputStream, limit: Long): Long {
        val buffer = ByteArray(32 * 1024)
        var size = 0L
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val n = input.read(buffer)
            if (n < 0) return size
            size += n
            require(size <= limit) { "Download exceeds declared size limit" }
            output.write(buffer, 0, n)
        }
    }

    fun sha256(file: File): String = file.inputStream().use { sha256(it) }

    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Check every uncompressed entry, including the manifest, with bounded memory and expansion. */
    fun verifyApk(file: File) {
        require(file.length() in 1..MAX_APK_BYTES) { "Invalid APK size" }
        ZipFile(file).use { apk ->
            require(apk.size() in 1..32768) { "Invalid APK entry count" }
            val manifest = apk.getEntry("AndroidManifest.xml")
            require(manifest != null && !manifest.isDirectory && manifest.size > 0) { "Missing or empty APK manifest" }
            val names = HashSet<String>()
            var remaining = 1024L * 1024 * 1024
            val buffer = ByteArray(32 * 1024)
            for (entry in apk.entries()) {
                require(names.add(entry.name) && entry.size in 0..remaining) { "Duplicate or oversized APK entry" }
                remaining -= entry.size
                var count = 0L
                val crc = CRC32()
                apk.getInputStream(entry).use { stream ->
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val size = stream.read(buffer)
                        if (size < 0) break
                        count += size
                        require(count <= entry.size) { "Invalid uncompressed size" }
                        crc.update(buffer, 0, size)
                    }
                }
                check(count == entry.size && crc.value == entry.crc) { "APK entry checksum mismatch" }
            }
        }
    }

    fun extract(archive: File, output: File) {
        require(archive.length() in 1..MAX_ARCHIVE_BYTES)
        require(output.parentFile.isDirectory && !Files.isSymbolicLink(output.parentFile.toPath()))
        val temp = File.createTempFile("apk-", ".tmp", output.parentFile)
        try {
            ZipFile(archive).use { zip ->
                require(zip.size() in 1..1024) { "Invalid artifact archive" }
                val entries = zip.entries().toList()
                for (entry in entries) {
                    val path = entry.name.removeSuffix("/")
                    require(path.isNotBlank() && path.length <= 512 && path.none { it.isISOControl() || it == '\\' } &&
                        path.split('/').all { it.isNotBlank() && it !in setOf(".", "..") }) { "Unsafe artifact entry" }
                }
                val apks = entries.filter { !it.isDirectory && it.name.endsWith(".apk", ignoreCase = true) }
                require(apks.size == 1) { "Artifact must contain exactly one APK" }
                val apk = apks.single()
                require(apk.size in 1..MAX_APK_BYTES)
                val crc = CRC32()
                val size = zip.getInputStream(apk).use { input ->
                    temp.outputStream().use { out -> copyBounded(CheckedInputStream(input, crc), out, apk.size) }
                }
                check(size == apk.size && crc.value == apk.crc) { "APK archive checksum mismatch" }
            }
            verifyApk(temp)
            Files.move(temp.toPath(), output.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { temp.delete() }
    }
}
