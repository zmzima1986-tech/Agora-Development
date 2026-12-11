// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.developer

import android.util.AtomicFile
import com.newoether.agora.util.SecretCrypto
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64
import java.util.UUID

/** A user-owned private GitHub App, registered once by the browser. Secrets have no data-class toString. */
internal class GitHubLocalApp(val id: Long, val slug: String, internal val key: String, val revision: String) {
    init {
        require(id > 0 && slug.matches(Regex("[a-z0-9][a-z0-9-]{0,99}")))
        require(revision.matches(Regex("[a-f0-9-]{36}")))
    }
    val installUrl: String get() = "https://github.com/apps/$slug/installations/new"
}

internal data class GitHubInstalledRepository(val installationId: Long, val id: Long, val name: String) {
    init {
        require(installationId > 0 && id > 0)
        require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}")))
        require(name.substringAfter('/') !in setOf(".", ".."))
    }
}

internal fun githubAppPrivateKey(pem: String): PrivateKey {
    require(pem.length in 100..32_768)
    return PEMParser(StringReader(pem)).use { parser ->
        val converter = JcaPEMKeyConverter()
        val key = when (val parsed = parser.readObject()) {
            is PEMKeyPair -> converter.getKeyPair(parsed).private
            is PrivateKeyInfo -> converter.getPrivateKey(parsed)
            else -> error("Invalid GitHub App RSA key")
        }
        require(key.algorithm == "RSA")
        key
    }
}

internal fun githubAppJwt(app: GitHubLocalApp, nowSeconds: Long = System.currentTimeMillis() / 1000): String {
    val encoder = Base64.getUrlEncoder().withoutPadding()
    fun part(json: JSONObject) = encoder.encodeToString(json.toString().toByteArray(Charsets.UTF_8))
    val header = part(JSONObject().put("alg", "RS256").put("typ", "JWT"))
    val claims = part(JSONObject().put("iat", nowSeconds - 60).put("exp", nowSeconds + 480).put("iss", app.id.toString()))
    val unsigned = "$header.$claims"
    val signature = Signature.getInstance("SHA256withRSA").apply {
        initSign(githubAppPrivateKey(app.key))
        update(unsigned.toByteArray(Charsets.UTF_8))
    }.sign()
    return "$unsigned.${encoder.encodeToString(signature)}"
}

internal class GitHubLocalAppStore(base: File) {
    private val file = File(base, "developer-github-app.json")
    fun read(): GitHubLocalApp? = synchronized(GitHubLocalAppStore::class.java) {
        if (!file.exists() && !File(file.path + ".bak").exists()) return@synchronized null
        val row = JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8))
        val encrypted = row.getString("key")
        check(SecretCrypto.isEncrypted(encrypted)) { "GitHub App key is not encrypted" }
        val pem = synchronized(SecretCrypto) { SecretCrypto.decrypt(encrypted) }
        check(pem.isNotBlank()) { "GitHub App key unavailable" }
        GitHubLocalApp(row.getLong("id"), row.getString("slug"), pem, row.getString("revision"))
    }

    /** Do not overwrite another registration (including one completed by another project). */
    fun save(app: GitHubLocalApp) = synchronized(GitHubLocalAppStore::class.java) {
        check(read() == null) { "GitHub App already registered" }
        githubAppPrivateKey(app.key)
        val encrypted = synchronized(SecretCrypto) { SecretCrypto.encrypt(app.key) }
        check(encrypted != app.key && SecretCrypto.isEncrypted(encrypted)) { "Android Keystore unavailable" }
        val row = JSONObject().put("id", app.id).put("slug", app.slug)
            .put("revision", app.revision).put("key", encrypted)
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            output.write(row.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (e: Exception) {
            atomic.failWrite(output)
            throw e
        }
    }
}

