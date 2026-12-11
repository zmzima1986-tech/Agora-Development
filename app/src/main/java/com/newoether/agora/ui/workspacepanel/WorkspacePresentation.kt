// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.ui.workspacepanel

/** UI projection only. The existing project/session owner supplies these identities and data. */
data class WorkspaceOwner(val conversationId: String, val projectId: String) {
    init {
        require(conversationId.isNotBlank())
        require(projectId.isNotBlank())
    }
}

enum class WorkspaceTab { TERMINAL, GITHUB, FILES, TASKS, BUILD }

enum class WorkspaceRunStatus { UNKNOWN, QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED }

enum class WorkspaceOutputKind { COMMAND, STDOUT, STDERR, INFO }

/** No status is inferred from free text or from the existence of a callback. */
sealed interface WorkspaceRead<out T> {
    data object NotConnected : WorkspaceRead<Nothing>
    data object Loading : WorkspaceRead<Nothing>
    data class Failed(val message: String) : WorkspaceRead<Nothing>
    data class Ready<T>(val data: T) : WorkspaceRead<T>
}

data class WorkspaceOutput(val kind: WorkspaceOutputKind, val text: String)

data class WorkspaceTerminal(
    val output: List<WorkspaceOutput>,
    /** Must be supplied by the actual command execution owner. */
    val acceptsCommands: Boolean = false,
    /** Exact active execution identity, if the owner supports stopping it. */
    val stoppableRunId: String? = null,
)

data class WorkspaceCommit(val sha: String, val subject: String)

data class WorkspaceGit(
    val repository: String?,
    val branch: String?,
    val head: String?,
    val hasChanges: Boolean?,
    val commits: List<WorkspaceCommit> = emptyList(),
)

data class WorkspaceFile(val relativePath: String, val changeLabel: String? = null)

data class WorkspaceTask(
    val id: String,
    val title: String,
    val status: WorkspaceRunStatus,
    val detail: String? = null,
)

data class WorkspaceArtifact(val id: String, val name: String)

data class WorkspaceBuild(
    val runId: String?,
    val status: WorkspaceRunStatus,
    val output: List<WorkspaceOutput>,
    val artifacts: List<WorkspaceArtifact> = emptyList(),
)

/** A bounded, redacted projection from Astra's/Agora's real state; not a new task store. */
data class WorkspaceSnapshot(
    val owner: WorkspaceOwner,
    val projectName: String,
    val terminal: WorkspaceRead<WorkspaceTerminal> = WorkspaceRead.NotConnected,
    val git: WorkspaceRead<WorkspaceGit> = WorkspaceRead.NotConnected,
    val files: WorkspaceRead<List<WorkspaceFile>> = WorkspaceRead.NotConnected,
    val tasks: WorkspaceRead<List<WorkspaceTask>> = WorkspaceRead.NotConnected,
    val build: WorkspaceRead<WorkspaceBuild> = WorkspaceRead.NotConnected,
)

/** Callbacks must delegate to the canonical owner, revalidate identity and permissions, and return promptly. */
data class WorkspaceActions(
    val connectGitHub: ((WorkspaceOwner) -> Unit)? = null,
    val refresh: ((WorkspaceOwner, WorkspaceTab) -> Unit)? = null,
    /** True means the command was admitted, NOT that it executed successfully. */
    val submitCommand: ((WorkspaceOwner, String) -> Boolean)? = null,
    val stopRun: ((WorkspaceOwner, String) -> Unit)? = null,
    val openFile: ((WorkspaceOwner, String) -> Unit)? = null,
    val openArtifact: ((WorkspaceOwner, String, String) -> Unit)? = null,
    val openProjects: (() -> Unit)? = null,
    val gitTransfer: ((WorkspaceOwner) -> Unit)? = null,
)

/** Reject a late result for another conversation or project instead of displaying it. */
internal fun WorkspaceSnapshot?.forOwner(owner: WorkspaceOwner?): WorkspaceSnapshot? =
    this?.takeIf { owner != null && it.owner == owner }

/** Reject blank commands. Never modify a nonblank command before handing it to the real executor. */
internal fun canSubmitWorkspaceCommand(
    command: String,
    terminal: WorkspaceTerminal,
    hasCallback: Boolean,
): Boolean = hasCallback && terminal.acceptsCommands && command.isNotBlank() && command.length <= 8192

internal data class WorkspaceOutputWindow(
    val entries: List<WorkspaceOutput>,
    val omittedEntries: Int,
    val omittedCharacters: Long,
) {
    val isTruncated: Boolean get() = omittedEntries > 0 || omittedCharacters > 0
}

/** Display only a bounded suffix of real output. The original owner retains the full log. */
internal fun workspaceOutputWindow(
    output: List<WorkspaceOutput>,
    maxEntries: Int = 400,
    maxCharacters: Int = 96_000,
    maxEntryCharacters: Int = 12_000,
): WorkspaceOutputWindow {
    require(maxEntries > 0 && maxCharacters > 0 && maxEntryCharacters > 0)
    val result = ArrayList<WorkspaceOutput>(minOf(output.size, maxEntries))
    var remaining = maxCharacters
    var omittedCharacters = 0L
    var index = output.lastIndex
    while (index >= 0 && result.size < maxEntries && remaining > 0) {
        val entry = output[index]
        // Tail clipping must not begin inside a UTF-16 surrogate pair.
        val limit = minOf(remaining, maxEntryCharacters, entry.text.length)
        var start = entry.text.length - limit
        if (start > 0 && start < entry.text.length &&
            Character.isLowSurrogate(entry.text[start]) &&
            Character.isHighSurrogate(entry.text[start - 1])
        ) start++
        val suffix = entry.text.substring(start)
        omittedCharacters += start.toLong()
        result.add(if (start == 0) entry else entry.copy(text = suffix))
        remaining -= suffix.length
        index--
    }
    result.reverse()
    return WorkspaceOutputWindow(result, index + 1, omittedCharacters)
}
