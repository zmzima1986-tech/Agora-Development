// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.developer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.newoether.agora.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class DeveloperWorkspaceUiMode(val enabled: Boolean, val toggle: (() -> Unit)?)
internal val LocalDeveloperWorkspaceMode = staticCompositionLocalOf<DeveloperWorkspaceUiMode?> { null }

@Composable
internal fun rememberDeveloperWorkspaceMode(onMessage: (String) -> Unit): DeveloperWorkspaceUiMode {
    val context = LocalContext.current.applicationContext
    val base = context.noBackupFilesDir
    var enabled by remember(base) { mutableStateOf(DeveloperWorkspaceMode.isEnabled(base)) }
    var changing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val message by rememberUpdatedState(onMessage)
    return DeveloperWorkspaceUiMode(enabled, if (changing) null else {
        {
            if (!changing) {
                changing = true
                val next = !enabled
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { DeveloperWorkspaceMode.setEnabled(base, next) }
                        enabled = next
                        message(context.getString(if (next) R.string.project_workspace_enabled else R.string.project_workspace_disabled))
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { message(e.message ?: "Workspace mode could not be saved") }
                    finally { changing = false }
                }
            }
        }
    })
}

/** One stable circular control; green means project tools enabled, grey means disabled. */
@Composable
internal fun DeveloperWorkspaceToggleButton(mode: DeveloperWorkspaceUiMode, size: Dp) {
    val background = if (mode.enabled) Color(0xFF197A48) else Color(0xFF62666D)
    IconToggleButton(
        checked = mode.enabled,
        onCheckedChange = { mode.toggle?.invoke() },
        enabled = mode.toggle != null,
        modifier = Modifier.size(size).background(background, CircleShape),
    ) {
        Icon(
            Icons.Default.Terminal,
            contentDescription = stringResource(if (mode.enabled)
                R.string.project_workspace_disconnect else R.string.project_workspace_connect),
            tint = Color.White,
            modifier = Modifier.size(22.dp),
        )
    }
}