/** Fixed API host, bounded responses, no token or private key in errors or logs. */
internal fun githubAppRequest(path: String, bearer: String? = null, body: JSONObject? = null): String {
    require(path.startsWith("/") && !path.startsWith("//") && '\r' !in path && '\n' !in path)
    val connection = URL("https://api.github.com$path").openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "Agora-Developer")
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        bearer?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        if (body != null) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
        }
        val status = connection.responseCode
        check(status in 200..299) { "GitHub HTTP $status" }
        val output = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                check(output.size() + n <= 2 * 1024 * 1024) { "GitHub response exceeds limit" }
                output.write(buffer, 0, n)
            }
        }
        return output.toString("UTF-8")
    } finally { connection.disconnect() }
}

internal fun completeGitHubAppManifest(code: String): GitHubLocalApp {
    require(code.matches(Regex("[A-Za-z0-9_-]{16,256}"))) { "Invalid GitHub registration code" }
    val response = try { githubAppRequest("/app-manifests/$code/conversions", body = JSONObject()) }
        catch (_: Exception) { throw GitHubRegistrationFailure("exchange") }
    // The conversion also returns a client secret and webhook secret. We do not retain them.
    val row = runCatching { JSONObject(response) }.getOrElse { error("Invalid GitHub App registration response") }
    val app = runCatching {
        GitHubLocalApp(row.getLong("id"), row.getString("slug"), row.getString("pem"), UUID.randomUUID().toString())
    }.getOrElse { error("Invalid GitHub App registration response") }
    githubAppPrivateKey(app.key)
    return app
}

