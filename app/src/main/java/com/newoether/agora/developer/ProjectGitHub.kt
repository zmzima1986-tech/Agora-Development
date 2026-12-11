package com.newoether.agora.developer

import android.util.AtomicFile
import com.newoether.agora.util.SecretCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Device-private binding. Only explicit UI entry may supply a credential or change this binding. */
internal class ProjectGitHub(private val base: File, private val id: String) {
    init { require(isDeveloperProject(id)) }
    private val file = File(base, "developer-github/$id.json")
    private val slug = Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}")
    private val archiveId = 1491465051L
    internal val localAppStore = GitHubLocalAppStore(base)

    suspend fun installedRepositories(): List<GitHubInstalledRepository> = withContext(Dispatchers.IO) {
        val app = requireNotNull(localAppStore.read()) { "Connect GitHub first" }
        GitHubLocalAppClient(app).repositories()
    }

    suspend fun bindInstalled(selected: GitHubInstalledRepository) = withContext(Dispatchers.IO) {
        val app = requireNotNull(localAppStore.read()) { "Connect GitHub first" }
        val token = GitHubLocalAppClient(app).token(selected.installationId, selected.id)
        val meta = request(selected.name, "", token)
        require(meta.getLong("id") == selected.id && meta.getString("full_name").equals(selected.name, true))
        check(localAppStore.read()?.revision == app.revision) { "GitHub App changed" }
        saveBinding(JSONObject().put("repo", meta.getString("full_name")).put("id", selected.id)
            .put("kind", "installation").put("installation_id", selected.installationId)
            .put("app_revision", app.revision).put("binding_nonce", java.util.UUID.randomUUID().toString()))
    }

    private fun saveBinding(record: JSONObject) {
        synchronized(ProjectGitHub::class.java) {
            file.parentFile?.mkdirs()
            val atomic = AtomicFile(file)
            val out = atomic.startWrite()
            try { out.write(record.toString().toByteArray()); atomic.finishWrite(out) }
            catch (e: Exception) { atomic.failWrite(out); throw e }
        }
        projectPermissions.revoke(base, id)
    }

    suspend fun bind(repository: String, token: String) = withContext(Dispatchers.IO) {
        require(slug.matches(repository) && repository.substringAfter('/') !in setOf(".", ".."))
        require(validGitHubCredential(token))
        ProjectGitHubApi(token).account() // Reject invalid credentials even for public repositories.
        val meta = request(repository, "", token)
        require(meta.getString("full_name").equals(repository, true))
        val encrypted = synchronized(SecretCrypto) { SecretCrypto.encrypt(token) }
        check(encrypted != token && SecretCrypto.isEncrypted(encrypted)) { "Android Keystore unavailable" }
        val record = JSONObject().put("repo", repository).put("id", meta.getLong("id")).put("secret", encrypted)
        saveBinding(record)
    }

    /** Non-secret identity; never exposes the encrypted credential or its digest to a model. */
    fun permissionBinding(): ProjectBindingIdentity? = runCatching {
        val bytes = synchronized(ProjectGitHub::class.java) { AtomicFile(file).readFully() }
        val record = JSONObject(bytes.toString(Charsets.UTF_8))
        val revision = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        ProjectBindingIdentity(record.getString("repo"), record.getLong("id"), revision)
    }.getOrNull()

    suspend fun perform(
        action: String, branch: String = "", expectedId: Long? = null,
        options: GitHubOptions = GitHubOptions(), sandbox: com.newoether.agora.sandbox.SandboxManager? = null,
        authorization: (() -> Unit)? = null,
    ): String = withContext(Dispatchers.IO) {
        authorization?.invoke()
        val record = synchronized(ProjectGitHub::class.java) { JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8)) }
        val repo = record.getString("repo")
        require(slug.matches(repo))
        val app = if (record.optString("kind") == "installation") {
            requireNotNull(localAppStore.read()) { "Reconnect GitHub" }.also {
                require(it.revision == record.getString("app_revision")) { "GitHub App changed; reconnect project" }
            }
        } else null
        val installed = app?.let(::GitHubLocalAppClient)
        val installationId = if (installed != null) record.getLong("installation_id") else 0L
        if (installed != null) {
            when (action) {
                "account" -> return@withContext installed.account(installationId).toString()
                "repositories" -> return@withContext installed.repositoriesPage(installationId, options.page).toString()
                "create" -> return@withContext installed.createRepository(installationId, options.name, options.accountId) {
                    val current = synchronized(ProjectGitHub::class.java) {
                        JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8))
                    }
                    require(current.toString() == record.toString() && localAppStore.read()?.revision == app?.revision) {
                        "GitHub binding changed after approval"
                    }
                    authorization?.invoke()
                }.toString()
            }
        }
        val token = if (installed != null) installed.token(installationId, record.getLong("id"))
            else SecretCrypto.decrypt(record.getString("secret"))
        check(validGitHubCredential(token)) { "Reconnect GitHub" }
        val api = ProjectGitHubApi(token)
        when (action) {
            "account" -> return@withContext api.account().toString()
            "repositories" -> return@withContext api.repositories(options.page).toString()
            "create" -> return@withContext api.createRepository(options.name, options.accountId) {
                val current = synchronized(ProjectGitHub::class.java) {
                    JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8))
                }
                require(current.toString() == record.toString()) { "GitHub binding changed after approval" }
                authorization?.invoke()
            }.toString()
        }
        val meta = request(repo, "", token)
        val actual = meta.getLong("id")
        check(actual == record.getLong("id") && meta.getString("full_name").equals(repo, true)) { "Repository identity changed" }
        // A transfer can spend minutes downloading or packing. Recheck the approved
        // binding and repository identity immediately before the final operation.
        suspend fun revalidateGitBinding(protectDefault: Boolean) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            fun checkBinding() {
                val current = synchronized(ProjectGitHub::class.java) {
                    JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8))
                }
                require(current.toString() == record.toString()) { "GitHub binding changed after approval" }
                if (app != null) require(localAppStore.read()?.revision == app.revision) { "GitHub App changed after approval" }
            }
            checkBinding()
            val fresh = request(repo, "", token)
            require(fresh.getLong("id") == actual && fresh.getString("full_name").equals(repo, true)) {
                "Repository identity changed"
            }
            if (protectDefault) require(fresh.getString("default_branch") != options.branch) {
                "Choose a development branch"
            }
            checkBinding()
            authorization?.invoke()
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
        }
        when (action) {
            "repository" -> JSONObject().put("repository", meta.getString("full_name"))
                .put("id", actual).put("default_branch", meta.getString("default_branch")).put("private", meta.getBoolean("private")).toString()
            "branch_tip" -> {
                val ref = validateGitHubBranch(options.branch)
                val response = request(repo, "/git/ref/heads/$ref", token)
                require(response.getString("ref") == "refs/heads/$ref")
                val obj = response.getJSONObject("object")
                require(obj.getString("type") == "commit")
                JSONObject().put("repository", meta.getString("full_name")).put("id", actual)
                    .put("branch", ref).put("sha", validateGitHubSha(obj.getString("sha"))).toString()
            }
            "builds" -> {
                val rows = request(repo, "/actions/workflows/build.yml/runs?per_page=5", token).getJSONArray("workflow_runs")
                val result = org.json.JSONArray()
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    result.put(JSONObject().apply {
                        for (key in listOf("id", "status", "conclusion", "head_sha", "head_branch", "html_url")) put(key, row.opt(key))
                    })
                }
                JSONObject().put("runs", result).toString()
            }
            "run" -> {
                val row = api.inspect(repo, action, options)
                if (options.branch.isNotBlank() && options.sha.isNotBlank()) {
                    ProjectBuildSelection(base, id).save(actual, row.getLong("id"), options.branch,
                        options.sha, row.getLong("workflow_id"))
                }
                row.toString()
            }
            "branches", "workflows", "runs", "jobs", "artifacts", "logs", "remote_read" ->
                api.inspect(repo, action, options).toString()
            "push" -> {
                require(expectedId == actual && actual != archiveId && !repo.equals("zmzima1986-tech/Agora-Backup", true))
                require(options.branch != meta.getString("default_branch"))
                ProjectGitTransfer(base, id, requireNotNull(sandbox) { "F-Droid Linux required" }, repo, token)
                    .push(options.branch, options.localHead, options.sha) {
                        revalidateGitBinding(protectDefault = true)
                    }.toString()
            }
            "pull" -> {
                require(expectedId == actual && actual != archiveId && !repo.equals("zmzima1986-tech/Agora-Backup", true))
                require(options.branch != meta.getString("default_branch")) { "Choose a development branch" }
                ProjectGitTransfer(base, id, requireNotNull(sandbox) { "F-Droid Linux required" }, repo, token)
                    .pull(options.branch, options.localHead, options.sha) {
                        revalidateGitBinding(protectDefault = true)
                    }.toString()
            }
            "clone" -> {
                require(expectedId == actual) { "Repository changed after approval" }
                ProjectGitTransfer(base, id, requireNotNull(sandbox) { "F-Droid Linux required" }, repo, token)
                    .clone(options.branch, options.sha) {
                        revalidateGitBinding(protectDefault = false)
                    }.toString()
            }
            "import_snapshot" -> {
                require(expectedId == actual) { "Repository changed after approval" }
                kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                    api.importSnapshot(repo, options.sha, DeveloperWorkspace(base, id)).toString()
                }
            }
            "download_apk" -> {
                require(expectedId == actual) { "Repository changed after approval" }
                val runId = requireNotNull(options.runId)
                val artifactId = requireNotNull(options.artifactId)
                val folder = File(base, "developer-artifacts/$id")
                val apk = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                    authorization?.invoke()
                    api.downloadApk(repo, actual, runId, artifactId, folder, options.sha, options.branch, authorization)
                }
                JSONObject().put("artifact_id", artifactId).put("run_id", runId)
                    .put("name", apk.name).put("size", apk.length())
                    .put("sha256", ProjectApkArtifact.sha256(apk)).put("downloaded", true)
                    .put("signature_verified", false).toString()
            }
            "create_branch", "publish_file", "pull_request" -> {
                require(expectedId == actual) { "Repository changed after approval" }
                require(actual != archiveId && !repo.equals("zmzima1986-tech/Agora-Backup", true)) { "Protected archive" }
                require(options.branch != meta.getString("default_branch")) { "Choose a development branch" }
                revalidateGitBinding(protectDefault = true)
                api.mutate(repo, action, options).toString()
            }
            "build" -> {
                require(expectedId == actual) { "Repository changed after approval" }
                require(actual != archiveId && !repo.equals("zmzima1986-tech/Agora-Backup", true)) { "Protected archive" }
                require(branch.matches(Regex("[A-Za-z0-9][A-Za-z0-9_./-]{0,160}")) && ".." !in branch)
                require(branch != meta.getString("default_branch")) { "Choose a development branch" }
                val workflow = options.workflowId?.also { require(it > 0) }?.toString() ?: "build.yml"
                val ref = validateGitHubBranch(branch)
                val approvedSha = if (options.sha.isNotBlank()) validateGitHubSha(options.sha) else null
                val tip = request(repo, "/git/ref/heads/$ref", token)
                require(tip.getString("ref") == "refs/heads/$ref")
                val objectTip = tip.getJSONObject("object")
                require(objectTip.getString("type") == "commit")
                val sha = validateGitHubSha(objectTip.getString("sha"))
                require(approvedSha == null || approvedSha == sha) { "Remote branch moved before dispatch" }
                revalidateGitBinding(protectDefault = true)
                val accepted = request(repo, "/actions/workflows/$workflow/dispatches", token, JSONObject().put("ref", ref))
                JSONObject().put("accepted", true).put("branch", ref).put("requested_sha", sha)
                    .put("workflow", workflow).put("status", "requested").apply {
                    val run = accepted.optLong("workflow_run_id")
                    if (run > 0) {
                        put("run_id", run)
                        // The remote side effect is already accepted. Preserve its receipt on local storage errors.
                        val saved = try {
                            ProjectBuildSelection(base, id).save(actual, run, ref, sha, options.workflowId)
                            true
                        } catch (_: Exception) { false }
                        put("panel_saved", saved)
                    } else put("reconciliation_required", true)
                }.toString()
            }
            else -> error("Unknown GitHub operation")
        }
    }

    /** UI-only access to a downloaded file. A binding is checked before each download. */
    fun downloadedApk(runId: Long, artifactId: Long): File {
        require(runId > 0 && artifactId > 0)
        val apk = File(base, "developer-artifacts/$id/build-$runId-artifact-$artifactId.apk")
        require(apk.isFile && !java.nio.file.Files.isSymbolicLink(apk.toPath())) { "Download APK first" }
        return apk
    }

    private fun request(repo: String, suffix: String, token: String, body: JSONObject? = null): JSONObject {
        val c = URL("https://api.github.com/repos/$repo$suffix").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("User-Agent", "Agora-Developer")
            if (body != null && suffix.endsWith("/dispatches")) {
                c.setRequestProperty("X-GitHub-Api-Version", "2026-03-10")
            }
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                val bytes = body.toString().toByteArray()
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val status = c.responseCode
            check(status in 200..299) { "GitHub HTTP $status" }
            if (status == 204) return JSONObject()
            val bytes = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(bytes.size() + n <= 1024 * 1024) { "GitHub response exceeds limit" }
                    bytes.write(buffer, 0, n)
                }
            }
            return if (bytes.size() == 0) JSONObject() else JSONObject(bytes.toString("UTF-8"))
        } finally { c.disconnect() }
    }
}
