package com.newoether.agora.sandbox

internal data class ProjectJobRun(val project: String, val id: String, val command: String,
    val timeoutMs: Int, val pty: Boolean)
internal typealias ProjectJobRunner = suspend (ProjectJobRun, (SandboxProcessIdentity?) -> Unit, (String) -> Unit) -> SandboxManager.SandboxResult
