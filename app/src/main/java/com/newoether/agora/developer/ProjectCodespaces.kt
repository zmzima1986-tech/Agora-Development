// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.developer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.sandbox.SandboxManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal data class ProjectCodespace(val name: String, val state: String)

internal fun validateCodespaceName(name: String): String {
    require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,127}"))) { "Invalid Codespace name" }
    return name
}

/** User-owned CLI only. Never copy Agora's private GitHub credentials into PRoot. */
internal class ProjectCodespaces(
    private val project: String,
    private val github: ProjectGitHub,
    private val manager: SandboxManager,
) {
    private val prefix = "GH_HOST=github.com GH_PROMPT_DISABLED=1 "
    private fun repository(binding: ProjectBindingIdentity): String =
        binding.repository.also {
            require(it.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}")))
            require(it.substringAfter('/') !in setOf(".", ".."))
            require(binding.repositoryId > 0)
        }

    private suspend fun output(command: String): String {
        val result = manager.executeProjectShell(project, command, 20_000)
        // Do not surface arbitrary CLI stderr: it can contain sensitive configuration.
        check(result.exitCode == 0) { "Authorized gh and SSH required" }
        return result.stdout.trim()
    }

    private suspend fun verify(binding: ProjectBindingIdentity) {
        require(github.permissionBinding() == binding) { "GitHub connection changed" }
        val repo = repository(binding)
        val account = JSONObject(github.perform("account"))
        val actualAccount = output(prefix + "gh api --hostname github.com user --jq .id").toLongOrNull()
        require(actualAccount == account.getLong("id")) { "GitHub CLI must use the connected personal account" }
        val actualRepo = output(prefix + "gh api --hostname github.com repos/$repo --jq .id").toLongOrNull()
        require(actualRepo == binding.repositoryId && github.permissionBinding() == binding) {
            "GitHub repository identity changed"
        }
    }

    suspend fun list(binding: ProjectBindingIdentity): List<ProjectCodespace> {
        verify(binding)
        val repo = repository(binding)
        val rows = JSONArray(output(prefix + "gh codespace list --repo $repo --limit 50 --json name,repository,state"))
        require(rows.length() <= 50)
        val entries = (0 until rows.length()).mapNotNull { index ->
            val row = rows.getJSONObject(index)
            if (!row.getString("repository").equals(repo, true)) null else
                ProjectCodespace(validateCodespaceName(row.getString("name")), row.getString("state").take(40))
        }
        require(github.permissionBinding() == binding) { "GitHub connection changed" }
        return entries
    }

    suspend fun connect(binding: ProjectBindingIdentity, selected: String, authorize: () -> Unit): String {
        val name = validateCodespaceName(selected)
        verify(binding)
        val details = JSONObject(output(prefix + "gh codespace view --codespace $name --json name,repository,state"))
        require(details.getString("name") == name && details.getString("repository").equals(repository(binding), true)) {
            "Codespace does not belong to the connected repository"
        }
        require(github.permissionBinding() == binding) { "GitHub connection changed" }
        authorize()
        // Real SSH via gh/OpenSSH; host verification and interactive prompts stay enabled.
        val command = "GH_HOST=github.com gh codespace ssh --codespace $name"
        return TerminalJob.parse(JSONObject(manager.startProjectJob(project, command, 120 * 60_000, false, true))).id
    }
}

@Composable
internal fun ProjectCodespacesDialog(project: String, github: ProjectGitHub, manager: SandboxManager,
    isCurrent: () -> Boolean, onStarted: (String) -> Unit, close: () -> Unit) {
    val binding = remember(github) { github.permissionBinding() }
    val client = remember(project, github, manager) { ProjectCodespaces(project, github, manager) }
    val current by rememberUpdatedState(isCurrent)
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<ProjectCodespace>>(emptyList()) }
    var selected by remember { mutableStateOf<ProjectCodespace?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val label = stringResource(R.string.project_codespaces_title)
    val failure = stringResource(R.string.project_codespaces_failed)
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text(label) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(binding?.repository.orEmpty())
            Text(stringResource(R.string.project_codespaces_warning), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                try { uriHandler.openUri("https://github.com/codespaces") }
                catch (_: Exception) { error = failure }
            }, enabled = !busy) { Text(stringResource(R.string.project_codespaces_browser)) }
            OutlinedButton(enabled = binding != null && !busy, onClick = {
                val approved = binding ?: return@OutlinedButton
                busy = true; error = ""; selected = null; loaded = false
                scope.launch {
                    try {
                        check(current())
                        entries = client.list(approved)
                        loaded = true
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { entries = emptyList(); error = failure }
                    finally { busy = false }
                }
            }) { Text(stringResource(R.string.project_codespaces_list)) }
            if (loaded && entries.isEmpty()) Text(stringResource(R.string.agora_ws_no_records))
            for (item in entries) {
                Row {
                    RadioButton(selected = selected == item, enabled = !busy, onClick = { selected = item })
                    TextButton(enabled = !busy, onClick = { selected = item }) {
                        Text(item.name + " · " + item.state)
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        TextButton(enabled = binding != null && selected != null && !busy, onClick = {
            val approved = binding ?: return@TextButton
            val space = selected ?: return@TextButton
            busy = true; error = ""
            scope.launch {
                try {
                    check(current())
                    val id = client.connect(approved, space.name) {
                        check(current() && github.permissionBinding() == approved)
                    }
                    onStarted(id)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = failure }
                finally { busy = false }
            }
        }) { Text(stringResource(R.string.project_codespaces_connect)) }
    }, dismissButton = {
        TextButton(onClick = close, enabled = !busy) { Text(stringResource(R.string.cancel)) }
    })
}
