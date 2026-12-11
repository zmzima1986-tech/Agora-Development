package com.newoether.agora.developer

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.newoether.agora.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun GitHubBindingDialog(git: ProjectGitHub, onClose: () -> Unit, onSaved: () -> Unit) {
    var repo by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = { if (!busy) onClose() }, title = { Text("GitHub") }, text = {
        Column {
            OutlinedTextField(repo, { repo = it }, singleLine = true, enabled = !busy, label = { Text("owner/repository") })
            OutlinedTextField(token, { token = it }, singleLine = true, enabled = !busy,
                visualTransformation = PasswordVisualTransformation(), label = { Text("GitHub token") })
            if (error.isNotEmpty()) Text(error)
        }
    }, confirmButton = {
        TextButton(enabled = !busy && repo.isNotBlank() && token.isNotBlank(), onClick = {
            busy = true
            scope.launch {
                try { git.bind(repo.trim(), token.trim()); token = ""; onSaved() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.message.orEmpty() }
                finally { busy = false }
            }
        }) { Text(stringResource(R.string.save)) }
    }, dismissButton = {
        TextButton(onClick = onClose, enabled = !busy) { Text(stringResource(R.string.cancel)) }
    })
}
