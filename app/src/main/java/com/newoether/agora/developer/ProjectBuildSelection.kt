package com.newoether.agora.developer

import android.util.AtomicFile
import java.io.File
import org.json.JSONObject

/** A pointer for the Build panel. Status and artifacts are always fetched from the repository. */
internal class ProjectBuildSelection(base: File, project: String) {
    init { require(isDeveloperProject(project)) }
    private val file = AtomicFile(File(base, "developer-build-selection/$project.json"))

    fun save(repositoryId: Long, runId: Long, branch: String, sha: String, workflowId: Long?) = synchronized(lock) {
        require(repositoryId > 0 && runId > 0)
        val row = JSONObject().put("repository", repositoryId).put("run", runId)
            .put("branch", validateGitHubBranch(branch)).put("sha", validateGitHubSha(sha))
        workflowId?.let { row.put("workflow", it) }
        val text = row.toString()
        if (file.baseFile.isFile && file.readFully().toString(Charsets.UTF_8) == text) return@synchronized
        val out = file.startWrite()
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Throwable) { file.failWrite(out); throw e }
    }

    fun read(repositoryId: Long): GitHubOptions? = synchronized(lock) {
        val raw = try { file.readFully() } catch (_: java.io.FileNotFoundException) { return@synchronized null }
        val row = JSONObject(raw.toString(Charsets.UTF_8))
        if (row.getLong("repository") != repositoryId) return@synchronized null
        GitHubOptions(runId = row.getLong("run"), branch = validateGitHubBranch(row.getString("branch")),
            sha = validateGitHubSha(row.getString("sha")), workflowId = row.optLong("workflow").takeIf { it > 0 })
    }

    companion object { private val lock = Any() }
}
