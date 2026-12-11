// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.developer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.sandbox.SandboxManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val HISTORY_PAGE = 20
private const val LOG_PAGE = 32768
private const val POLL_MS = 1000L

internal data class TerminalJob(
    val id: String, val command: String, val state: String, val agent: Boolean,
    val pty: Boolean, val ready: Boolean, val bytes: Long, val exitCode: Int?,
    val error: String?, val persistenceError: String?,
) {
    val active: Boolean get() = state in setOf("queued", "running", "stopping", "settling")
    val acceptsInput: Boolean get() = state == "running" && pty && ready && !agent

    companion object {
        fun parse(json: JSONObject) = TerminalJob(
            json.getString("job_id"), json.getString("command"), json.getString("state"),
            json.getString("owner") == "agent", json.getBoolean("pty"),
            json.optBoolean("pty_ready"), json.getLong("output_bytes"),
            if (json.isNull("exit_code")) null else json.getInt("exit_code"),
            json.optString("error_message").takeIf { it.isNotBlank() },
            json.optString("persistence_error").takeIf { it.isNotBlank() },
        )
    }
}

internal data class TerminalLog(val text: String, val start: Long, val next: Long, val total: Long, val dropped: Long) {
    companion object {
        fun parse(json: JSONObject): TerminalLog {
            require(json.getString("stream") == "stdout+stderr")
            val start = json.getLong("offset")
            val next = json.getLong("next_offset")
            val total = json.getLong("total_bytes")
            val dropped = json.getLong("dropped_bytes")
            require(start >= 0 && next >= start && total >= next && dropped in 0..start)
            return TerminalLog(json.getString("text"), start, next, total, dropped)
        }
    }
}

