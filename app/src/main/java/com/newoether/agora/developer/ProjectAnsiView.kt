// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.developer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.newoether.agora.sandbox.SandboxManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Reconstruct from retained raw bytes; continue by absolute byte offset without replaying commands. */
@Composable
internal fun ProjectAnsiView(project: String, job: String, manager: SandboxManager, rows: Int, cols: Int,
    onInputModes: (ProjectAnsiScreen.InputModes) -> Unit = {}) {
    var frame by remember(project, job) { mutableStateOf<ProjectAnsiScreen.Snapshot?>(null) }
    var incomplete by remember(project, job) { mutableStateOf(false) }
    var error by remember(project, job) { mutableStateOf<String?>(null) }
    val dimensions by rememberUpdatedState(rows to cols)
    val reportModes by rememberUpdatedState(onInputModes)
    LaunchedEffect(project, job, manager) {
        var offset = 0L
        var screen = ProjectAnsiScreen(dimensions.first, dimensions.second)
        while (true) {
            try {
                val size = dimensions
                val update = withContext(Dispatchers.IO) {
                    screen.resize(size.first, size.second)
                    var dropped = false
                    var more = false
                    for (i in 0 until 16) {
                        val page = TerminalLog.parse(JSONObject(manager.projectJobOutput(project, job, offset, 32768)))
                        if (page.start > offset) {
                            screen = ProjectAnsiScreen(size.first, size.second)
                            dropped = true
                        }
                        screen.feed(page.text)
                        val advanced = page.next > offset
                        offset = page.next
                        more = advanced && page.next < page.total
                        if (!more) break
                    }
                    Triple(screen.snapshot(), dropped, more)
                }
                frame = update.first
                incomplete = incomplete || update.second
                reportModes(if (incomplete || update.third) ProjectAnsiScreen.InputModes() else update.first.inputModes)
                error = null
                delay(if (update.third) 50 else 500)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                reportModes(ProjectAnsiScreen.InputModes())
                error = e.message ?: "Terminal output unavailable"; delay(1000)
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        // The raw byte log remains accessible for audit; a truncated replay cannot recover old screen state.
        if (incomplete) Text("ANSI: …", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
        val output = frame
        if (output != null) {
            val text = remember(output) {
                buildAnnotatedString {
                    output.lines.forEachIndexed { y, row ->
                        if (y != 0) append("\n")
                        row.forEachIndexed { x, cell ->
                            if (!cell.continuation) {
                                val s = cell.style
                                var foreground = s.foreground?.let { Color(it) } ?: Color(0xffd5dde5)
                                var background = s.background?.let { Color(it) } ?: Color(0xff11151b)
                                if (s.inverse != (output.cursor && output.row == y &&
                                        (output.column == x || output.column == x + 1 && row.getOrNull(x + 1)?.continuation == true))) {
                                    val old = foreground; foreground = background; background = old
                                }
                                pushStyle(SpanStyle(color = foreground, background = background,
                                    fontWeight = if (s.bold) FontWeight.Bold else FontWeight.Normal,
                                    textDecoration = if (s.underline) TextDecoration.Underline else TextDecoration.None))
                                append(cell.text)
                                pop()
                            }
                        }
                    }
                }
            }
            Text(text, modifier = Modifier.weight(1f).fillMaxWidth()
                .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(8.dp),
                fontFamily = FontFamily.Monospace, softWrap = false,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
