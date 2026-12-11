package com.newoether.agora.developer

import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun Context.githubLifecycleOwner(): LifecycleOwner? {
    var current = this
    repeat(16) {
        if (current is LifecycleOwner) return current as LifecycleOwner
        val next = (current as? ContextWrapper)?.baseContext ?: return null
        if (next === current) return null
        current = next
    }
    return null
}

@Composable
internal fun GitHubBindingDialog(git: ProjectGitHub, onClose: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var appUrl by remember { mutableStateOf<String?>(null) }
    var initialized by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    var token by remember { mutableStateOf("") }
    var repo by remember { mutableStateOf(git.permissionBinding()?.repository.orEmpty()) }
    var options by remember { mutableStateOf<List<GitHubInstalledRepository>>(emptyList()) }
    var selected by remember { mutableStateOf<GitHubInstalledRepository?>(null) }
    var filter by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var signingIn by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val failure = stringResource(R.string.github_auth_failed)
    fun browse(url: String) {
        uriHandler.openUri(url)
    }

    DisposableEffect(context) {
        val lifecycle = context.githubLifecycleOwner()?.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && appUrl != null && !manual && !signingIn) refresh++
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(git) {
        try {
            appUrl = withContext(Dispatchers.IO) { git.localAppStore.read()?.installUrl }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = failure }
        finally { initialized = true }
    }
    LaunchedEffect(appUrl, refresh, manual) {
        if (appUrl == null || manual) return@LaunchedEffect
        busy = true
        error = ""
        try {
            // Give the user time to finish the official installation page. Stop polling once a repository is available.
            for (attempt in 0..11) {
                options = git.installedRepositories()
                if (options.isNotEmpty()) break
                if (attempt < 11) delay(5000)
            }
            selected = options.firstOrNull { it == selected } ?: options.firstOrNull { it.name.equals(repo, true) }
                ?: options.singleOrNull()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = failure }
        finally { busy = false }
    }
    AlertDialog(onDismissRequest = { onClose() }, title = { Text("GitHub") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!initialized || signingIn) {
                Text(stringResource(R.string.github_auth_app_help))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else if (!manual) {
                if (appUrl == null) {
                    Text(stringResource(R.string.github_auth_app_help))
                    Button(enabled = !busy, onClick = {
                        signingIn = true
                        error = ""
                        scope.launch {
                            try {
                                val registered = withContext(Dispatchers.IO) {
                                    GitHubAppRegistration().use { flow ->
                                        withContext(Dispatchers.Main) { browse(flow.startUrl) }
                                        flow.complete(git.localAppStore)
                                    }
                                }
                                appUrl = registered.installUrl
                            } catch (e: CancellationException) { throw e }
                            catch (e: GitHubRegistrationFailure) { error = "$failure (GitHub: ${e.stage})" }
                            catch (_: Exception) { error = failure }
                            finally { signingIn = false }
                        }
                    }) { Text(stringResource(R.string.github_auth_sign_in)) }
                } else {
                    Text(stringResource(R.string.github_auth_install_help))
                    Button(onClick = { try { browse(requireNotNull(appUrl)) } catch (_: Exception) { error = failure } }) {
                        Text(stringResource(R.string.github_auth_manage))
                    }
                    TextButton(onClick = { refresh++ }) { Text(stringResource(R.string.github_auth_repositories)) }
                    if (options.isNotEmpty()) {
                        OutlinedTextField(filter, { filter = it }, singleLine = true,
                            label = { Text("owner/repository") })
                        for (item in options.filter { it.name.contains(filter, true) }.take(100)) {
                            Row {
                                RadioButton(selected = selected == item, enabled = !busy, onClick = { selected = item })
                                TextButton(enabled = !busy, onClick = { selected = item }) { Text(item.name) }
                            }
                        }
                    }
                }
                TextButton(enabled = !busy, onClick = { manual = true; error = "" }) {
                    Text(stringResource(R.string.github_auth_manual))
                }
            } else {
                // Legacy fallback only. Normal sign-in never asks the user to create or copy a token.
                OutlinedTextField(repo, { repo = it }, singleLine = true, enabled = !busy,
                    label = { Text("owner/repository") })
                OutlinedTextField(token, { token = it }, singleLine = true, enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(), label = { Text("GitHub token") })
                TextButton(enabled = !busy, onClick = { try { browse(githubTokenTemplate(repo)) } catch (_: Exception) { error = failure } }) {
                    Text(stringResource(R.string.github_auth_template))
                }
                TextButton(enabled = !busy, onClick = { token = ""; manual = false; error = "" }) {
                    Text(stringResource(R.string.github_auth_sign_in))
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        val ready = if (manual) repo.isNotBlank() && token.isNotBlank() else selected != null && selected in options
        TextButton(enabled = initialized && !busy && !signingIn && ready, onClick = {
            busy = true
            val legacy = manual
            val chosen = selected
            val name = repo.trim()
            val secret = token.trim()
            scope.launch {
                try {
                    if (legacy) git.bind(name, secret) else git.bindInstalled(requireNotNull(chosen))
                    token = ""
                    onSaved()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = failure }
                finally { busy = false }
            }
        }) { Text(stringResource(R.string.save)) }
    }, dismissButton = {
        TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) }
    })
}
