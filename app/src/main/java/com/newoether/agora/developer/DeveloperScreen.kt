package com.newoether.agora.developer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.newoether.agora.AgoraApplication
import com.newoether.agora.R
import com.newoether.agora.viewmodel.ChatViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DeveloperScreen(viewModel: ChatViewModel, onDismiss: () -> Unit, onChat: (String) -> Unit) {
    val context = LocalContext.current
    val repo = remember { (context.applicationContext as AgoraApplication).requireContainer().conversationRepository }
    val conversations by viewModel.conversations.collectAsState()
    val projects = conversations.orEmpty().filter { isDeveloperProject(it.id) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize()) {
            val id = selected
            if (id == null) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.developer_title), style = MaterialTheme.typography.headlineSmall)
                    OutlinedTextField(name, { name = it }, singleLine = true,
                        label = { Text(stringResource(R.string.developer_project_name)) })
                    Button(enabled = !creating && name.trim().length in 1..80, onClick = {
                        creating = true
                        scope.launch {
                            try {
                                selected = repo.createConversation(name.trim(), developerProject = true)
                                name = ""
                                status = ""
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { status = e.message ?: e.javaClass.simpleName }
                            finally { creating = false }
                        }
                    }) { Text(stringResource(R.string.developer_create_project)) }
                    projects.forEach { project ->
                        TextButton(onClick = { selected = project.id }) { Text(project.title) }
                    }
                    if (status.isNotEmpty()) Text(status)
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.back)) }
                }
            } else {
                val store = remember(id) { DeveloperWorkspace(context.noBackupFilesDir, id) }
                key(id) {
                    ProjectFiles(store, projects.firstOrNull { it.id == id }?.title.orEmpty(),
                        onChat = { onChat(id) }, onBack = { selected = null })
                }
            }
        }
    }
}

@Composable
private fun ProjectFiles(store: DeveloperWorkspace, title: String, onChat: () -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var directory by rememberSaveable { mutableStateOf("") }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf(emptyList<String>()) }
    var path by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var newFile by rememberSaveable { mutableStateOf(false) }
    var command by rememberSaveable { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val importZip = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            running = true
            scope.launch {
                try {
                    kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openInputStream(uri)).use(store::importZip)
                    }
                    reload++
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { output = e.message ?: e.javaClass.simpleName }
                finally { running = false }
            }
        }
    }
    LaunchedEffect(directory, offset, reload) {
        entries = emptyList()
        try {
            entries = withContext(Dispatchers.IO) { store.list(directory, offset) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { output = e.message ?: e.javaClass.simpleName }
    }
    fun relative(name: String) = if (directory.isEmpty()) name else "$directory/$name"
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Button(onClick = onChat) { Text(stringResource(R.string.developer_chat)) }
        if (directory.isEmpty() && offset == 0 && entries.isEmpty()) {
            TextButton(enabled = !running, onClick = {
                importZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            }) { Text(stringResource(R.string.developer_import_zip)) }
        }
        Text(directory.ifEmpty { "/" }, fontFamily = FontFamily.Monospace)
        if (directory.isNotEmpty()) TextButton(onClick = {
            directory = directory.substringBeforeLast('/', ""); offset = 0
        }) { Text("..") }
        entries.forEach { entry ->
            TextButton(onClick = {
                if (entry.endsWith("/")) {
                    directory = relative(entry.dropLast(1)); offset = 0
                } else {
                    newFile = false; editing = relative(entry)
                }
            }) { Text(entry) }
        }
        Row {
            if (offset > 0) TextButton(onClick = { offset -= 100 }) { Text("←") }
            if (entries.size == 100) TextButton(onClick = { offset += 100 }) { Text("→") }
        }
        OutlinedTextField(path, { path = it }, singleLine = true,
            label = { Text(stringResource(R.string.developer_file_path)) })
        TextButton(enabled = path.isNotBlank(), onClick = { newFile = true; editing = relative(path) }) {
            Text(stringResource(R.string.developer_new_file))
        }
        OutlinedTextField(command, { command = it }, singleLine = true, label = {
            Text(stringResource(R.string.developer_command))
        }, supportingText = { Text("pwd · ls · wc · sha256sum") })
        TextButton(enabled = !running && command.isNotBlank(), onClick = {
            val line = command
            running = true
            scope.launch {
                try { output = withContext(Dispatchers.IO) { store.command(line) } }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { output = e.message ?: e.javaClass.simpleName }
                finally { running = false }
            }
        }) { Text(stringResource(R.string.developer_run)) }
        if (output.isNotEmpty()) Text(output, fontFamily = FontFamily.Monospace)
        TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
    }
    editing?.let { file ->
        key(file) {
            ProjectEditor(store, file, newFile, onClose = { editing = null }, onSaved = {
                editing = null; path = ""; reload++
            })
        }
    }
}

@Composable
internal fun ProjectEditor(store: DeveloperWorkspace, path: String, create: Boolean, onClose: () -> Unit, onSaved: () -> Unit) {
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    var revision by rememberSaveable { mutableStateOf(if (create) "new" else "") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(path) {
        if (revision.isEmpty()) {
            try {
                val page = withContext(Dispatchers.IO) { store.read(path, 0, DeveloperWorkspace.MAX_BYTES) }
                text = page.text
                revision = page.revision
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: e.javaClass.simpleName }
        }
    }
    AlertDialog(onDismissRequest = {}, title = { Text(path) }, text = {
        Column {
            OutlinedTextField(text, { if (it.toByteArray().size <= DeveloperWorkspace.MAX_BYTES) text = it },
                enabled = revision.isNotEmpty() && !busy, minLines = 4, maxLines = 12)
            if (status.isNotEmpty()) Text(status)
        }
    }, confirmButton = {
        TextButton(enabled = revision.isNotEmpty() && !busy, onClick = {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { store.write(path, text, revision) }
                    onSaved()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { status = e.message ?: e.javaClass.simpleName }
                finally { busy = false }
            }
        }) { Text(stringResource(R.string.save)) }
    }, dismissButton = {
        TextButton(enabled = !busy, onClick = onClose) { Text(stringResource(R.string.cancel)) }
    })
}
