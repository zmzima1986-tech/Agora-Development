package com.newoether.agora.developer

import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeveloperWorkspaceTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = DEVELOPER_PREFIX + UUID.randomUUID()
    private fun workspace() = DeveloperWorkspace(folder.root, id)
    private fun rejected(block: () -> Unit) = assertTrue(runCatching(block).isFailure)

    @Test fun writeReadAndReopen() {
        val store = workspace()
        val revision = store.write("src/Main.kt", "Привет", "new")
        assertEquals(listOf("src/"), store.list(""))
        assertEquals(listOf("Main.kt"), store.list("src"))
        assertEquals(ProjectPage("Привет", revision, null), workspace().read("src/Main.kt"))
    }

    @Test fun staleWritesKeepCurrentContents() {
        val store = workspace()
        val first = store.write("a", "1", "new")
        store.write("a", "2", first)
        rejected { store.write("a", "3", first) }
        rejected { store.write("a", "3", "new") }
        assertEquals("2", store.read("a").text)
    }

    @Test fun pagesPreserveUnicode() {
        val value = "a".repeat(4095) + "🙂ещё"
        val store = workspace()
        store.write("a", value, "new")
        val page = store.read("a")
        assertEquals(value, page.text + store.read("a", page.next!!).text)
        rejected { store.read("a", 4096) }
        rejected { store.read("a", -1) }
    }

    @Test fun projectsAndPathsAreIsolated() {
        val store = workspace()
        store.write("only-here", "private", "new")
        val other = DeveloperWorkspace(folder.root, DEVELOPER_PREFIX + UUID.randomUUID())
        rejected { other.read("only-here") }
        rejected { DeveloperWorkspace(folder.root, "../other") }
        for (path in listOf("../x", "/x", "./x", "a//b", ".git/config", ".agora-stage", "a\\b")) {
            rejected { store.write(path, "x", "new") }
        }
        val root = File(folder.root, "developer-projects/$id")
        Files.createSymbolicLink(File(root, "outside").toPath(), folder.root.toPath())
        rejected { store.write("outside/escape", "x", "new") }
        rejected { store.read("outside") }
        assertFalse(File(folder.root, "escape").exists())
    }

    @Test fun unsupportedDataIsRejected() {
        val store = workspace()
        rejected { store.write("a", "x".repeat(DeveloperWorkspace.MAX_BYTES + 1), "new") }
        rejected { store.write("a", "a\u0000b", "new") }
        store.list("")
        File(folder.root, "developer-projects/$id/binary").writeBytes(byteArrayOf(-1))
        rejected { store.read("binary") }
    }

    @Test fun competingWritersCannotOverwriteSameRevision() {
        val token = workspace().write("a", "base", "new")
        val pool = Executors.newFixedThreadPool(2)
        try {
            val start = CountDownLatch(1)
            val tasks = (1..2).map { n ->
                pool.submit<Boolean> { start.await(); runCatching { workspace().write("a", "$n", token) }.isSuccess }
            }
            start.countDown()
            assertEquals(1, tasks.count { it.get() })
        } finally { pool.shutdownNow() }
    }

    private fun zip(vararg entries: Pair<String, String>): java.io.InputStream {
        val bytes = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, data) ->
                zip.putNextEntry(java.util.zip.ZipEntry(name))
                zip.write(data.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray().inputStream()
    }

    @Test fun importPublishesOnlyCompleteArchives() {
        val store = workspace()
        val incomplete = zip("looks-ok" to "a").readBytes().dropLast(8).toByteArray()
        rejected { store.importZip(incomplete.inputStream()) }
        rejected { store.importZip(zip("good" to "a", "../bad" to "b")) }
        assertTrue(store.list("").isEmpty())
        rejected { store.importZip(zip("big" to "0".repeat(4 * 1024 * 1024 + 1))) }
        assertTrue(store.list("").isEmpty())
        store.importZip(zip("src/code" to "Привет"))
        assertEquals("Привет", store.read("src/code").text)
        rejected { store.importZip(zip("other" to "b")) }
        assertEquals(listOf("src/"), store.list(""))
    }

    @Test fun githubSnapshotStripsExactlyOneCommonDirectory() {
        val store = workspace()
        rejected { store.importZip(zip("owner-repo-a/src/a" to "a", "other/src/b" to "b"), stripRoot = true) }
        rejected { store.importZip(zip("owner-repo-a/../escape" to "bad"), stripRoot = true) }
        rejected { store.importZip(zip("owner-repo-a/.git/config" to "bad"), stripRoot = true) }
        assertTrue(store.list("").isEmpty())
        store.importZip(zip("owner-repo-a/src/code" to "Привет", "owner-repo-a/README.md" to "readme"), stripRoot = true)
        assertEquals("Привет", store.read("src/code").text)
        assertEquals(listOf("README.md", "src/"), store.list(""))
        rejected { store.importZip(zip("owner-repo-b/new" to "x"), stripRoot = true) }
        assertEquals("Привет", store.read("src/code").text)
    }

    @Test fun searchPaginatesAndReportsSubdirectories() {
        val store = workspace()
        (0..9).forEach { store.write("f$it", "a needle", "new") }
        store.write("sub/file", "test", "new")
        val first = store.search("", "needle", 0)
        assertEquals(8, first.hits.size)
        val last = store.search("", "needle", first.next!!)
        assertEquals(listOf("f8 @ 2", "f9 @ 2"), last.hits)
        assertEquals(listOf("sub"), last.directories)
        assertNull(last.next)
    }

    @Test fun commandsRunWithoutShellExpansion() {
        val store = workspace()
        val bin = File("/usr/bin")
        val revision = store.write("x y", "hi\n", "new")
        assertTrue(store.command("sha256sum x y", bin).startsWith(revision))
        assertEquals("1", store.command("wc x y", bin).trim().split(Regex("\\s+")).first())
        rejected { store.command("sh -c whoami", bin) }
        rejected { store.command("wc ../secret", bin) }
        rejected { store.command("ls /", bin) }
    }

    @Test fun trustedBaseAliasesShareGitWriteGuard() {
        val real = folder.newFolder("private")
        val alias = File(folder.root, "alias")
        Files.createSymbolicLink(alias.toPath(), real.toPath())
        val first = DeveloperWorkspace(real, id)
        val second = DeveloperWorkspace(alias, id)
        kotlinx.coroutines.runBlocking {
            first.whileGitWrites {
                rejected { second.write("file", "blocked", "new") }
            }
        }
        second.write("file", "allowed", "new")
        assertEquals("allowed", first.read("file").text)
    }

    @Test fun portableGitMetadataRejectsProotArtifactsAndLinks() {
        val git = folder.newFolder("git").toPath()
        val objects = Files.createDirectories(git.resolve("objects"))
        val pack = Files.createDirectories(objects.resolve("pack"))
        Files.write(pack.resolve("pack-test.pack"), byteArrayOf(1))
        requirePortableGitMetadata(git)

        val artifact = Files.createFile(pack.resolve(".l2s.tmp_test"))
        rejected { requirePortableGitMetadata(git) }
        Files.delete(artifact)

        val link = Files.createSymbolicLink(pack.resolve("pack-linked.idx"), pack.resolve("pack-test.pack"))
        rejected { requirePortableGitMetadata(git) }
        Files.delete(link)
        requirePortableGitMetadata(git)
    }

    @Test fun clonePublicationRejectsNonportableMetadataWithoutMovingCheckout() {
        val store = workspace()
        val stage = folder.newFolder("checkout")
        val git = Files.createDirectory(stage.toPath().resolve(".git"))
        Files.createFile(git.resolve(".l2s.tmp_test"))
        File(stage, "README.md").writeText("source")
        rejected { store.publishClone(stage) }
        assertTrue(store.isEmptyForClone())
        assertEquals("source", File(stage, "README.md").readText())
        Files.delete(git.resolve(".l2s.tmp_test"))
        store.publishClone(stage)
        assertEquals("source", store.read("README.md").text)
    }
}
