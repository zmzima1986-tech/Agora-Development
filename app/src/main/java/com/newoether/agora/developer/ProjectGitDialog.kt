package com.newoether.agora.developer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.sandbox.SandboxManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun ProjectGitDialog(client: ProjectGitHub, projectId: String, manager: SandboxManager?,
    workspace: DeveloperWorkspace,
    isCurrent: () -> Boolean, onApplied: () -> Unit, close: () -> Unit) {
    var action by remember { mutableStateOf("clone") }
    var branch by remember { mutableStateOf("") }
    var bound by remember { mutableStateOf<JSONObject?>(null) }
    var local by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var completed by remember { mutableStateOf("") }
    var trackingStale by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val emptyRequired = stringResource(R.string.astra_git_empty_required)
    val cloneFirst = stringResource(R.string.astra_git_clone_first)
    LaunchedEffect(client, projectId) {
        try {
            val remote = JSONObject(client.perform("repository"))
            if (branch.isBlank()) branch = validateGitHubBranch(remote.getString("default_branch"))
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Manual branch entry remains available. */ }
    }
    val preview = bound
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text(stringResource(R.string.astra_git_transfer)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (completed.isNotEmpty()) Text(stringResource(R.string.astra_git_completed, completed))
                else if (preview == null) {
                    Row {
                        for (name in listOf("clone", "pull", "push")) {
                            FilterChip(selected = action == name, enabled = !busy, onClick = { action = name; error = "" },
                                label = { Text(name.replaceFirstChar { it.uppercase() }) })
                        }
                    }
                    OutlinedTextField(branch, { branch = it; error = "" }, singleLine = true, enabled = !busy,
                        label = { Text(stringResource(R.string.astra_git_branch)) })
                } else {
                    Text("Git $action · ${preview.getString("repository")}\n$branch")
                    Text(stringResource(R.string.astra_git_remote, preview.getString("sha")))
                    if (local.isNotEmpty()) Text(stringResource(R.string.astra_git_local, local))
                }
                if (trackingStale) Text(stringResource(R.string.astra_git_tracking))
                if (busy) LinearProgressIndicator()
                if (error.isNotEmpty()) Text(error)
            }
        }, confirmButton = {
            TextButton(enabled = !busy && (branch.isNotBlank() || completed.isNotEmpty()), onClick = {
                if (completed.isNotEmpty()) { close(); return@TextButton }
                busy = true
                error = ""
                scope.launch {
                    try {
                        check(isCurrent()) { "Project changed" }
                        check(manager != null && manager.isAvailableSync()) { "F-Droid Linux and Git required" }
                        if (preview == null) {
                            val ref = validateGitHubBranch(branch)
                            if (action == "clone") {
                                check(withContext(Dispatchers.IO) { workspace.isEmptyForClone() }) { emptyRequired }
                            }
                            local = if (action == "clone") "" else {
                                val head = manager.executeProjectCommand(projectId, "git rev-parse HEAD")
                                check(head.exitCode == 0) { cloneFirst }
                                validateGitHubSha(head.stdout.trim())
                            }
                            bound = JSONObject(client.perform("branch_tip", options = GitHubOptions(branch = ref)))
                        } else {
                            val opts = GitHubOptions(branch = branch, sha = preview.getString("sha"), localHead = local)
                            val result = JSONObject(client.perform(action, expectedId = preview.getLong("id"),
                                options = opts, sandbox = manager))
                            trackingStale = !result.optBoolean("tracking_updated", true)
                            completed = result.getString("head")
                            onApplied()
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { bound = null; error = e.message ?: e.javaClass.simpleName }
                    finally { busy = false }
                }
            }) { Text(stringResource(when {
                completed.isNotEmpty() -> android.R.string.ok
                preview == null -> R.string.astra_git_preview
                else -> R.string.astra_git_confirm
            })) }
        }, dismissButton = {
            if (completed.isEmpty()) TextButton(onClick = close, enabled = !busy) { Text(stringResource(R.string.cancel)) }
        })
}
