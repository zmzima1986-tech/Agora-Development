package com.newoether.agora.developer

import com.newoether.agora.sandbox.SandboxManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.FileVisitResult
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

internal class ProjectGitTransfer(private val base: File, private val projectId: String,
    private val sandbox: SandboxManager, private val repo: String, token: String) {
    private val wire = ProjectGitWire(repo, token)
    private val url = "https://github.com/$repo.git"

    private suspend fun <T> staged(block: suspend (File) -> T): T {
        require(isDeveloperProject(projectId))
        check(sandbox.isAvailableSync()) { "Install the F-Droid Linux sandbox and Git first" }
        val parent = File(base, "developer-git-transfer/$projectId").toPath()
        Files.createDirectories(parent)
        val stage = Files.createTempDirectory(parent, "operation-")
        try { return block(stage.toFile()) }
        finally {
            // A checked-out symlink can point outside staging. Never follow it during cleanup.
            Files.walkFileTree(stage, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            })
        }
    }

    private val setup = """
        set -eu
        export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 GIT_TERMINAL_PROMPT=0 GIT_NO_REPLACE_OBJECTS=1
        g() { git -c core.hooksPath=/dev/null -c core.fsmonitor=false -c submodule.recurse=false "${'$'}@"; }
    """.trimIndent()

    suspend fun clone(branchName: String, expected: String): JSONObject = staged { stage ->
        val branch = validateGitHubBranch(branchName)
        val sha = validateGitHubSha(expected)
        val workspace = DeveloperWorkspace(base, projectId)
        workspace.requireEmptyForClone()
        runInterruptible(Dispatchers.IO) { wire.fetch(branch, sha, File(stage, "incoming.pack")) }
        currentCoroutineContext().ensureActive()
        val script = """
            $setup
            g init --template= .
            g index-pack --stdin --strict < /mnt/agora-wire/incoming.pack
            g remote add origin '$url'
            g update-ref 'refs/remotes/origin/$branch' '$sha'
            g checkout --no-recurse-submodules -b '$branch' '$sha'
            g branch --set-upstream-to='origin/$branch' '$branch'
            test "${'$'}(g rev-parse HEAD)" = '$sha'
        """.trimIndent()
        sandbox.projectGitStep(projectId, stage, true, script)
        JSONObject().put("action", "clone").put("repository", repo).put("branch", branch).put("head", sha)
            .put("submodules_initialized", false)
    }
}
