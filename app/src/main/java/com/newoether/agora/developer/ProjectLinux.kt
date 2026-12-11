package com.newoether.agora.developer

import com.newoether.agora.sandbox.SandboxManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File

private val revisionMutation = Regex("git at ([0-9a-f]{40}) (add -A|commit -m .+)")
internal const val PROJECT_GIT = "GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 git --no-pager -c core.hooksPath=/dev/null -c core.fsmonitor=false"

/** Only fixed invocations enter the guest shell. User-supplied commit messages are one quoted argument. */
internal fun projectLinuxCommand(input: String): String? {
    val git = PROJECT_GIT
    revisionMutation.matchEntire(input)?.let { match ->
        val validated = requireNotNull(projectLinuxCommand("git " + match.groupValues[2]))
        return "head=\"\$($git rev-parse --verify HEAD)\" && test \"\$head\" = '${match.groupValues[1]}' && $validated"
    }
    return when (input) {
        "git init" -> "$git init -b developer"
        "git status" -> "$git status --short --branch"
        "git diff" -> "$git diff --no-ext-diff --no-textconv"
        "git diff --cached" -> "$git diff --cached --no-ext-diff --no-textconv"
        "git log" -> "$git log -10 --oneline"
        "git rev-parse HEAD" -> "$git rev-parse --verify HEAD^{commit}"
        "git branch --show-current" -> "$git branch --show-current"
        "git branch" -> "$git branch --list"
        "git add -A" -> "$git add -A"
        "git --version", "bash --version", "python3 --version" -> input
        else -> {
            if (!input.startsWith("git commit -m ")) return null
            val message = input.removePrefix("git commit -m ")
            require(message.isNotBlank() && message.length <= 240 && message.none { it.isISOControl() })
            val quoted = "'" + message.replace("'", "'\\''") + "'"
            "$git -c user.name='Agora Developer' -c user.email=developer@localhost commit -m $quoted"
        }
    }
}

internal fun projectGitMutation(command: String) =
    revisionMutation.matches(command) || command == "git init" || command == "git add -A" || command.startsWith("git commit -m ")

internal suspend fun runProjectCommand(
    base: File, id: String, input: String, sandbox: SandboxManager?, onOutput: ((String) -> Unit)? = null,
): SandboxManager.SandboxResult {
    val workspace = DeveloperWorkspace(base, id)
    if (projectLinuxCommand(input) == null) {
        val output = runInterruptible(Dispatchers.IO) { workspace.command(input) }
        return SandboxManager.SandboxResult(output, "", 0)
    }
    val manager = requireNotNull(sandbox) { "Linux requires the F-Droid build and an installed sandbox." }
    return manager.executeProjectCommand(id, input, onOutput)
}

/** Explicitly approved project shell commands; never interpolate into a second shell command. */
internal fun validateProjectShell(command: String, timeoutMs: Int) {
    require(command.isNotBlank() && command.toByteArray(Charsets.UTF_8).size <= 64 * 1024 &&
        command.none { it == '\u0000' }) { "Invalid project shell command" }
    com.newoether.agora.sandbox.requireCredentialFreeCommand(command)
    require(timeoutMs in 1_000..120_000) { "Project shell timeout must be 1000..120000 ms" }
}
