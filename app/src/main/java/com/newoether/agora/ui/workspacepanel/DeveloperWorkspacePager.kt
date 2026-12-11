// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.ui.workspacepanel

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.ui.motion.LocalAgoraMotionPolicy
import kotlinx.coroutines.launch

/**
 * A presentation-only two-page host. Install at the existing Chat presentation boundary,
 * with one owner for drawer/pager gestures. The caller retains the sole chat ViewModel, Run,
 * project selection, data source, permission checks and dispatch authority.
 *
 * [navigationBlocked] is true while another overlay or modal owns navigation.
 * [allowSwipe] is true only when the existing drawer/gesture owner permits pager gestures.
 * [chat] must use `covered` to suspend hidden-chat feedback/back handling; never cancel work
 * because the page changed. Both page compositions are retained during page changes.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DeveloperWorkspacePager(
    workspace: @Composable (returnToChat: () -> Unit) -> Unit,
    allowSwipe: Boolean,
    navigationBlocked: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    chat: @Composable (openWorkspace: () -> Unit, covered: Boolean) -> Unit,
) {
    val pager = rememberPagerState(initialPage = 0, pageCount = { if (enabled) 2 else 1 })
    val scope = rememberCoroutineScope()
    val motion = LocalAgoraMotionPolicy.current
    val focus = LocalFocusManager.current

    fun go(page: Int) {
        if (navigationBlocked || (page == 1 && !enabled)) return
        focus.clearFocus()
        scope.launch {
            if (motion.allowSpatialTransitions) pager.animateScrollToPage(page)
            else pager.scrollToPage(page)
        }
    }

    val chatCovered = enabled && (pager.currentPage != 0 || pager.targetPage != 0 ||
        pager.currentPageOffsetFraction > 0.001f)
    androidx.compose.runtime.LaunchedEffect(enabled) {
        if (!enabled) pager.scrollToPage(0)
    }

    HorizontalPager(
        state = pager,
        modifier = modifier.fillMaxSize(),
        beyondViewportPageCount = if (enabled) 1 else 0,
        userScrollEnabled = enabled && allowSwipe && !navigationBlocked && motion.allowSpatialTransitions,
    ) { page ->
        when (page) {
            0 -> chat({ go(1) }, chatCovered)
            1 -> {
                var visited by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                androidx.compose.runtime.LaunchedEffect(chatCovered) { if (chatCovered) visited = true }
                if (enabled && (visited || chatCovered)) workspace { go(0) }
            }
        }
    }
    // Register after the page content. The hidden chat must also disable its own Back handlers.
    BackHandler(enabled = chatCovered && !navigationBlocked) { go(0) }
}

/** Place in the existing ChatTopBar so the workspace remains reachable without a swipe. */
@Composable
fun OpenDeveloperWorkspaceButton(onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(Icons.Default.Terminal, contentDescription = stringResource(R.string.agora_ws_open))
    }
}
