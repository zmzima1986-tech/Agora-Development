package com.newoether.agora.developer

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

internal data class GitHubOptions(
    val page: Int = 1,
    val name: String = "",
    val accountId: Long? = null,
    val workflowId: Long? = null,
    val runId: Long? = null,
    val jobId: Long? = null,
    val offset: Int = 0,
    val path: String = "",
    val branch: String = "",
    val sha: String = "",
    val message: String = "",
    val text: String = "",
    val baseBranch: String = "",
    val artifactId: Long? = null,
    val localHead: String = "",
)

internal fun validateNewRepositoryName(name: String): String {
    require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}"))) { "Invalid repository name" }
    require(!name.equals("Agora-Backup", true)) { "Protected archive name" }
    return name
}

internal fun validateGitHubBranch(branch: String): String {
    require(branch.matches(Regex("[A-Za-z0-9][A-Za-z0-9_./-]{0,160}")) &&
        ".." !in branch && branch.split('/').all { it.isNotEmpty() && !it.startsWith('.') && !it.endsWith('.') && !it.endsWith(".lock") } &&
        branch != "HEAD") { "Invalid Git branch" }
    return branch
}

internal fun validateGitHubSha(sha: String, allowNew: Boolean = false): String {
    require(sha.matches(Regex("[0-9a-f]{40}")) || (allowNew && sha == "new")) { "Expected Git SHA or new" }
    return sha
}

internal fun encodeGitHubPath(path: String): String {
    require(path.isNotBlank() && path.length <= 512 && path.none { it.isISOControl() || it == '\\' }) { "Invalid file path" }
    val parts = path.split('/')
    require(parts.size <= 32 && parts.all {
        it.isNotBlank() && it !in setOf(".", "..") && !it.equals(".git", true) &&
            !it.startsWith(".agora-") && it.toByteArray(Charsets.UTF_8).size <= 200
    }) { "Expected a relative repository file path" }
    return parts.joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
}

internal fun safeGitHubSourceDownload(url: URL): Boolean =
    url.protocol == "https" && url.host.equals("codeload.github.com", true) &&
        url.userInfo == null && (url.port == -1 || url.port == 443)

internal fun safeGitHubDownload(url: URL): Boolean {
    val host = url.host.lowercase()
    return url.protocol == "https" && url.userInfo == null && (url.port == -1 || url.port == 443) &&
        (host.endsWith(".actions.githubusercontent.com") || host.endsWith(".blob.core.windows.net"))
}

/** Only fixed GitHub REST paths are constructed here. Credentials never enter tool results. */
internal class ProjectGitHubApi(private val token: String) {
    init { require(validGitHubCredential(token)) }
    private val pageSize = 20
    private val RUN_FIELDS = listOf("id", "workflow_id", "name", "event", "status", "conclusion",
        "head_sha", "head_branch", "html_url", "created_at", "run_attempt")

    private fun pageQuery(page: Int): String {
        require(page in 1..10000) { "Invalid page" }
        return "per_page=$pageSize&page=$page"
    }

    private fun positive(value: Long?): Long = requireNotNull(value).also { require(it > 0) }

    fun account(): JSONObject {
        val user = JSONObject(request("/user"))
        return JSONObject().put("id", user.getLong("id")).put("login", user.getString("login"))
    }

    fun repositories(page: Int): JSONObject {
        val items = JSONArray(request("/user/repos?affiliation=owner,collaborator,organization_member&sort=updated&${pageQuery(page)}"))
        return paginated(items, page, "repositories", listOf("id", "full_name", "private", "default_branch", "archived"))
    }

    fun createRepository(name: String, expectedAccount: Long?, authorize: () -> Unit = {}): JSONObject {
        val valid = validateNewRepositoryName(name)
        val user = account()
        require(expectedAccount == user.getLong("id")) { "GitHub account changed after approval" }
        val body = JSONObject().put("name", valid).put("private", true).put("auto_init", true)
        authorize()
        val result = JSONObject(request("/user/repos", body))
        require(result.getJSONObject("owner").getLong("id") == expectedAccount &&
            result.getString("full_name").equals("${user.getString("login")}/$valid", true) &&
            result.getBoolean("private")) { "Unexpected created repository; inspect GitHub before retrying" }
        return JSONObject().put("repository", result.getString("full_name"))
            .put("id", result.getLong("id")).put("private", result.getBoolean("private"))
            .put("default_branch", result.getString("default_branch"))
            .put("binding_required", true)
    }

