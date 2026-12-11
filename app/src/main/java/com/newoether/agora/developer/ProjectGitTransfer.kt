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
        require(parent.toFile().canonicalFile == parent.toFile().absoluteFile) { "Invalid Git staging directory" }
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
        unset GIT_CONFIG_COUNT GIT_CONFIG_PARAMETERS GIT_OBJECT_DIRECTORY GIT_ALTERNATE_OBJECT_DIRECTORIES GIT_INDEX_FILE GIT_COMMON_DIR GIT_NAMESPACE
        g() { git -c core.hooksPath=/dev/null -c core.fsmonitor=false -c submodule.recurse=false "${'$'}@"; }
    """.trimIndent()

    private fun localGuard(branch: String, head: String) = """
        $setup
        test -d .git
        test ! -L .git
        export GIT_DIR=.git GIT_WORK_TREE=.
        test "$(g config --local --get-all remote.origin.url)" = '$url' || exit 41
        test "$(g symbolic-ref HEAD)" = 'refs/heads/$branch' || exit 42
        test "$(g rev-parse HEAD)" = '$head' || exit 43
        for state in MERGE_HEAD CHERRY_PICK_HEAD REVERT_HEAD rebase-apply rebase-merge sequencer index.lock; do
            test ! -e ".git/${'$'}state"
        done
        test ! -e .git/info/grafts
        test ! -e .git/shallow
        test ! -e .git/objects/info/alternates
        test ! -e .git/objects/info/http-alternates
        test ! -L .git/objects
        test ! -L .git/refs
        test ! -L .git/config
        test -z "$(g config --local --get-all core.worktree || true)"
        config_keys=$(g config --local --name-only --list)
        if printf '%s\n' "${'
    """.trimIndent()

    suspend fun push(branchName: String, localHead: String, remoteHead: String, revalidate: suspend () -> Unit): JSONObject = staged { stage ->
        val branch = validateGitHubBranch(branchName)
        val new = validateGitHubSha(localHead)
        val old = validateGitHubSha(remoteHead)
        require(old != new) { "Tips already match" }
        val script = """
            ${localGuard(branch, new)}
            g merge-base --is-ancestor '$old' '$new' || exit 45
            g rev-list --topo-order --ancestry-path --max-count=4096 '$old..$new' > /mnt/agora-wire/revisions
            (
                ulimit -f 16384
                while read -r oid; do
                    g cat-file -s "${'$'}oid"
                    g cat-file commit "${'$'}oid"
                done < /mnt/agora-wire/revisions
            ) > /mnt/agora-wire/proof
            (
                ulimit -f 1048576
                printf '%s\n' '$new' '^$old' | g pack-objects --stdout --revs
            ) > /mnt/agora-wire/outgoing.pack
        """.trimIndent()
        sandbox.projectGitStep(projectId, stage, false, script)
        runInterruptible(Dispatchers.IO) {
            openGuestGitFile(stage, "proof").use { verifyProjectGitAncestry(it, old, new) }
        }
        // The guest may change its output after it exits. Authorize and send one private snapshot.
        val snapshot = File.createTempFile("git-pack-", ".tmp", base)
        try {
            runInterruptible(Dispatchers.IO) {
                openGuestGitFile(stage, "outgoing.pack").use { input ->
                    snapshot.outputStream().use { out -> ProjectGitWire.copyGitBytes(input, out, ProjectGitWire.MAX_PACK) }
                }
                verifyProjectGitPack(snapshot)
            }
            revalidate()
            currentCoroutineContext().ensureActive()
            runInterruptible(Dispatchers.IO) { wire.push(branch, old, new, snapshot) }
        } finally { snapshot.delete() }
        // A remote success stands even if the user switched local branches during upload.
        val tracked = try {
            val tracking = "refs/remotes/origin/$branch"
            sandbox.projectGitStep(projectId, stage, false, """
                ${localGuard(branch, new)}
                g update-ref --no-deref '$tracking' '$new' '$old'
            """.trimIndent())
            true
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
        JSONObject().put("action", "push").put("repository", repo).put("branch", branch).put("head", new)
            .put("tracking_updated", tracked)
    }

    suspend fun pull(branchName: String, localHead: String, remoteHead: String): JSONObject = staged { stage ->
        val branch = validateGitHubBranch(branchName)
        val old = validateGitHubSha(localHead)
        val new = validateGitHubSha(remoteHead)
        runInterruptible(Dispatchers.IO) { wire.fetch(branch, new, File(stage, "incoming.pack")) }
        currentCoroutineContext().ensureActive()
        val script = """
            ${localGuard(branch, old)}
            dirty=$(g status --porcelain --untracked-files=all --ignore-submodules=none)
            test -z "${'$'}dirty" || exit 44
            g index-pack --stdin --strict < /mnt/agora-wire/incoming.pack
            g merge-base --is-ancestor '$old' '$new' || exit 45
            g -c merge.autoStash=false merge --ff-only --no-overwrite-ignore --no-edit '$new'
            test "$(g rev-parse HEAD)" = '$new'
            g update-ref --no-deref 'refs/remotes/origin/$branch' '$new'
        """.trimIndent()
        DeveloperWorkspace(base, projectId).whileGitWrites {
            sandbox.projectGitStep(projectId, stage, false, script)
        }
        JSONObject().put("action", "pull").put("branch", branch).put("head", new)
    }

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
            g update-ref --no-deref 'refs/remotes/origin/$branch' '$sha'
            g checkout --no-recurse-submodules -b '$branch' '$sha'
            g branch --set-upstream-to='origin/$branch' '$branch'
            test "${'$'}(g rev-parse HEAD)" = '$sha'
        """.trimIndent()
        sandbox.projectGitStep(projectId, stage, true, script)
        JSONObject().put("action", "clone").put("repository", repo).put("branch", branch).put("head", sha)
            .put("submodules_initialized", false)
    }
}
}config_keys" | grep -Eiq '^(include\.|includeif\.|filter\.|diff\..*\.command$|merge\..*\.driver$|core\.(sshcommand|fsmonitor|hookspath|gitproxy)$)'; then
            exit 46
        fi
    """.trimIndent()

    suspend fun push(branchName: String, localHead: String, remoteHead: String, revalidate: suspend () -> Unit): JSONObject = staged { stage ->
        val branch = validateGitHubBranch(branchName)
        val new = validateGitHubSha(localHead)
        val old = validateGitHubSha(remoteHead)
        require(old != new) { "Tips already match" }
        val script = """
            ${localGuard(branch, new)}
            g merge-base --is-ancestor '$old' '$new' || exit 45
            g rev-list --topo-order --ancestry-path --max-count=4096 '$old..$new' > /mnt/agora-wire/revisions
            (
                ulimit -f 16384
                while read -r oid; do
                    g cat-file -s "${'$'}oid"
                    g cat-file commit "${'$'}oid"
                done < /mnt/agora-wire/revisions
            ) > /mnt/agora-wire/proof
            (
                ulimit -f 1048576
                printf '%s\n' '$new' '^$old' | g pack-objects --stdout --revs
            ) > /mnt/agora-wire/outgoing.pack
        """.trimIndent()
        sandbox.projectGitStep(projectId, stage, false, script)
        runInterruptible(Dispatchers.IO) {
            openGuestGitFile(stage, "proof").use { verifyProjectGitAncestry(it, old, new) }
        }
        // The guest may change its output after it exits. Authorize and send one private snapshot.
        val snapshot = File.createTempFile("git-pack-", ".tmp", base)
        try {
            runInterruptible(Dispatchers.IO) {
                openGuestGitFile(stage, "outgoing.pack").use { input ->
                    snapshot.outputStream().use { out -> ProjectGitWire.copyGitBytes(input, out, ProjectGitWire.MAX_PACK) }
                }
                verifyProjectGitPack(snapshot)
            }
            revalidate()
            currentCoroutineContext().ensureActive()
            runInterruptible(Dispatchers.IO) { wire.push(branch, old, new, snapshot) }
        } finally { snapshot.delete() }
        // A remote success stands even if the user switched local branches during upload.
        val tracked = try {
            val tracking = "refs/remotes/origin/$branch"
            sandbox.projectGitStep(projectId, stage, false, """
                ${localGuard(branch, new)}
                g update-ref --no-deref '$tracking' '$new' '$old'
            """.trimIndent())
            true
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
        JSONObject().put("action", "push").put("repository", repo).put("branch", branch).put("head", new)
            .put("tracking_updated", tracked)
    }

    suspend fun pull(branchName: String, localHead: String, remoteHead: String): JSONObject = staged { stage ->
        val branch = validateGitHubBranch(branchName)
        val old = validateGitHubSha(localHead)
        val new = validateGitHubSha(remoteHead)
        runInterruptible(Dispatchers.IO) { wire.fetch(branch, new, File(stage, "incoming.pack")) }
        currentCoroutineContext().ensureActive()
        val script = """
            ${localGuard(branch, old)}
            dirty=$(g status --porcelain --untracked-files=all --ignore-submodules=none)
            test -z "${'$'}dirty" || exit 44
            g index-pack --stdin --strict < /mnt/agora-wire/incoming.pack
            g merge-base --is-ancestor '$old' '$new' || exit 45
            g -c merge.autoStash=false merge --ff-only --no-overwrite-ignore --no-edit '$new'
            test "$(g rev-parse HEAD)" = '$new'
            g update-ref --no-deref 'refs/remotes/origin/$branch' '$new'
        """.trimIndent()
        DeveloperWorkspace(base, projectId).whileGitWrites {
            sandbox.projectGitStep(projectId, stage, false, script)
        }
        JSONObject().put("action", "pull").put("branch", branch).put("head", new)
    }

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
            g update-ref --no-deref 'refs/remotes/origin/$branch' '$sha'
            g checkout --no-recurse-submodules -b '$branch' '$sha'
            g branch --set-upstream-to='origin/$branch' '$branch'
            test "${'$'}(g rev-parse HEAD)" = '$sha'
        """.trimIndent()
        sandbox.projectGitStep(projectId, stage, true, script)
        JSONObject().put("action", "clone").put("repository", repo).put("branch", branch).put("head", sha)
            .put("submodules_initialized", false)
    }
}
