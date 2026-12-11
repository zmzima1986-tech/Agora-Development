package com.newoether.agora

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.newoether.agora.ui.common.AgoraSnackbar
import com.newoether.agora.util.snackbarTimeoutMillis
import kotlinx.coroutines.delay

@Composable
internal fun BoxScope.MainSnackbar(
    snackbarHostState: SnackbarHostState,
    snackbarVersion: Int,
    snackbarBottomPadding: Dp,
    spatial: Boolean,
) {
    val accessibilityManager = LocalAccessibilityManager.current
    val current = snackbarHostState.currentSnackbarData
    var showing by remember { mutableStateOf(false) }
    var content by remember { mutableStateOf<SnackbarData?>(null) }

    LaunchedEffect(current, snackbarVersion) {
        if (current != null) {
            if (showing) { showing = false; delay(200) }
            content = current
            showing = true
        } else {
            showing = false
            delay(400)
            content = null
        }
    }

    LaunchedEffect(content, accessibilityManager) {
        val data = content ?: return@LaunchedEffect
        val timeoutMillis = snackbarTimeoutMillis(data.visuals, accessibilityManager)
        if (timeoutMillis != Long.MAX_VALUE) {
            delay(timeoutMillis)
            if (snackbarHostState.currentSnackbarData === data) {
                data.dismiss()
            }
        }
    }

    AnimatedVisibility(
        visible = showing,
        enter = if (spatial) {
            fadeIn(tween(400)) + scaleIn(tween(400), initialScale = 0.8f)
        } else {
            fadeIn(tween(400))
        },
        exit = if (spatial) {
            fadeOut(tween(400)) + scaleOut(tween(400), targetScale = 0.8f)
        } else {
            fadeOut(tween(400))
        },
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = snackbarBottomPadding + 2.dp)
    ) {
        content?.let { data -> AgoraSnackbar(data) }
    }
}
