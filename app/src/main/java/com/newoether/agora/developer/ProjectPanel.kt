package com.newoether.agora.developer

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.newoether.agora.AgoraApplication
import com.newoether.agora.R
import com.newoether.agora.data.repository.observeConversationTodo
import com.newoether.agora.ui.workspacepanel.*
import com.newoether.agora.viewmodel.ChatViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ProjectPanel(vm: ChatViewModel, back: () -> Unit, projects: () -> Unit) {
    val selected by vm.currentConversation.collectAsState()
    val currentId by vm.currentConversationId.collectAsState()
    val project = selected?.takeIf { it.id == currentId && isDeveloperProject(it.id) }
    key(project?.id) {
        Column(Modifier.fillMaxSize()) {
            if (project == null) {
                DeveloperWorkspaceScreen(null, null, WorkspaceActions(openProjects = projects), back)
                return@Column
            }
            val owner = WorkspaceOwner(project.id, project.id)
            val uiContext = LocalContext.current
            val context = uiContext.applicationContext as AgoraApplication
            val store = remember { DeveloperWorkspace(context.noBackupFilesDir, project.id) }
            val tasks by remember { context.requireContainer().conversationRepository.observeConversationTodo(project.id) }
                .collectAsState(initial = null)
            var directory by remember { mutableStateOf("") }
            var editor by remember { mutableStateOf<String?>(null) }
            var refresh by remember { mutableIntStateOf(0) }
            var files by remember { mutableStateOf<WorkspaceRead<List<WorkspaceFile>>>(WorkspaceRead.Loading) }
            var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
            var runId by remember { mutableStateOf<String?>(null) }
            var live by remember { mutableStateOf("") }
            val running = runId != null
            var output by remember { mutableStateOf(emptyList<WorkspaceOutput>()) }
            val scope = rememberCoroutineScope()
            LaunchedEffect(directory, refresh) {
                files = WorkspaceRead.Loading
                files = try {
                    val entries = withContext(Dispatchers.IO) { store.list(directory) }
                    WorkspaceRead.Ready((if (directory.isEmpty()) entries else listOf("..") + entries).map { WorkspaceFile(it) })
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { WorkspaceRead.Failed(e.message.orEmpty()) }
            }
            val github = remember { ProjectGitHub(context.noBackupFilesDir, project.id) }
            var gitDialog by remember { mutableStateOf(false) }
            var connecting by remember { mutableStateOf(false) }
            var git by remember { mutableStateOf<WorkspaceRead<WorkspaceGit>>(WorkspaceRead.NotConnected) }
            var build by remember { mutableStateOf<WorkspaceRead<WorkspaceBuild>>(WorkspaceRead.NotConnected) }
            var downloading by remember { mutableStateOf(false) }
            var artifactError by remember { mutableStateOf<String?>(null) }
            suspend fun loadGit() {
                git = WorkspaceRead.Loading
                git = try {
                    val meta = org.json.JSONObject(github.perform("repository"))
                    WorkspaceRead.Ready(WorkspaceGit(meta.getString("repository"), null, null, null))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { WorkspaceRead.Failed(e.message.orEmpty()) }
            }
            suspend fun loadBuild() {
                build = WorkspaceRead.Loading
                build = try {
                    val runs = org.json.JSONObject(github.perform("builds")).getJSONArray("runs")
                    val run = runs.optJSONObject(0)
                    val status = when (run?.optString("conclusion")) {
                        "success" -> WorkspaceRunStatus.SUCCEEDED
                        "failure", "timed_out" -> WorkspaceRunStatus.FAILED
                        "cancelled" -> WorkspaceRunStatus.CANCELLED
                        else -> when (run?.optString("status")) {
                            "in_progress" -> WorkspaceRunStatus.RUNNING
                            "queued" -> WorkspaceRunStatus.QUEUED
                            else -> WorkspaceRunStatus.UNKNOWN
                        }
                    }
                    val artifacts = if (status == WorkspaceRunStatus.SUCCEEDED && run != null) {
                        val rows = org.json.JSONObject(github.perform("artifacts",
                            options = GitHubOptions(runId = run.getLong("id")))).getJSONArray("artifacts")
                        (0 until rows.length()).map { rows.getJSONObject(it) }.filter { !it.optBoolean("expired") }
                            .map { WorkspaceArtifact(it.getLong("id").toString(), it.getString("name")) }
                    } else emptyList()
                    WorkspaceRead.Ready(WorkspaceBuild(run?.getLong("id")?.toString(), status,
                        run?.let { listOf(WorkspaceOutput(WorkspaceOutputKind.INFO, it.getString("head_sha"))) }.orEmpty(), artifacts))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { WorkspaceRead.Failed(e.message.orEmpty()) }
            }
            if (connecting) GitHubBindingDialog(github, onClose = { connecting = false }, onSaved = {
                connecting = false; scope.launch { loadGit() }
            })
            if (gitDialog) ProjectGitDialog(github, project.id,
                remember { context.requireContainer().sandboxManagerFactory?.create() },
                isCurrent = { vm.currentConversationId.value == project.id },
                onApplied = { refresh++; scope.launch { loadGit() } },
                close = { gitDialog = false })
            val messages by vm.messages.collectAsState()
            val loaded by vm.loadedMessagesConversationId.collectAsState()
            val agentOutput = remember(messages, loaded, project.id) {
                if (loaded != project.id) emptyList() else messages.takeLast(80).flatMap { message ->
                    val segments = message.segments.orEmpty().filter { it.toolName in setOf("project_command", "project_shell") }
                    val calls = if (segments.isNotEmpty()) segments.map { it.toolResult } else
                        listOfNotNull(message.toolCall?.takeIf { it.toolName in setOf("project_command", "project_shell") }?.result)
                    calls.filterNotNull().map { WorkspaceOutput(WorkspaceOutputKind.INFO, it.takeLast(8192)) }
                }.takeLast(16)
            }
            val snapshot = WorkspaceSnapshot(owner, project.title,
                git = git, build = build, terminal = WorkspaceRead.Ready(WorkspaceTerminal(agentOutput + output + if (live.isEmpty()) emptyList() else listOf(WorkspaceOutput(WorkspaceOutputKind.STDOUT, live)), !running, runId)), files = files,
                tasks = tasks?.let { items -> WorkspaceRead.Ready(items.mapIndexed { i, task ->
                    WorkspaceTask(i.toString(), task.content, when (task.status) {
                        "completed" -> WorkspaceRunStatus.SUCCEEDED
                        "in_progress" -> WorkspaceRunStatus.RUNNING
                        "pending" -> WorkspaceRunStatus.QUEUED
                        else -> WorkspaceRunStatus.UNKNOWN
                    })
                }) } ?: WorkspaceRead.Loading)
            val actions = WorkspaceActions(openProjects = projects, connectGitHub = { if (it == owner) connecting = true },
                gitTransfer = { if (it == owner && vm.currentConversationId.value == project.id) gitDialog = true },
                openArtifact = { target, run, artifact ->
                    if (target == owner && !downloading && vm.currentConversationId.value == project.id) {
                        downloading = true
                        scope.launch {
                            try {
                                val runId = run.toLong()
                                val artifactId = artifact.toLong()
                                val bound = org.json.JSONObject(github.perform("repository"))
                                github.perform("download_apk", expectedId = bound.getLong("id"),
                                    options = GitHubOptions(runId = runId, artifactId = artifactId))
                                if (vm.currentConversationId.value != project.id) return@launch
                                val apk = github.downloadedApk(runId, artifactId)
                                val shared = withContext(Dispatchers.IO) {
                                    val dir = java.io.File(context.cacheDir, "shared")
                                    check(dir.mkdirs() || dir.isDirectory)
                                    val file = java.io.File.createTempFile("agora-build-", ".apk", dir)
                                    try { apk.copyTo(file, overwrite = true); file }
                                    catch (e: Exception) { file.delete(); throw e }
                                }
                                val uri = androidx.core.content.FileProvider.getUriForFile(context,
                                    "${context.packageName}.fileprovider", shared)
                                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                    type = "application/vnd.android.package-archive"
                                    putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                    clipData = android.content.ClipData.newRawUri("APK", uri)
                                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                uiContext.startActivity(android.content.Intent.createChooser(send, null))
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { artifactError = e.message ?: "APK download failed" }
                            finally { downloading = false }
                        }
                    }
                },
                refresh = { target, tab -> if (target == owner) {
                    when (tab) {
                        WorkspaceTab.GITHUB -> scope.launch { loadGit() }
                        WorkspaceTab.BUILD -> scope.launch { loadBuild() }
                        else -> refresh++
                    }
                } },
                stopRun = { target, token -> if (owner == target && runId == token) job?.cancel() },
                openFile = { target, name ->
                    if (target == owner && vm.currentConversationId.value == project.id) {
                        val path = if (directory.isEmpty()) name else "$directory/$name"
                        when {
                            name == ".." -> directory = directory.substringBeforeLast('/', "")
                            name.endsWith("/") -> directory = path.dropLast(1)
                            else -> editor = path
                        }
                    }
                }, submitCommand = { target, command ->
                    if (target != owner || running || vm.currentConversationId.value != project.id) false else {
                        runId = java.util.UUID.randomUUID().toString()
                        live = ""
                        output = (output + WorkspaceOutput(WorkspaceOutputKind.COMMAND, command)).takeLast(20)
                        job = scope.launch {
                            val updates = kotlinx.coroutines.channels.Channel<String>(16)
                            val reader = launch { for (chunk in updates) live = (live + chunk).takeLast(8192) }
                            try {
                                val manager = context.requireContainer().sandboxManagerFactory?.create()
                                val result = if (manager?.isAvailableSync() == true) {
                                    validateProjectShell(command, 120_000)
                                    manager.executeProjectShell(project.id, command, 120_000) { updates.trySend(it) }
                                } else runProjectCommand(context.noBackupFilesDir, project.id, command, manager) { updates.trySend(it) }
                                output += WorkspaceOutput(if (result.exitCode == 0) WorkspaceOutputKind.STDOUT else WorkspaceOutputKind.STDERR,
                                    listOf(result.stdout, result.stderr, "exit ${result.exitCode}").filter { it.isNotBlank() }.joinToString("\n"))
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { output += WorkspaceOutput(WorkspaceOutputKind.STDERR, e.message.orEmpty()) }
                            finally { updates.close(); reader.cancel(); live = ""; runId = null }
                        }
                        true
                    }
                })
            if (downloading) LinearProgressIndicator(Modifier.fillMaxWidth())
            artifactError?.let { error ->
                AlertDialog(onDismissRequest = { artifactError = null }, text = { Text(error) },
                    confirmButton = { TextButton(onClick = { artifactError = null }) { Text("OK") } })
            }
            DeveloperWorkspaceScreen(owner, snapshot, actions, back)
            editor?.let { path -> ProjectEditor(store, path, false, { editor = null }, { editor = null; refresh++ }) }
        }
    }
}