    fun inspect(repo: String, action: String, options: GitHubOptions): JSONObject {
        require(repo.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}")))
        val root = "/repos/$repo"
        val query = pageQuery(options.page)
        return when (action) {
            "branches" -> paginated(JSONArray(request("$root/branches?$query")), options.page,
                "branches", listOf("name", "protected", "commit"))
            "workflows" -> paginated(JSONObject(request("$root/actions/workflows?$query")).getJSONArray("workflows"),
                options.page, "workflows", listOf("id", "name", "path", "state"))
            "runs" -> {
                val workflowPath = options.workflowId?.let { "/workflows/${positive(it)}" }.orEmpty()
                val filters = buildString {
                    if (options.branch.isNotBlank()) append("&branch=" + java.net.URLEncoder.encode(validateGitHubBranch(options.branch), "UTF-8"))
                    if (options.sha.isNotBlank()) append("&head_sha=" + validateGitHubSha(options.sha))
                }
                paginated(JSONObject(request("$root/actions$workflowPath/runs?$query$filters")).getJSONArray("workflow_runs"),
                    options.page, "runs", RUN_FIELDS)
            }
            "run" -> {
                val id = positive(options.runId)
                val row = JSONObject(request("$root/actions/runs/$id"))
                require(row.getLong("id") == id)
                require(options.sha.isBlank() || row.getString("head_sha") == validateGitHubSha(options.sha)) { "Build commit mismatch" }
                require(options.branch.isBlank() || row.getString("head_branch") == validateGitHubBranch(options.branch)) { "Build branch mismatch" }
                require(options.workflowId == null || row.getLong("workflow_id") == positive(options.workflowId)) { "Workflow mismatch" }
                JSONObject().apply { for (key in RUN_FIELDS) put(key, row.opt(key)) }
            }
            "jobs" -> {
                val id = positive(options.runId)
                val items = JSONObject(request("$root/actions/runs/$id/jobs?$query")).getJSONArray("jobs")
                paginated(items, options.page, "jobs", listOf("id", "name", "status", "conclusion", "steps"))
            }
            "artifacts" -> {
                val id = positive(options.runId)
                val items = JSONObject(request("$root/actions/runs/$id/artifacts?$query")).getJSONArray("artifacts")
                paginated(items, options.page, "artifacts", listOf("id", "name", "size_in_bytes", "expired", "digest"))
            }
            "logs" -> logPage("$root/actions/jobs/${positive(options.jobId)}/logs", options.offset)
            "remote_read" -> remoteRead(root, options)
            else -> error("Unknown GitHub read operation")
        }
    }

    private fun remoteRead(root: String, options: GitHubOptions): JSONObject {
        val branch = validateGitHubBranch(options.branch)
        val path = encodeGitHubPath(options.path)
        val ref = java.net.URLEncoder.encode(branch, "UTF-8")
        val item = JSONObject(request("$root/contents/$path?ref=$ref"))
        require(item.getString("type") == "file" && item.getString("encoding") == "base64" &&
            item.getLong("size") in 0L..DeveloperWorkspace.MAX_BYTES.toLong()) { "Expected a UTF-8 file up to 256 KiB" }
        val bytes = android.util.Base64.decode(item.getString("content"), android.util.Base64.DEFAULT)
        require(bytes.size.toLong() == item.getLong("size"))
        val text = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        require('\u0000' !in text && options.offset in 0..text.length) { "Invalid text or offset" }
        require(options.offset == text.length || !text[options.offset].isLowSurrogate()) { "Invalid Unicode offset" }
        var end = (options.offset + 4096).coerceAtMost(text.length)
        if (end < text.length && text[end].isLowSurrogate()) end--
        return JSONObject().put("sha", item.getString("sha")).put("text", text.substring(options.offset, end))
            .apply { if (end < text.length) put("next_offset", end) }
    }

