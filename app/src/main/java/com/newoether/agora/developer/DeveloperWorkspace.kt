package com.newoether.agora.developer

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

internal const val DEVELOPER_PREFIX = "developer-"
private val projectId = Regex("developer-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
internal fun isDeveloperProject(id: String?) = id != null && projectId.matches(id)

internal data class ProjectSearch(val hits: List<String>, val directories: List<String>, val skipped: List<String>, val next: Int?)
internal data class ProjectPage(val text: String, val revision: String, val next: Int?)

/** Only this owner mutates the private tree. Shell and model never receive a writable host path. */
internal class DeveloperWorkspace(base: File, id: String) {
    init { require(isDeveloperProject(id)) { "Invalid project ID" } }
    // Resolve only the trusted Android storage base; never follow project-directory links.
    private val root = File(File(base.canonicalFile, "developer-projects"), id).toPath()

    companion object {
        const val MAX_BYTES = 256 * 1024
        const val PAGE_CHARS = 4096
        private val gitWriters = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        private val locks = Array(32) { Any() }
    }

    private val apkRoot = File(base.canonicalFile, "developer-projects/$id")
    private val lock = locks[Math.floorMod(id.hashCode(), locks.size)]

    private fun resolve(name: String, allowRoot: Boolean = false): java.nio.file.Path {
        check(!Files.isSymbolicLink(root.parent) && !Files.isSymbolicLink(root)) { "Linked project directory" }
        Files.createDirectories(root)
        if (allowRoot && name.isEmpty()) return root
        val parts = validateParts(name)
        var target = root
        for (part in parts) {
            target = target.resolve(part)
            require(!Files.isSymbolicLink(target)) { "Symbolic links are unavailable" }
        }
        return target
    }

    internal fun linuxDirectory(): File = synchronized(lock) { resolve("", allowRoot = true).toFile() }

    internal suspend fun <T> whileGitWrites(action: suspend () -> T): T {
        val key = root.toString()
        synchronized(lock) { check(gitWriters.add(key)) { "Another Git operation is active" } }
        try { return action() } finally { synchronized(lock) { gitWriters.remove(key) } }
    }

    private fun requireEditable() = check(root.toString() !in gitWriters) { "Git is updating the project" }

    internal fun isEmptyForClone() = synchronized(lock) {
        val dir = resolve("", allowRoot = true)
        Files.newDirectoryStream(dir).use { !it.iterator().hasNext() }
    }

    internal fun requireEmptyForClone() = synchronized(lock) {
        check(isEmptyForClone()) { "Clone requires an empty project" }
    }

    internal fun publishClone(staged: File) = synchronized(lock) {
        requireEmptyForClone()
        require(staged.absoluteFile == staged.canonicalFile && Files.isDirectory(staged.toPath(), NOFOLLOW_LINKS) &&
            Files.isDirectory(staged.toPath().resolve(".git"), NOFOLLOW_LINKS)) { "Invalid staged checkout" }
        requirePortableGitMetadata(staged.toPath().resolve(".git"))
        Files.move(staged.toPath(), root, ATOMIC_MOVE, REPLACE_EXISTING)
        Unit
    }

    fun createAndroidDirectory(name: String, populate: (File) -> Unit, checkActive: () -> Unit) {
        require(validateParts(name).size == 1) { "Choose one new directory under the project root" }
        val destination = synchronized(lock) {
            requireEditable()
            resolve(name).also { require(!Files.exists(it, NOFOLLOW_LINKS)) { "Directory already exists" } }
        }
        val stage = Files.createTempDirectory(root.parent, ".agora-android-")
        try {
            populate(stage.toFile())
            synchronized(lock) {
                checkActive()
                requireEditable()
                check(resolve(name) == destination && !Files.exists(destination, NOFOLLOW_LINKS)) { "Destination changed" }
                Files.move(stage, destination, ATOMIC_MOVE)
            }
        } finally { stage.toFile().deleteRecursively() }
    }

    private fun validateParts(name: String): List<String> {
        require(name.length <= 512 && name.none { it.isISOControl() || it == '\\' }) { "Invalid path" }
        val parts = name.split('/')
        require(parts.size <= 32 && parts.all {
            it.isNotBlank() && it !in setOf(".", "..") && !it.equals(".git", true) &&
                !it.startsWith(".agora-") && it.toByteArray().size <= 200
        }) { "Use a relative project path" }
        return parts
    }

    /** Publish only after every entry has been checked and copied. Outside observers see one rename. */
    fun importZip(input: java.io.InputStream, stripRoot: Boolean = false) {
        synchronized(lock) { resolve("", allowRoot = true) }
        val stage = Files.createTempDirectory(root.parent, ".agora-import-")
        try {
            val archive = stage.resolve(".agora-input.zip")
            Files.newOutputStream(archive).use { copyBounded(input, it, 40L * 1024 * 1024) }
            val seen = mutableSetOf<String>()
            var total = 0L
            var files = 0
            var archiveRoot: String? = null
            java.util.zip.ZipFile(archive.toFile()).use { zip ->
                require(zip.size() in 1..4096) { "Expected 1 to 4096 ZIP entries" }
                for (entry in zip.entries()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val fullName = entry.name.removeSuffix("/")
                    val fullParts = validateParts(fullName)
                    val parts = if (stripRoot) {
                        val prefix = fullParts.first()
                        if (archiveRoot == null) archiveRoot = prefix
                        require(archiveRoot == prefix) { "Expected a single archive root" }
                        if (fullParts.size == 1) {
                            require(entry.isDirectory && entry.size == 0L) { "Invalid archive root" }
                            require(seen.add("")) { "Duplicate archive root" }
                            continue
                        }
                        fullParts.drop(1)
                    } else fullParts
                    val name = parts.joinToString("/")
                    require(seen.add(name)) { "Duplicate ZIP path" }
                    val target = parts.fold(stage) { dir, part -> dir.resolve(part) }
                    if (entry.isDirectory) {
                        require(entry.size == 0L) { "Directory entry contains data" }
                        Files.createDirectories(target)
                    } else {
                        val limit = minOf(4L * 1024 * 1024, 32L * 1024 * 1024 - total)
                        require(entry.size in 0..limit) { "ZIP size limit exceeded" }
                        Files.createDirectories(target.parent)
                        val checksum = java.util.zip.CRC32()
                        val size = zip.getInputStream(entry).use { stream ->
                            Files.newOutputStream(target, java.nio.file.StandardOpenOption.CREATE_NEW).use { out ->
                                copyBounded(java.util.zip.CheckedInputStream(stream, checksum), out, limit)
                            }
                        }
                        require(size == entry.size && checksum.value == entry.crc) { "Invalid ZIP checksum" }
                        total += size
                        files++
                    }
                }
            }
            Files.delete(archive)
            require(files > 0) { "No files in ZIP" }
            synchronized(lock) {
                requireEditable()
                check(Files.newDirectoryStream(root).use { !it.iterator().hasNext() }) { "Import requires an empty project" }
                Files.move(stage, root, ATOMIC_MOVE, REPLACE_EXISTING)
            }
        } finally {
            stage.toFile().deleteRecursively()
        }
    }

    private fun copyBounded(input: java.io.InputStream, output: java.io.OutputStream, limit: Long): Long {
        val buffer = ByteArray(16384)
        var size = 0L
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val n = input.read(buffer)
            if (n < 0) return size
            size += n
            require(size <= limit) { "ZIP size limit exceeded" }
            output.write(buffer, 0, n)
        }
    }

    private fun fileBytes(path: java.nio.file.Path): ByteArray {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) <= MAX_BYTES) {
            "Expected a regular file up to 256 KiB"
        }
        return Files.readAllBytes(path)
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    fun list(directory: String, offset: Int = 0): List<String> = synchronized(lock) {
        require(offset >= 0)
        val path = resolve(directory, allowRoot = true)
        Files.newDirectoryStream(path).use { entries ->
            entries.asSequence().filter {
                !Files.isSymbolicLink(it) && !it.fileName.toString().startsWith(".agora-") &&
                    !it.fileName.toString().equals(".git", true)
            }.map { it.fileName.toString() + if (Files.isDirectory(it, NOFOLLOW_LINKS)) "/" else "" }
                .sorted().drop(offset).take(100).toList()
        }
    }

    fun read(name: String, offset: Int = 0, limit: Int = PAGE_CHARS): ProjectPage = synchronized(lock) {
        val bytes = fileBytes(resolve(name))
        val text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        require('\u0000' !in text) { "Binary file" }
        require(offset in 0..text.length && limit in 2..MAX_BYTES) { "Invalid text range" }
        require(offset == text.length || !text[offset].isLowSurrogate()) { "Invalid Unicode offset" }
        var end = (offset + limit).coerceAtMost(text.length)
        if (end < text.length && text[end].isLowSurrogate()) end--
        ProjectPage(text.substring(offset, end), hash(bytes), end.takeIf { it < text.length })
    }

    /** Pin the opened inode before copying. A concurrent rename or symlink must never redirect the read. */
    fun copyApk(name: String, snapshot: File) {
        require(name.endsWith(".apk", ignoreCase = true))
        val path = synchronized(lock) { resolve(name) }
        val flags = android.system.OsConstants.O_RDONLY or android.system.OsConstants.O_NOFOLLOW or android.system.OsConstants.O_NONBLOCK
        val fd = android.system.Os.open(path.toString(), flags, 0)
        try {
            val stat = android.system.Os.fstat(fd)
            require(android.system.OsConstants.S_ISREG(stat.st_mode) && stat.st_size in 1..ProjectApkArtifact.MAX_APK_BYTES)
            android.os.ParcelFileDescriptor.dup(fd).use { pinned ->
                check(android.system.Os.readlink("/proc/self/fd/${pinned.fd}") == File(apkRoot, name).path) { "APK path changed" }
                java.io.FileInputStream(pinned.fileDescriptor).use { input ->
                    snapshot.outputStream().use { out ->
                        check(ProjectApkArtifact.copyBounded(input, out, stat.st_size) == stat.st_size) { "APK changed while copying" }
                    }
                }
            }
        } finally { android.system.Os.close(fd) }
    }

    /** One directory page per call; report the files skipped by the text search. */
    fun search(directory: String, query: String, offset: Int): ProjectSearch = synchronized(lock) {
        require(query.isNotBlank() && query.length <= 256) { "Search for 1 to 256 characters" }
        val entries = list(directory, offset)
        val hits = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val children = mutableListOf<String>()
        for (entry in entries.take(8)) {
            val name = if (directory.isEmpty()) entry else "$directory/$entry"
            if (entry.endsWith("/")) {
                children += name.dropLast(1)
                continue
            }
            val path = resolve(name)
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) > MAX_BYTES) {
                skipped += name
                continue
            }
            val text = try {
                StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(fileBytes(path))).toString()
            } catch (_: java.nio.charset.CharacterCodingException) {
                skipped += name
                continue
            }
            if ('\u0000' in text) { skipped += name; continue }
            val at = text.indexOf(query)
            if (at >= 0) hits += "$name @ $at"
        }
        ProjectSearch(hits, children, skipped, if (entries.size > 8) offset + 8 else null)
    }

    /** Reject stale or malformed revisions before prompting the owner; write checks again. */
    fun checkWriteRevision(name: String, expected: String) = synchronized(lock) {
        requireEditable()
        requireWriteRevision(resolve(name), expected)
    }

    private fun requireWriteRevision(path: java.nio.file.Path, expected: String) {
        val actual = if (Files.exists(path, NOFOLLOW_LINKS)) hash(fileBytes(path)) else "new"
        check(actual == expected) {
            if (actual == "new") "File does not exist. Retry project_write with expected=new."
            else "File exists or changed. Call project_read and use its returned revision."
        }
    }

    fun write(name: String, text: String, expected: String): String = synchronized(lock) {
        requireEditable()
        val bytes = text.toByteArray()
        require(bytes.size <= MAX_BYTES && '\u0000' !in text && bytes.toString(Charsets.UTF_8) == text) {
            "Expected UTF-8 text up to 256 KiB"
        }
        val path = resolve(name)
        requireWriteRevision(path, expected)
        Files.createDirectories(path.parent)
        val temporary = Files.createTempFile(path.parent, ".agora-", ".tmp")
        try {
            java.io.FileOutputStream(temporary.toFile()).use { it.write(bytes); it.fd.sync() }
            Files.move(temporary, path, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        hash(bytes)
    }

    /** The input file is opened under the same path rules as the editor. No shell expansion. */
    fun command(command: String, bin: File = File("/system/bin")): String = synchronized(lock) {
        val words = command.trim().split(Regex("\\s+"), limit = 2)
        val arg = words.getOrNull(1).orEmpty()
        val path = resolve(arg, allowRoot = true)
        val args = when (words.first()) {
            "pwd" -> { require(arg.isEmpty()); listOf("pwd") }
            "ls" -> {
                require(Files.isDirectory(path, NOFOLLOW_LINKS))
                listOf("ls", "-1", path.toString())
            }
            "wc", "sha256sum" -> {
                require(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) <= MAX_BYTES)
                listOf(words.first())
            }
            else -> error("Supported commands: pwd, ls [dir], wc file, sha256sum file")
        }
        val builder = ProcessBuilder(listOf(File(bin, args.first()).path) + args.drop(1))
            .directory(root.toFile()).redirectErrorStream(true)
        if (words.first() in listOf("wc", "sha256sum")) builder.redirectInput(path.toFile())
        val process = builder.start()
        try {
            process.outputStream.close()
            val output = ByteArray(8193)
            var count = 0
            process.inputStream.use { stream ->
                while (count < output.size) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val n = stream.read(output, count, output.size - count)
                    if (n < 0) break
                    count += n
                }
            }
            check(count < output.size) { "Output exceeds 8 KiB. Use paged project listing." }
            val result = String(output, 0, count, Charsets.UTF_8)
            val exit = process.waitFor()
            check(exit == 0) { "Exit $exit: $result" }
            result.trimEnd()
        } finally {
            process.destroyForcibly()
        }
    }
}

/** Reject PRoot's path-dependent hardlink emulation in Git metadata before relocation. */
internal fun requirePortableGitMetadata(git: java.nio.file.Path) {
    check(Files.isDirectory(git, NOFOLLOW_LINKS)) { "Invalid Git metadata directory" }
    Files.walkFileTree(git, object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
        private fun safe(path: java.nio.file.Path) {
            check(!path.fileName.toString().startsWith(".l2s.") &&
                !Files.isSymbolicLink(path)) { "Git metadata contains non-portable PRoot links" }
        }
        override fun preVisitDirectory(dir: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
            safe(dir)
            return java.nio.file.FileVisitResult.CONTINUE
        }
        override fun visitFile(file: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
            safe(file)
            check(attrs.isRegularFile) { "Invalid Git metadata file" }
            return java.nio.file.FileVisitResult.CONTINUE
        }
    })
}
