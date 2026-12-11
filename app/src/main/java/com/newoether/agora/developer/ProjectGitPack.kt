package com.newoether.agora.developer

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

internal fun openGuestGitFile(stage: File, name: String): InputStream {
    require(name in setOf("proof", "outgoing.pack") && stage.canonicalFile == stage.absoluteFile)
    val closeOnExec = if (android.os.Build.VERSION.SDK_INT >= 27) OsConstants.O_CLOEXEC else 0
    val fd = Os.open(File(stage, name).path,
        OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or closeOnExec, 0)
    try {
        val stat = Os.fstat(fd)
        require(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L) { "Invalid Git staging file" }
        return ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd))
    } finally { Os.close(fd) }
}

internal fun verifyProjectGitPack(file: File) {
    val size = file.length()
    require(size in 32L..ProjectGitWire.MAX_PACK)
    val sha = MessageDigest.getInstance("SHA-1")
    DataInputStream(file.inputStream().buffered()).use { input ->
        val header = ByteArray(12)
        input.readFully(header)
        val fields = java.nio.ByteBuffer.wrap(header)
        require(fields.int == 0x5041434b && fields.int in 2..3) { "Invalid Git pack header" }
        sha.update(header)
        var remaining = size - header.size - 20
        val buf = ByteArray(65536)
        while (remaining > 0) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val n = minOf(remaining, buf.size.toLong()).toInt()
            input.readFully(buf, 0, n)
            sha.update(buf, 0, n)
            remaining -= n
        }
        val trailer = ByteArray(20)
        input.readFully(trailer)
        require(MessageDigest.isEqual(sha.digest(), trailer) && input.read() == -1) { "Invalid Git pack trailer" }
    }
}