    /** Remote changes are authorized by DeveloperTools and identity/default-branch checked by ProjectGitHub. */
    fun mutate(repo: String, action: String, options: GitHubOptions): JSONObject {
        val root = "/repos/$repo"
        val branch = validateGitHubBranch(options.branch)
        return when (action) {
            "create_branch" -> {
                val sha = validateGitHubSha(options.sha)
                val response = JSONObject(request("$root/git/refs", JSONObject().put("ref", "refs/heads/$branch").put("sha", sha)))
                JSONObject().put("ref", response.getString("ref")).put("sha", response.getJSONObject("object").getString("sha"))
            }
            "publish_file" -> {
                val path = encodeGitHubPath(options.path)
                val sha = validateGitHubSha(options.sha, allowNew = true)
                val bytes = options.text.toByteArray(Charsets.UTF_8)
                require(bytes.size <= DeveloperWorkspace.MAX_BYTES && '\u0000' !in options.text)
                require(options.message.isNotBlank() && options.message.length <= 240 && options.message.none(Char::isISOControl))
                val body = JSONObject().put("message", options.message).put("branch", branch)
                    .put("content", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                    .apply { if (sha != "new") put("sha", sha) }
                val response = JSONObject(request("$root/contents/$path", body, "PUT"))
                JSONObject().put("commit_sha", response.getJSONObject("commit").getString("sha"))
                    .put("sha", response.getJSONObject("content").getString("sha"))
                    .put("branch", branch).put("path", options.path)
            }
            "pull_request" -> {
                val base = validateGitHubBranch(options.baseBranch)
                require(base != branch && options.message.isNotBlank() && options.message.length <= 240 &&
                    options.message.none(Char::isISOControl)) { "Invalid pull request" }
                val response = JSONObject(request("$root/pulls", JSONObject().put("title", options.message)
                    .put("head", branch).put("base", base)))
                JSONObject().put("number", response.getInt("number")).put("html_url", response.getString("html_url"))
            }
            else -> error("Unknown GitHub mutation")
        }
    }

    private fun paginated(items: JSONArray, page: Int, key: String, fields: List<String>): JSONObject {
        val selected = JSONArray()
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            selected.put(JSONObject().apply { fields.forEach { field -> if (item.has(field)) put(field, item.get(field)) } })
        }
        return JSONObject().put(key, selected).apply { if (items.length() == pageSize) put("next_page", page + 1) }
    }

