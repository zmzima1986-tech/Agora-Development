package com.newoether.agora.developer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GitHubBindingDialog(git: ProjectGitHub, onClose: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val clientId = stringResource(R.string.agora_github_client_id)
    val configured = validGitHubClientId(clientId)
    var repo by remember { mutableStateOf(git.permissionBinding()?.repository.orEmpty()) }
    var token by remember { mutableStateOf("") }
    var deviceToken by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf<GitHubDeviceCode?>(null) }
    var repositories by remember { mutableStateOf<List<String>>(emptyList()) }
    var page by remember { mutableIntStateOf(1) }
    var nextPage by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var signingIn by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    suspend fun listRepos(secret: String, requestedPage: Int) {
        val result = withContext(Dispatchers.IO) { ProjectGitHubApi(secret).repositories(requestedPage) }
        val rows = result.getJSONArray("repositories")
        repositories = (0 until rows.length()).map { rows.getJSONObject(it) }
            .filter { !it.optBoolean("archived") }.map { it.getString("full_name") }
        page = requestedPage
        nextPage = result.optInt("next_page", 0).takeIf { it > requestedPage }
    }
    fun openBrowser(url: String) {
        try { uriHandler.openUri(url) }
        catch (_: Exception) { error = context.getString(R.string.github_auth_failed) }
    }
    AlertDialog(onDismissRequest = { if (!busy) onClose() }, title = { Text("GitHub") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (configured && deviceToken == null && !signingIn) {
                Button(enabled = !busy, onClick = {
                    signingIn = true
                    error = ""
                    scope.launch {
                        try {
                            val login = GitHubDeviceLogin(clientId)
                            val session = login.start()
                            code = session
                            val secret = login.await(session)
                            deviceToken = secret
                            code = null
                            listRepos(secret, 1)
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error = context.getString(R.string.github_auth_failed) }
                        finally { signingIn = false; code = null }
                    }
                }) { Text(stringResource(R.string.github_auth_sign_in)) }
            }
            if (signingIn) {
                code?.let { session ->
                    Text(stringResource(R.string.github_auth_code))
                    Text(session.userCode, style = MaterialTheme.typography.headlineSmall)
                    Button(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("GitHub device code", session.userCode))
                        openBrowser("https://github.com/login/device")
                    }) { Text(stringResource(R.string.github_auth_open)) }
                }
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                if (deviceToken == null) {
                    Text(stringResource(R.string.github_auth_template_help))
                    Button(enabled = !busy, onClick = { openBrowser(githubTokenTemplate(repo)) }) {
                        Text(stringResource(R.string.github_auth_template))
                    }
                    OutlinedTextField(token, { token = it; repositories = emptyList(); page = 1; nextPage = null }, singleLine = true,
                        enabled = !busy, visualTransformation = PasswordVisualTransformation(), label = { Text("GitHub token") })
                }
                OutlinedTextField(repo, { repo = it }, singleLine = true, enabled = !busy,
                    label = { Text("owner/repository") })
                val secret = deviceToken ?: token.trim()
                if (secret.isNotBlank()) {
                    TextButton(enabled = !busy, onClick = {
                        busy = true; error = ""
                        scope.launch {
                            try { listRepos(secret, 1) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { error = context.getString(R.string.github_auth_failed) }
                            finally { busy = false }
                        }
                    }) { Text(stringResource(R.string.github_auth_repositories)) }
                }
                for (name in repositories) {
                    Row {
                        RadioButton(selected = repo.equals(name, true), enabled = !busy, onClick = { repo = name })
                        TextButton(enabled = !busy, onClick = { repo = name }) { Text(name) }
                    }
                }
                if (page > 1 || nextPage != null) Row {
                    for (delta in listOf(-1, 1)) TextButton(enabled = !busy &&
                        (if (delta < 0) page > 1 else nextPage != null),
                        onClick = {
                            val requested = if (delta < 0) page - 1 else nextPage ?: return@TextButton
                            busy = true; error = ""
                            scope.launch {
                                try { listRepos(secret, requested) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { error = context.getString(R.string.github_auth_failed) }
                                finally { busy = false }
                            }
                        }) { Text(stringResource(if (delta > 0) R.string.project_terminal_newer else R.string.project_terminal_older)) }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        val secret = deviceToken ?: token.trim()
        TextButton(enabled = !busy && !signingIn && repo.isNotBlank() && secret.isNotBlank(), onClick = {
            busy = true
            val selected = repo.trim()
            scope.launch {
                try { git.bind(selected, secret); token = ""; deviceToken = null; onSaved() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = context.getString(R.string.github_auth_failed) }
                finally { busy = false }
            }
        }) { Text(stringResource(R.string.save)) }
    }, dismissButton = {
        TextButton(onClick = onClose, enabled = !busy) { Text(stringResource(R.string.cancel)) }
    })
}