/** A view of the process-shared sandbox job store. No process or transcript is owned by Compose. */
@Composable
internal fun ProjectTerminalPanel(project: String, manager: SandboxManager?, refresh: Int,
    github: ProjectGitHub? = null, isCurrent: () -> Boolean) {
    if (manager == null) {
        Text(stringResource(R.string.project_terminal_unavailable))
        return
    }
    val current by rememberUpdatedState(isCurrent)
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    var jobs by remember(project) { mutableStateOf(emptyList<TerminalJob>()) }
    var selected by rememberSaveable(project) { mutableStateOf<String?>(null) }
    var historyOffset by remember(project) { mutableIntStateOf(0) }
    var hasMore by remember(project) { mutableStateOf(false) }
    var historyOpen by remember(project) { mutableStateOf(false) }
    var listError by remember(project) { mutableStateOf<String?>(null) }
    var detailError by remember(project, selected) { mutableStateOf<String?>(null) }
    var actionError by remember(project) { mutableStateOf<String?>(null) }
    var busy by remember(project) { mutableStateOf(false) }
    var available by remember(project) { mutableStateOf(false) }
    var detail by remember(project, selected) { mutableStateOf<TerminalJob?>(null) }
    var viewOffset by remember(project, selected) { mutableStateOf<Long?>(null) }
    var log by remember(project, selected, viewOffset) { mutableStateOf<TerminalLog?>(null) }
    var command by remember(project) { mutableStateOf("") }
    var minutes by remember(project) { mutableStateOf("30") }
    var interactive by remember(project) { mutableStateOf(false) }
    var input by remember(project, selected) { mutableStateOf("") }
    var inputModes by remember(project, selected) { mutableStateOf(ProjectAnsiScreen.InputModes()) }
    var resizeOpen by remember(project, selected) { mutableStateOf(false) }
    var rows by remember(project, selected) { mutableStateOf("24") }
    var cols by remember(project, selected) { mutableStateOf("80") }
    var codespacesOpen by remember(project) { mutableStateOf(false) }
    var ansi by rememberSaveable(project, selected) { mutableStateOf(true) }
    var screenRows by remember(project, selected) { mutableIntStateOf(24) }
    var screenCols by remember(project, selected) { mutableIntStateOf(80) }

    LaunchedEffect(project, manager, historyOffset, refresh) {
        while (true) {
            try {
                available = manager.isAvailableSync()
                val response = JSONObject(manager.projectJobs(project, historyOffset, HISTORY_PAGE))
                val array = response.getJSONArray("jobs")
                jobs = (0 until array.length()).map { TerminalJob.parse(array.getJSONObject(it)) }
                hasMore = response.getBoolean("has_more")
                if (selected == null && historyOffset == 0) selected = jobs.firstOrNull()?.id
                listError = null
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { listError = e.message ?: e.javaClass.simpleName }
            delay(POLL_MS)
        }
    }

    LaunchedEffect(project, manager, selected, viewOffset, refresh) {
        val id = selected ?: return@LaunchedEffect
        while (true) {
            try {
                val job = TerminalJob.parse(JSONObject(manager.projectJob(project, id)))
                require(job.id == id)
                detail = job
                val offset = (viewOffset ?: (job.bytes - LOG_PAGE).coerceAtLeast(0)).coerceAtMost(job.bytes)
                // Read only a bounded window. Historical offsets are absolute, even after eviction.
                val old = log
                if (old == null || old.total != job.bytes || old.start < offset || old.next < job.bytes && viewOffset == null) {
                    log = TerminalLog.parse(JSONObject(manager.projectJobOutput(project, id, offset, LOG_PAGE)))
                }
                detailError = null
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { detailError = e.message ?: e.javaClass.simpleName }
            delay(POLL_MS)
        }
    }

    fun act(block: suspend () -> Unit) {
        if (busy || !current()) return
        busy = true
        actionError = null
        scope.launch {
            try {
                if (current()) block()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { actionError = e.message ?: e.javaClass.simpleName }
            finally { busy = false }
        }
    }

    val job = detail
    val currentLog = log
    val scroll = rememberScrollState()
    LaunchedEffect(currentLog?.text, viewOffset) {
        scroll.scrollTo(if (viewOffset == null) scroll.maxValue else 0)
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box {
            OutlinedButton(onClick = { historyOpen = true }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.project_terminal_history), maxLines = 1)
            }
            DropdownMenu(expanded = historyOpen, onDismissRequest = { historyOpen = false }) {
                jobs.forEach { item ->
                    DropdownMenuItem(text = {
                        Text(item.state + " · " + item.command, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }, onClick = { selected = item.id; historyOpen = false })
                }
                if (jobs.isEmpty()) DropdownMenuItem(text = { Text(stringResource(R.string.agora_ws_no_records)) }, onClick = {})
                if (historyOffset > 0) DropdownMenuItem(text = { Text(stringResource(R.string.project_terminal_newer)) },
                    onClick = { historyOffset = (historyOffset - HISTORY_PAGE).coerceAtLeast(0) })
                if (hasMore) DropdownMenuItem(text = { Text(stringResource(R.string.project_terminal_older)) },
                    onClick = { historyOffset += HISTORY_PAGE })
            }
        }
        if (!available) Text(stringResource(R.string.project_terminal_install), style = MaterialTheme.typography.bodySmall)
        listOfNotNull(listError, detailError, actionError, job?.persistenceError, job?.error).distinct().forEach {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, maxLines = 3)
        }
        if (job != null) {
            val label = when (job.state) {
                "queued" -> R.string.agora_ws_queued
                "running" -> R.string.agora_ws_running
                "succeeded" -> R.string.agora_ws_succeeded
                "failed" -> R.string.agora_ws_failed
                "cancelled" -> R.string.agora_ws_cancelled
                "interrupted" -> R.string.project_terminal_interrupted
                "stopping", "settling" -> R.string.project_terminal_stopping
                else -> R.string.agora_ws_unknown
            }
            Text(stringResource(label) + " · " + stringResource(if (job.agent) R.string.project_terminal_agent else R.string.project_terminal_user) +
                (job.exitCode?.let { " · exit " + it } ?: ""), style = MaterialTheme.typography.labelMedium)
            Text(job.command, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (job.active && !job.agent && job.command == CODESPACE_LOGIN) {
                Text(stringResource(R.string.project_codespaces_device_help), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = {
                    try { uriHandler.openUri("https://github.com/login/device") }
                    catch (_: Exception) { actionError = "https://github.com/login/device" }
                }) { Text(stringResource(R.string.project_codespaces_device_open)) }
            }
            if (job.active) {
                OutlinedButton(onClick = { act { manager.stopProjectJob(project, job.id, false) } }, enabled = !busy) {
                    Text(stringResource(R.string.agora_ws_stop))
                }
            }
        }
        if (job?.pty == true) {
            Row {
                FilterChip(selected = ansi, onClick = { ansi = true }, label = { Text("ANSI") })
                FilterChip(selected = !ansi, onClick = { ansi = false; inputModes = ProjectAnsiScreen.InputModes() },
                    label = { Text(stringResource(R.string.project_terminal_history)) })
            }
        }
        val screenActive = job?.pty == true && ansi
        Surface(Modifier.weight(1f).fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium) {
            if (screenActive && job != null) {
                ProjectAnsiView(project, job.id, manager, screenRows, screenCols) { inputModes = it }
            } else SelectionContainer {
                Text(currentLog?.text ?: stringResource(R.string.agora_ws_no_output),
                    Modifier.verticalScroll(scroll).padding(8.dp), fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!screenActive && currentLog != null) {
            Text(stringResource(R.string.project_terminal_log_range, currentLog.start, currentLog.next, currentLog.total),
                style = MaterialTheme.typography.labelSmall)
            if (currentLog.dropped > 0) Text(stringResource(R.string.project_terminal_dropped, currentLog.dropped),
                style = MaterialTheme.typography.labelSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { viewOffset = (currentLog.start - LOG_PAGE).coerceAtLeast(0) },
                    enabled = currentLog.start > 0 && (viewOffset == null || currentLog.dropped <= 3)) {
                    Text(stringResource(R.string.project_terminal_older))
                }
                TextButton(onClick = { viewOffset = currentLog.next },
                    enabled = viewOffset != null && currentLog.next < currentLog.total) {
                    Text(stringResource(R.string.project_terminal_newer))
                }
                TextButton(onClick = { viewOffset = null }, enabled = viewOffset != null) {
                    Text(stringResource(R.string.agora_ws_follow))
                }
            }
        }
        if (job?.acceptsInput == true) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(input, { if (it.toByteArray().size <= 4080 && it.none(Char::isISOControl)) input = it },
                    label = { Text(stringResource(R.string.project_terminal_input)) }, singleLine = true,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    val text = (if (screenActive) inputModes else ProjectAnsiScreen.InputModes()).paste(input)
                    act { manager.writeProjectPty(project, job.id, text); input = "" }
                }, enabled = !busy && input.isNotEmpty()) { Text(stringResource(R.string.project_terminal_send)) }
                TextButton(onClick = {
                    val modes = if (screenActive) inputModes else ProjectAnsiScreen.InputModes()
                    val line = modes.paste(input) + "\r"
                    act { manager.writeProjectPty(project, job.id, line); input = "" }
                }, enabled = !busy) { Text("↵") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                val modes = if (screenActive) inputModes else ProjectAnsiScreen.InputModes()
                for ((label, key) in listOf("Ctrl-C" to "\u0003", "Ctrl-D" to "\u0004", "Esc" to "\u001b",
                    "Tab" to "\t", "←" to modes.arrow('D'), "↑" to modes.arrow('A'), "↓" to modes.arrow('B'),
                    "→" to modes.arrow('C'), "Home" to modes.arrow('H'), "End" to modes.arrow('F'),
                    "PgUp" to "\u001b[5~", "PgDn" to "\u001b[6~", "Del" to "\u001b[3~",
                    "⌫" to "\u007f", "Enter" to "\r")) {
                    TextButton(onClick = { act { manager.writeProjectPty(project, job.id, key) } }, enabled = !busy) {
                        Text(label)
                    }
                }
                TextButton(onClick = { resizeOpen = true }, enabled = !busy) { Text(stringResource(R.string.project_terminal_resize)) }
            }
        } else if (job?.pty == true && job.active) {
            Text(stringResource(R.string.project_terminal_waiting_pty), style = MaterialTheme.typography.bodySmall)
        }
        if (resizeOpen && job?.acceptsInput == true) {
            val rowCount = rows.toIntOrNull()
            val colCount = cols.toIntOrNull()
            AlertDialog(onDismissRequest = { resizeOpen = false },
                title = { Text(stringResource(R.string.project_terminal_resize)) },
                text = { Column {
                    OutlinedTextField(rows, { rows = it.take(3) }, label = { Text(stringResource(R.string.project_terminal_rows)) })
                    OutlinedTextField(cols, { cols = it.take(3) }, label = { Text(stringResource(R.string.project_terminal_cols)) })
                } },
                confirmButton = { TextButton(enabled = !busy && rowCount != null && rowCount in 2..500 && colCount != null && colCount in 2..500,
                    onClick = {
                        val rr = rowCount ?: return@TextButton
                        val cc = colCount ?: return@TextButton
                        act {
                            manager.resizeProjectPty(project, job.id, rr, cc)
                            screenRows = rr; screenCols = cc; resizeOpen = false
                        }
                    }) { Text("OK") } })
        }
        if (job?.active != true) {
            if (github != null) OutlinedButton(onClick = { if (current()) codespacesOpen = true },
                enabled = available && !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.project_codespaces_title))
            }
            OutlinedTextField(command, { if (it.length <= 8192) command = it },
                label = { Text(stringResource(R.string.agora_ws_command)) }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = interactive, onCheckedChange = { interactive = it }, enabled = !busy)
                Text("PTY", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.weight(1f))
                OutlinedTextField(minutes, { if (it.length <= 4 && it.all(Char::isDigit)) minutes = it },
                    modifier = Modifier.width(110.dp), label = { Text(stringResource(R.string.project_terminal_minutes)) }, singleLine = true)
            }
            val duration = minutes.toIntOrNull()
            Button(onClick = {
                val timeout = duration ?: return@Button
                val submitted = command
                val pty = interactive
                act {
                    val started = TerminalJob.parse(JSONObject(manager.startProjectJob(project, submitted, timeout * 60_000, false, pty)))
                    selected = started.id
                    historyOffset = 0
                    command = ""
                }
            }, enabled = available && !busy && command.isNotBlank() && duration != null && duration in 1..1440,
                modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.agora_ws_run)) }
        }
        if (codespacesOpen && github != null) {
            ProjectCodespacesDialog(project, github, manager, isCurrent = current,
                onStarted = { selected = it; historyOffset = 0; codespacesOpen = false },
                close = { codespacesOpen = false })
        }
    }
}
