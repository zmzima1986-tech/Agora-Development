// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.developer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import kotlinx.coroutines.delay
import java.io.File

private fun ProjectPermissionMode.label() = when (this) {
    ProjectPermissionMode.MANUAL -> R.string.project_permissions_manual
    ProjectPermissionMode.TRUSTED -> R.string.project_permissions_trusted
    ProjectPermissionMode.AUTONOMOUS -> R.string.project_permissions_autonomous
}

@Composable
internal fun ProjectPermissionsControl(base: File, id: String, client: ProjectGitHub, isCurrent: () -> Boolean) {
    var open by remember(id) { mutableStateOf(false) }
    var mode by remember(id) { mutableStateOf(ProjectPermissionMode.MANUAL) }
    LaunchedEffect(base, id) {
        while (true) {
            mode = projectPermissions.current(base, id)?.mode ?: ProjectPermissionMode.MANUAL
            delay(1000)
        }
    }
    IconButton(onClick = { if (isCurrent()) open = true }) {
        Icon(Icons.Default.Lock, contentDescription = stringResource(R.string.project_permissions_title) + ": " +
            stringResource(mode.label()), tint = if (mode == ProjectPermissionMode.MANUAL)
            MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
    }
    if (open) {
        val existing = remember { projectPermissions.current(base, id) }
        val binding = remember { client.permissionBinding() }
        var selected by remember { mutableStateOf(existing?.mode ?: ProjectPermissionMode.MANUAL) }
        var branch by remember { mutableStateOf(existing?.remote?.takeIf { it.binding == binding }?.branch.orEmpty()) }
        var error by remember { mutableStateOf(false) }
        val validBranch = branch.isBlank() || runCatching { validateGitHubBranch(branch) }.isSuccess
        AlertDialog(onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.project_permissions_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (item in ProjectPermissionMode.entries) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selected == item, onClick = { selected = item; error = false })
                            TextButton(onClick = { selected = item; error = false }) { Text(stringResource(item.label())) }
                        }
                    }
                    Text(stringResource(R.string.project_permissions_explanation))
                    if (selected != ProjectPermissionMode.MANUAL) Text(
                        stringResource(R.string.project_permissions_warning), color = MaterialTheme.colorScheme.error)
                    if (selected != ProjectPermissionMode.MANUAL && binding != null) {
                        Text(binding.repository)
                        OutlinedTextField(branch, { branch = it; error = false }, singleLine = true,
                            label = { Text(stringResource(R.string.project_permissions_branch)) },
                            isError = !validBranch)
                    }
                    if (error) Text(stringResource(R.string.project_permissions_changed), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = selected == ProjectPermissionMode.MANUAL || validBranch, onClick = {
                    if (isCurrent() && (selected == ProjectPermissionMode.MANUAL ||
                        (DeveloperWorkspaceMode.isEnabled(base) && client.permissionBinding() == binding))) {
                        val remote = if (selected != ProjectPermissionMode.MANUAL && binding != null && branch.isNotBlank())
                            ProjectRemoteScope(binding, validateGitHubBranch(branch)) else null
                        projectPermissions.set(base, id, selected, remote)
                        mode = selected
                        open = false
                    } else error = true
                }) { Text(stringResource(R.string.astra_git_confirm)) }
            }, dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } })
    }
}
