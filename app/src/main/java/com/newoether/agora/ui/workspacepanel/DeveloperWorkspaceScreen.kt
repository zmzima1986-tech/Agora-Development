// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.ui.workspacepanel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Build
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import com.newoether.agora.ui.motion.MotionAwareCircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.newoether.agora.R

/** Real data only. There is deliberately no command runner, Git client, or sample activity here. */
@Composable
fun DeveloperWorkspaceScreen(
    owner: WorkspaceOwner?,
    snapshot: WorkspaceSnapshot?,
    actions: WorkspaceActions,
    onReturnToChat: () -> Unit,
    modifier: Modifier = Modifier,
    navigationEnabled: Boolean = true,
    terminalContent: (@Composable () -> Unit)? = null,
    permissionContent: (@Composable () -> Unit)? = null,
) {
    val current = snapshot.forOwner(owner)
    var selectedName by rememberSaveable(owner) { mutableStateOf(WorkspaceTab.TERMINAL.name) }
    val tab = WorkspaceTab.entries.firstOrNull { it.name == selectedName } ?: WorkspaceTab.TERMINAL
    var expanded by rememberSaveable(owner) { mutableStateOf(false) }
    val refresh = actions.refresh
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onReturnToChat, enabled = navigationEnabled) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.agora_ws_back))
                }
                Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(stringResource(R.string.agora_ws_title), style = MaterialTheme.typography.titleLarge)
                    Text(
                        current?.projectName ?: stringResource(
                            if (owner == null) R.string.agora_ws_no_project else R.string.agora_ws_disconnected,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!expanded && current != null) permissionContent?.invoke()
                if (!expanded && actions.openProjects != null) {
                    IconButton(onClick = actions.openProjects, enabled = navigationEnabled) {
                        Icon(Icons.Default.FolderOpen, stringResource(R.string.developer_title))
                    }
                }
                if (tab == WorkspaceTab.TERMINAL) {
                    IconButton(onClick = { expanded = !expanded }) {
                        Icon(if (expanded) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                            stringResource(if (expanded) R.string.agora_ws_collapse else R.string.agora_ws_expand))
                    }
                }
                if (!expanded && owner != null && current != null && refresh != null) {
                    IconButton(onClick = { refresh(owner, tab) }) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.agora_ws_refresh))
                    }
                }
            }
            if (!expanded) Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                WorkspaceTab.entries.forEach { item ->
                    val selected = item == tab
                    val colors = MaterialTheme.colorScheme
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = MaterialTheme.shapes.small,
                        color = if (selected) colors.secondaryContainer else colors.surface,
                        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
                        border = if (selected) null else BorderStroke(1.dp, colors.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                .selectable(selected = selected, role = Role.Tab, onClick = { selectedName = item.name })
                                .padding(horizontal = 2.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                        ) {
                            WorkspaceTabIcon(item)
                            Text(
                                stringResource(item.labelRes()),
                                style = MaterialTheme.typography.labelSmall,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            if (tab == WorkspaceTab.GITHUB && owner != null) Row {
                actions.connectGitHub?.let { connect ->
                    TextButton(onClick = { connect(owner) }) { Text(stringResource(R.string.developer_connect_github)) }
                }
                actions.gitTransfer?.let { transfer ->
                    TextButton(onClick = { transfer(owner) }) { Text(stringResource(R.string.astra_git_transfer)) }
                }
            }
            HorizontalDivider(Modifier.padding(top = 8.dp))
            Box(Modifier.weight(1f).fillMaxWidth().padding(12.dp)) {
                if (owner == null) {
                    WorkspaceNotice(stringResource(R.string.agora_ws_no_project))
                } else if (current == null) {
                    WorkspaceNotice(stringResource(R.string.agora_ws_disconnected))
                } else {
                    when (tab) {
                        WorkspaceTab.TERMINAL -> if (terminalContent != null) terminalContent() else {
                            ReadPanel(current.terminal) { TerminalPanel(owner, it, actions) }
                        }
                        WorkspaceTab.GITHUB -> ReadPanel(current.git) { GitPanel(it) }
                        WorkspaceTab.FILES -> ReadPanel(current.files) { FilesPanel(owner, it, actions.openFile) }
                        WorkspaceTab.TASKS -> ReadPanel(current.tasks) { TasksPanel(it) }
                        WorkspaceTab.BUILD -> ReadPanel(current.build) { BuildPanel(owner, it, actions.openArtifact) }
                    }
                }
            }
        }
    }
}

private fun WorkspaceTab.labelRes() = when (this) {
    WorkspaceTab.TERMINAL -> R.string.agora_ws_terminal
    WorkspaceTab.GITHUB -> R.string.agora_ws_github
    WorkspaceTab.FILES -> R.string.agora_ws_files
    WorkspaceTab.TASKS -> R.string.agora_ws_tasks
    WorkspaceTab.BUILD -> R.string.agora_ws_build
}

@Composable
private fun WorkspaceTabIcon(tab: WorkspaceTab) {
    val modifier = Modifier.size(20.dp)
    when (tab) {
        WorkspaceTab.TERMINAL -> Icon(Icons.Default.Terminal, null, modifier)
        WorkspaceTab.GITHUB -> Icon(painterResource(R.drawable.ic_workspace_github), null, modifier)
        WorkspaceTab.FILES -> Icon(Icons.Default.Folder, null, modifier)
        WorkspaceTab.TASKS -> Icon(Icons.Default.Checklist, null, modifier)
        WorkspaceTab.BUILD -> Icon(Icons.Default.Build, null, modifier)
    }
}

@Composable
private fun WorkspaceNotice(message: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        SelectionContainer { Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun <T> ReadPanel(read: WorkspaceRead<T>, content: @Composable (T) -> Unit) {
    when (read) {
        WorkspaceRead.NotConnected -> WorkspaceNotice(stringResource(R.string.agora_ws_disconnected))
        WorkspaceRead.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MotionAwareCircularProgressIndicator(Modifier.size(24.dp))
                Text(stringResource(R.string.agora_ws_loading))
            }
        }
        is WorkspaceRead.Failed -> WorkspaceNotice(
            stringResource(R.string.agora_ws_error, read.message),
        )
        is WorkspaceRead.Ready -> content(read.data)
    }
}

@Composable
private fun TerminalPanel(owner: WorkspaceOwner, state: WorkspaceTerminal, actions: WorkspaceActions) {
    // Deliberately not saved to disk; command drafts can contain sensitive text.
    var command by remember(owner) { mutableStateOf("") }
    val submit = actions.submitCommand
    val stop = actions.stopRun
    val runId = state.stoppableRunId?.takeIf { it.isNotBlank() }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutputPanel(state.output, Modifier.weight(1f))
        if (stop != null && runId != null) {
            OutlinedButton(onClick = { stop(owner, runId) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.agora_ws_stop))
            }
        }
        if (submit != null) {
            OutlinedTextField(
                value = command,
                onValueChange = { if (it.length <= 8192) command = it },
                label = { Text(stringResource(R.string.agora_ws_command)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 1,
                maxLines = 4,
            )
            Button(
                onClick = { if (submit(owner, command)) command = "" },
                enabled = canSubmitWorkspaceCommand(command, state, true),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.agora_ws_run)) }
        } else {
            Text(
                stringResource(R.string.agora_ws_read_only),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun OutputPanel(output: List<WorkspaceOutput>, modifier: Modifier = Modifier) {
    // The owner should publish immutable snapshots. Only the visible tail is prepared here.
    val window = remember(output) { workspaceOutputWindow(output) }
    val scroll = rememberLazyListState()
    var follow by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(follow, window) {
        if (follow && window.entries.isNotEmpty()) scroll.scrollToItem(window.entries.lastIndex)
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = follow, onCheckedChange = { follow = it })
            Text(stringResource(R.string.agora_ws_follow), style = MaterialTheme.typography.bodySmall)
        }
        if (window.isTruncated) {
            Text(
                stringResource(R.string.agora_ws_log_limited),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth().weight(1f),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
        ) {
            if (window.entries.isEmpty()) {
                WorkspaceNotice(stringResource(R.string.agora_ws_no_output))
            } else {
                SelectionContainer {
                    LazyColumn(
                        state = scroll,
                        modifier = Modifier.fillMaxSize().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(window.entries) { entry ->
                            Text(
                                entry.text,
                                color = when (entry.kind) {
                                    WorkspaceOutputKind.COMMAND -> MaterialTheme.colorScheme.primary
                                    WorkspaceOutputKind.STDERR -> MaterialTheme.colorScheme.error
                                    WorkspaceOutputKind.STDOUT -> MaterialTheme.colorScheme.onSurface
                                    WorkspaceOutputKind.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String?) {
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        SelectionContainer {
            Text(value ?: stringResource(R.string.agora_ws_unknown), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun GitPanel(git: WorkspaceGit) {
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item { Field(stringResource(R.string.agora_ws_repo), git.repository) }
        item { Field(stringResource(R.string.agora_ws_branch), git.branch) }
        item { Field(stringResource(R.string.agora_ws_head), git.head) }
        item {
            Field(
                stringResource(R.string.agora_ws_changes),
                git.hasChanges?.let {
                    stringResource(if (it) R.string.agora_ws_dirty else R.string.agora_ws_clean)
                },
            )
        }
        item { HorizontalDivider(); Text(stringResource(R.string.agora_ws_commits), style = MaterialTheme.typography.titleMedium) }
        if (git.commits.isEmpty()) item { Text(stringResource(R.string.agora_ws_no_records)) }
        items(git.commits) { commit -> Field(commit.sha, commit.subject) }
    }
}

@Composable
private fun FilesPanel(owner: WorkspaceOwner, files: List<WorkspaceFile>, open: ((WorkspaceOwner, String) -> Unit)?) {
    if (files.isEmpty()) { WorkspaceNotice(stringResource(R.string.agora_ws_no_records)); return }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(files) { file ->
            if (open != null) {
                TextButton(onClick = { open(owner, file.relativePath) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(file.relativePath)
                        file.changeLabel?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            } else Field(file.relativePath, file.changeLabel)
            HorizontalDivider()
        }
    }
}

@Composable
private fun WorkspaceRunStatus.localized(): String = stringResource(
    when (this) {
        WorkspaceRunStatus.UNKNOWN -> R.string.agora_ws_unknown
        WorkspaceRunStatus.QUEUED -> R.string.agora_ws_queued
        WorkspaceRunStatus.RUNNING -> R.string.agora_ws_running
        WorkspaceRunStatus.SUCCEEDED -> R.string.agora_ws_succeeded
        WorkspaceRunStatus.FAILED -> R.string.agora_ws_failed
        WorkspaceRunStatus.CANCELLED -> R.string.agora_ws_cancelled
    },
)

@Composable
private fun TasksPanel(tasks: List<WorkspaceTask>) {
    if (tasks.isEmpty()) { WorkspaceNotice(stringResource(R.string.agora_ws_no_records)); return }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(tasks) { task ->
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(task.title, style = MaterialTheme.typography.titleSmall)
                    Text(task.status.localized(), color = if (task.status == WorkspaceRunStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    task.detail?.let { SelectionContainer { Text(it) } }
                }
            }
        }
    }
}

@Composable
private fun BuildPanel(owner: WorkspaceOwner, build: WorkspaceBuild, open: ((WorkspaceOwner, String, String) -> Unit)?) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(stringResource(R.string.agora_ws_build_status), build.status.localized())
        build.runId?.let { Field(stringResource(R.string.agora_ws_run_id), it) }
        OutputPanel(build.output, Modifier.weight(1f))
        if (build.artifacts.isNotEmpty()) {
            Text(stringResource(R.string.agora_ws_artifacts), style = MaterialTheme.typography.titleSmall)
            LazyColumn(Modifier.fillMaxWidth().weight(0.45f, fill = false)) {
                items(build.artifacts) { artifact ->
                    val runId = build.runId
                    if (open != null && !runId.isNullOrBlank()) {
                        TextButton(onClick = { open(owner, runId, artifact.id) }) { Text(artifact.name) }
                    } else SelectionContainer { Text(artifact.name) }
                }
            }
        }
    }
}