    private fun connection(url: URL, authorized: Boolean): HttpURLConnection =
        (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "Agora-Developer")
            if (authorized) {
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Authorization", "Bearer $token")
            }
        }

    private fun request(path: String, body: JSONObject? = null, method: String = if (body == null) "GET" else "POST"): String {
        val c = connection(URL("https://api.github.com$path"), true)
        try {
            if (body != null) {
                c.requestMethod = method
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val status = c.responseCode
            check(status in 200..299) { "GitHub HTTP $status" }
            val out = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(out.size() + n <= 2 * 1024 * 1024) { "GitHub response exceeds limit" }
                    out.write(buffer, 0, n)
                }
            }
            return out.toString("UTF-8")
        } finally { c.disconnect() }
    }

    fun importSnapshot(repo: String, sha: String, workspace: DeveloperWorkspace): JSONObject {
        val commit = validateGitHubSha(sha)
        val root = "/repos/$repo"
        val meta = JSONObject(request("$root/git/commits/$commit"))
        check(meta.getString("sha") == commit) { "Commit identity mismatch" }
        val api = connection(URL("https://api.github.com$root/zipball/$commit"), true)
        try {
            check(api.responseCode == 302) { "GitHub source download HTTP ${api.responseCode}" }
            val destination = URL(requireNotNull(api.getHeaderField("Location")) { "Missing source location" })
            check(safeGitHubSourceDownload(destination)) { "Unrecognized GitHub source download host" }
            val download = connection(destination, false)
            try {
                check(download.responseCode in 200..299) { "Source download failed" }
                download.inputStream.use { workspace.importZip(it, stripRoot = true) }
            } finally { download.disconnect() }
        } finally { api.disconnect() }
        return JSONObject().put("imported", true).put("commit_sha", commit)
            .put("git_history", false).put("submodules_included", false)
    }

    fun downloadApk(repo: String, repositoryId: Long, runId: Long, artifactId: Long,
        directory: java.io.File, expectedSha: String = "", expectedBranch: String = "",
        authorization: (() -> Unit)? = null): java.io.File {
        require(runId > 0 && artifactId > 0)
        val root = "/repos/$repo/actions"
        val run = JSONObject(request("$root/runs/$runId"))
        require(expectedSha.isBlank() || run.getString("head_sha") == validateGitHubSha(expectedSha)) { "Build commit mismatch" }
        require(expectedBranch.isBlank() || run.getString("head_branch") == validateGitHubBranch(expectedBranch)) { "Build branch mismatch" }
        check(run.getLong("id") == runId && run.getString("status") == "completed" &&
            run.getString("conclusion") == "success") { "Select a successful completed build" }
        val artifact = JSONObject(request("$root/artifacts/$artifactId"))
        val source = artifact.getJSONObject("workflow_run")
        check(artifact.getLong("id") == artifactId && source.getLong("id") == runId &&
            source.getLong("repository_id") == repositoryId && !artifact.getBoolean("expired")) {
            "Artifact does not belong to this build or has expired"
        }
        val size = artifact.getLong("size_in_bytes")
        require(size in 1..ProjectApkArtifact.MAX_ARCHIVE_BYTES) { "Artifact size exceeds limit" }
        val digest = artifact.optString("digest")
        require(digest.matches(Regex("sha256:[0-9a-f]{64}"))) { "GitHub did not provide an artifact SHA-256 digest" }
        check(directory.mkdirs() || directory.isDirectory)
        check(!java.nio.file.Files.isSymbolicLink(directory.toPath())) { "Linked artifact directory" }
        check(directory.usableSpace >= size + ProjectApkArtifact.MAX_APK_BYTES) { "Not enough free storage" }
        val stage = java.io.File.createTempFile("artifact-", ".zip", directory)
        try {
            val api = connection(URL("https://api.github.com$root/artifacts/$artifactId/zip"), true)
            try {
                check(api.responseCode == 302) { "GitHub artifact download HTTP ${api.responseCode}" }
                val destination = URL(requireNotNull(api.getHeaderField("Location")) { "Missing artifact location" })
                check(safeGitHubDownload(destination)) { "Unrecognized GitHub artifact download host" }
                val download = connection(destination, false)
                try {
                    check(download.responseCode in 200..299) { "Artifact download failed" }
                    val actual = download.inputStream.use { input ->
                        stage.outputStream().use { output -> ProjectApkArtifact.copyBounded(input, output, size) }
                    }
                    check(actual == size) { "Artifact size mismatch" }
                } finally { download.disconnect() }
            } finally { api.disconnect() }
            check(ProjectApkArtifact.sha256(stage) == digest.removePrefix("sha256:")) { "Artifact checksum mismatch" }
            val result = java.io.File(directory, "build-$runId-artifact-$artifactId.apk")
            authorization?.invoke()
            ProjectApkArtifact.extract(stage, result)
            return result
        } finally { stage.delete() }
    }

    private fun logPage(path: String, offset: Int): JSONObject {
        require(offset in 0..8_000_000) { "Log offset exceeds limit" }
        val api = connection(URL("https://api.github.com$path"), true)
        try {
            val status = api.responseCode
            if (status in 200..299) return api.inputStream.use { readLog(it, offset) }
            check(status in setOf(301, 302, 303, 307, 308)) { "GitHub HTTP $status" }
            val destination = URL(requireNotNull(api.getHeaderField("Location")) { "Missing log location" })
            check(safeGitHubDownload(destination)) { "Unrecognized GitHub log download host" }
            // Never forward the bearer token or return the temporary signed URL to the model.
            val download = connection(destination, false)
            try {
                check(download.responseCode in 200..299) { "GitHub log download failed" }
                return download.inputStream.use { readLog(it, offset) }
            } finally { download.disconnect() }
        } finally { api.disconnect() }
    }

    private fun readLog(input: java.io.InputStream, offset: Int): JSONObject {
        // Offsets are measured in sanitized UTF-16 characters. Reconstruct the filter
        // from the beginning for every page so an arbitrary offset cannot expose a
        // suffix of a credential. Never buffer the whole remote log.
        val filter = com.newoether.agora.sandbox.TerminalSecretFilter()
        val known = com.newoether.agora.sandbox.KnownCredentialFilter(token)
        val text = StringBuilder()
        val limit = 8_000_000
        val pageSize = 16_384
        var rawCount = 0
        var seen = 0L
        var eof = false
        var more = false
        fun collect(chunk: String) {
            val from = (offset.toLong() - seen).coerceIn(0, chunk.length.toLong()).toInt()
            seen += chunk.length
            val count = minOf(chunk.length - from, pageSize + 1 - text.length)
            if (count > 0) text.append(chunk, from, from + count)
            if (text.length > pageSize) more = true
        }
        input.reader(Charsets.UTF_8).buffered().use { reader ->
            val buffer = CharArray(4096)
            while (!more && rawCount < limit) {
                val n = reader.read(buffer, 0, minOf(buffer.size, limit - rawCount))
                if (n < 0) {
                    eof = true
                    collect(filter.accept(known.finish()) + filter.finish())
                    break
                }
                rawCount += n
                collect(filter.accept(known.accept(String(buffer, 0, n))))
            }
        }
        require(seen >= offset.toLong()) { "Log offset exceeds available sanitized text" }
        // Do not flush undecided suffixes when the raw scan limit is reached.
        val result = text.take(pageSize).toString()
        return JSONObject().put("text", result).put("untrusted_log", true)
            .put("offset_kind", "sanitized_chars").apply {
                if (more && offset + result.length <= limit) put("next_offset", offset + result.length)
                else if (!eof || more) put("truncated", true)
            }
    }

}