/** Mint a fresh repository-scoped installation token per operation; no PAT, token cache or refresh secret. */
internal class GitHubLocalAppClient(
    private val app: GitHubLocalApp,
    private val request: (String, String?, JSONObject?) -> String = ::githubAppRequest,
) {
    private fun appRequest(path: String, body: JSONObject? = null) =
        request(path, githubAppJwt(app), body)

    private fun installation(id: Long): JSONObject {
        require(id > 0)
        val row = JSONObject(appRequest("/app/installations/$id"))
        require(row.getLong("id") == id && row.getLong("app_id") == app.id && row.isNull("suspended_at")) {
            "GitHub installation unavailable"
        }
        return row
    }

    fun account(installationId: Long): JSONObject {
        val account = installation(installationId).getJSONObject("account")
        return JSONObject().put("id", account.getLong("id")).put("login", account.getString("login"))
            .put("authentication", "github_app_installation")
    }

    /**
     * Personal repo creation is a separate capability: only use an already granted
     * Repository creation permission (preferred) or Administration permission.
     * Never escalate installation permissions or reuse this account-wide token for project Git.
     */
    fun createRepository(installationId: Long, name: String, expectedAccount: Long?, authorize: () -> Unit): JSONObject {
        val valid = validateNewRepositoryName(name)
        val installation = installation(installationId)
        val owner = installation.getJSONObject("account")
        require(owner.getString("type") == "User" && owner.getLong("id") == expectedAccount) {
            "The approved personal GitHub account changed"
        }
        val login = owner.getString("login")
        val permissions = installation.getJSONObject("permissions")
        val permission = listOf("repository_creation", "administration").firstOrNull {
            permissions.optString(it) == "write"
        } ?: error("GitHub has not granted Repository creation or Administration write access. Create the private repository at https://github.com/new, then add it to Agora access.")
        val response = appRequest("/app/installations/$installationId/access_tokens",
            JSONObject().put("permissions", JSONObject().put(permission, "write")))
        val grant = runCatching { JSONObject(response) }.getOrElse { error("Invalid GitHub installation grant") }
        val token = grant.optString("token")
        require(token.length >= 10 && validGitHubCredential(token)) { "GitHub installation token unavailable" }
        require(grant.optJSONObject("permissions")?.optString(permission) == "write") {
            "GitHub did not grant the required repository creation permission"
        }
        val fresh = installation(installationId)
        val account = fresh.getJSONObject("account")
        require(account.getLong("id") == expectedAccount && account.getString("login").equals(login, true) &&
            account.getString("type") == "User" && fresh.getJSONObject("permissions").optString(permission) == "write") {
            "GitHub account or permissions changed after approval"
        }
        authorize()
        val body = JSONObject().put("name", valid).put("private", true).put("auto_init", true)
        val result = JSONObject(request("/user/repos", token, body))
        val expectedName = "$login/$valid"
        check(result.getString("full_name").equals(expectedName, true) &&
            result.getJSONObject("owner").getLong("id") == expectedAccount && result.getBoolean("private")) {
            "GitHub returned an unexpected repository; inspect the account before retrying"
        }
        return JSONObject().put("repository", result.getString("full_name")).put("id", result.getLong("id"))
            .put("private", true).put("default_branch", result.getString("default_branch"))
            .put("binding_required", true)
    }

    fun token(installationId: Long, repositoryId: Long? = null): String {
        val installed = installation(installationId)
        val body = JSONObject()
        val permissions = JSONObject().put("metadata", "read")
        if (repositoryId != null) {
            require(repositoryId > 0)
            body.put("repository_ids", JSONArray().put(repositoryId))
            val granted = installed.getJSONObject("permissions")
            for (name in listOf("contents", "actions", "workflows", "pull_requests")) {
                val level = granted.optString(name)
                if (level in setOf("read", "write")) permissions.put(name, level)
            }
        }
        // Creation/administration are never requested by routine project operations.
        body.put("permissions", permissions)
        val response = appRequest("/app/installations/$installationId/access_tokens", body)
        val json = runCatching { JSONObject(response) }.getOrElse { error("Invalid GitHub installation token response") }
        val secret = json.optString("token")
        require(secret.length >= 10 && validGitHubCredential(secret)) { "GitHub installation token unavailable" }
        return secret
    }

    fun repositoriesPage(installationId: Long, page: Int): JSONObject {
        require(page in 1..10000)
        val readOnly = token(installationId)
        val json = JSONObject(request("/installation/repositories?per_page=20&page=$page", readOnly, null))
        val items = json.getJSONArray("repositories")
        val selected = JSONArray()
        for (i in 0 until items.length()) {
            val row = items.getJSONObject(i)
            selected.put(JSONObject().apply {
                for (key in listOf("id", "full_name", "private", "default_branch", "archived")) {
                    if (row.has(key)) put(key, row.get(key))
                }
            })
        }
        return JSONObject().put("repositories", selected).apply {
            if (page.toLong() * 20 < json.getLong("total_count")) put("next_page", page + 1)
        }
    }

    fun repositories(): List<GitHubInstalledRepository> {
        val result = mutableListOf<GitHubInstalledRepository>()
        val installs = JSONArray(appRequest("/app/installations?per_page=100&page=1"))
        check(installs.length() < 100) { "Too many GitHub installations" }
        for (i in 0 until installs.length()) {
            val row = installs.getJSONObject(i)
            if (row.getLong("app_id") != app.id || !row.isNull("suspended_at")) continue
            val installationId = row.getLong("id")
            val readOnly = token(installationId)
            for (page in 1..10) {
                val response = JSONObject(request("/installation/repositories?per_page=100&page=$page", readOnly, null))
                val repos = response.getJSONArray("repositories")
                for (j in 0 until repos.length()) {
                    val repo = repos.getJSONObject(j)
                    if (!repo.optBoolean("archived")) result.add(GitHubInstalledRepository(installationId,
                        repo.getLong("id"), repo.getString("full_name")))
                }
                if (page.toLong() * 100 >= response.getLong("total_count")) break
                check(page < 10) { "Too many installed repositories; select fewer on GitHub" }
            }
        }
        return result.distinctBy { it.installationId to it.id }.sortedBy { it.name.lowercase() }
    }
}
