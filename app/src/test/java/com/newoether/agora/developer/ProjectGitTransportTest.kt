package com.newoether.agora.developer

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectGitTransportTest {
    @get:Rule val folder = TemporaryFolder()

    private fun rejected(block: () -> Unit) = assertTrue(runCatching(block).isFailure)

    /** Runs only when the independent tester invokes this suite. All remotes are temporary directories. */
    private fun git(dir: File, vararg args: String, input: ByteArray = byteArrayOf()): ByteArray {
        val out = folder.newFile()
        val err = folder.newFile()
        val builder = ProcessBuilder(listOf("git") + args).directory(dir).redirectOutput(out).redirectError(err)
        builder.environment().apply {
            keys.filter { it.startsWith("GIT_") }.toList().forEach { remove(it) }
            put("GIT_CONFIG_GLOBAL", "/dev/null")
            put("GIT_CONFIG_NOSYSTEM", "1")
            put("GIT_TERMINAL_PROMPT", "0")
        }
        val process = builder.start()
        try {
            process.outputStream.use { it.write(input) }
            check(process.waitFor(15, TimeUnit.SECONDS)) { "Git timed out" }
            check(process.exitValue() == 0) { err.readText() }
            return out.readBytes()
        } finally { process.destroyForcibly() }
    }

    private fun gitText(dir: File, vararg args: String) = git(dir, *args).decodeToString().trim()

    @Test fun trustedBaseAliasIsAllowedButStagingSymlinksAreRejected() {
        val real = folder.newFolder("real")
        val alias = File(folder.root, "alias")
        java.nio.file.Files.createSymbolicLink(alias.toPath(), real.toPath())
        val project = "developer-" + UUID.randomUUID().toString()
        val parent = projectGitStageParent(alias, project, create = true)
        assertEquals(File(real.canonicalFile, "developer-git-transfer/$project"), parent)
        val stage = java.nio.file.Files.createTempDirectory(parent.toPath(), "operation-").toFile()
        requireProjectGitStage(alias, project, stage)
        val link = File(parent, "operation-link")
        java.nio.file.Files.createSymbolicLink(link.toPath(), stage.toPath())
        rejected { requireProjectGitStage(alias, project, link) }
        val other = "developer-" + UUID.randomUUID().toString()
        java.nio.file.Files.createSymbolicLink(File(parent.parentFile, other).toPath(), parent.toPath())
        rejected { projectGitStageParent(alias, other, create = true) }
    }

    @Test fun opaqueGitHubCredentialsAcceptNewLengthWithoutControlCharacters() {
        assertTrue(validGitHubCredential("ghs_" + "a".repeat(516)))
        assertTrue(validGitHubCredential("ghs_" + "a".repeat(36)))
        assertFalse(validGitHubCredential("ghs_a\r\nb"))
        assertFalse(validGitHubCredential("ghs_a b"))
        assertFalse(validGitHubCredential("a".repeat(4097)))
    }

    @Test fun binaryCloneAndSingleRefPushAgainstLocalGitServices() {
        val source = folder.newFolder("source")
        val checkout = folder.newFolder("checkout")
        val bare = folder.newFolder("remote.git")
        git(source, "init", "-b", "dev")
        git(source, "config", "user.name", "Fixture")
        git(source, "config", "user.email", "fixture@localhost")
        val binary = ByteArray(4096) { it.toByte() }
        File(source, "sample.bin").writeBytes(binary)
        git(source, "add", "sample.bin")
        git(source, "commit", "-m", "binary fixture")
        val old = gitText(source, "rev-parse", "HEAD")
        git(source, "clone", "--bare", ".", bare.path)
        git(checkout, "init")
        val download = git(bare, "upload-pack", "--stateless-rpc", ".", input = ProjectGitWire.fetchRequest(old))
        val stream = download.inputStream()
        with(ProjectGitWire) { assertEquals("NAK\n", stream.packet()!!.decodeToString()) }
        git(checkout, "index-pack", "--stdin", "--strict", input = stream.readBytes())
        git(checkout, "checkout", "--detach", old)
        assertArrayEquals(binary, File(checkout, "sample.bin").readBytes())

        File(source, "new.txt").writeText("изменение")
        git(source, "add", "new.txt")
        git(source, "commit", "-m", "update")
        val new = gitText(source, "rev-parse", "HEAD")
        val commit = git(source, "cat-file", "commit", new)
        val proof = "${commit.size}\n".toByteArray() + commit
        verifyProjectGitAncestry(proof.inputStream(), old, new)
        rejected { verifyProjectGitAncestry(proof.inputStream(), new, old) }

        val pack = git(source, "pack-objects", "--stdout", "--revs", input = "$new\n^$old\n".toByteArray())
        val file = folder.newFile().also { it.writeBytes(pack) }
        verifyProjectGitPack(file)
        val request = ProjectGitWire.updateRequest("dev", old, new) + pack
        val response = git(bare, "receive-pack", "--stateless-rpc", ".", input = request)
        ProjectGitWire.requirePushStatus(response.inputStream(), "refs/heads/dev")
        assertEquals(new, gitText(bare, "rev-parse", "refs/heads/dev"))
        val stale = git(bare, "receive-pack", "--stateless-rpc", ".", input = request)
        rejected { ProjectGitWire.requirePushStatus(stale.inputStream(), "refs/heads/dev") }
        file.writeBytes(pack.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() })
        rejected { verifyProjectGitPack(file) }
    }

    @Test fun malformedPacketsAndUnacknowledgedPushFailClosed() {
        with(ProjectGitWire) {
            for (s in listOf("0003", "+000", "0008ab", "bad!", "00")) {
                rejected { s.byteInputStream().packet() }
            }
            val unpack = packet("unpack ok\n")
            for (line in listOf("ok refs/heads/other\n", "ng refs/heads/dev denied\n")) {
                rejected { requirePushStatus((unpack + packet(line) + "0000".toByteArray()).inputStream(), "refs/heads/dev") }
            }
            val out = ByteArrayOutputStream()
            rejected { copyGitBytes(byteArrayOf(1, 2).inputStream(), out, 1) }
            val sha = "1".repeat(40)
            for (branch in listOf("../bad", "dev\nrefs/heads/main", "dev\u0000other")) {
                rejected { updateRequest(branch, sha, "2".repeat(40)) }
            }
            rejected { updateRequest("dev", sha, "0".repeat(40)) }
            rejected { updateRequest("dev", "0".repeat(40), sha) }
        }
        for (slug in listOf("evil.example/x/y", "user@host/repo", "owner/..", "owner/repo?x")) {
            rejected { ProjectGitWire(slug, "synthetic") }
        }
    }

    @Test fun cloneNeverReplacesFilesCreatedDuringDownload() {
        val store = DeveloperWorkspace(folder.root, DEVELOPER_PREFIX + UUID.randomUUID())
        store.requireEmptyForClone()
        val staged = folder.newFolder("staged")
        check(File(staged, ".git").mkdir())
        store.write("mine.txt", "keep", "new")
        rejected { store.publishClone(staged) }
        assertEquals("keep", store.read("mine.txt").text)
        assertTrue(staged.exists())
    }
}
