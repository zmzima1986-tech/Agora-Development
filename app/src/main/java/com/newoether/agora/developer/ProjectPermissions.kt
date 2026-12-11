// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.developer

import java.io.File

internal enum class ProjectPermissionMode { MANUAL, TRUSTED, AUTONOMOUS }
internal enum class ProjectPermissionAction { WRITE, LOCAL_GIT, SHELL, CLONE, PULL, PUSH, BUILD, APK }

internal data class ProjectBindingIdentity(val repository: String, val repositoryId: Long, val revision: String)
internal data class ProjectRemoteScope(val binding: ProjectBindingIdentity, val branch: String)
internal class ProjectPermissionLease(
    val mode: ProjectPermissionMode,
    val remote: ProjectRemoteScope?,
    internal val issuedAt: Long,
)

/** Only explicit project UI actions can grant trust. No grant is persisted or provided to the model. */
internal class ProjectPermissionStore(private val now: () -> Long = System::nanoTime) {
    private val leases = mutableMapOf<Pair<String, String>, ProjectPermissionLease>()
    private fun key(base: File, project: String): Pair<String, String> {
        require(isDeveloperProject(project))
        return base.absolutePath to project
    }
    @Synchronized fun set(base: File, project: String, mode: ProjectPermissionMode, remote: ProjectRemoteScope? = null) {
        val key = key(base, project)
        if (mode == ProjectPermissionMode.MANUAL) leases.remove(key)
        else {
            remote?.let { validateGitHubBranch(it.branch) }
            leases[key] = ProjectPermissionLease(mode, remote, now())
        }
    }
    @Synchronized fun revoke(base: File, project: String) { leases.remove(key(base, project)) }
    @Synchronized fun revokeAll(base: File) { leases.keys.removeAll { it.first == base.absolutePath } }
    @Synchronized fun current(base: File, project: String): ProjectPermissionLease? {
        val key = key(base, project)
        val lease = leases[key] ?: return null
        if (now() - lease.issuedAt !in 0L until 3_600_000_000_000L) {
            leases.remove(key)
            return null
        }
        return lease
    }
    fun local(base: File, project: String, action: ProjectPermissionAction): ProjectPermissionLease? =
        current(base, project)?.takeIf {
            when (action) {
                ProjectPermissionAction.WRITE, ProjectPermissionAction.LOCAL_GIT -> true
                ProjectPermissionAction.SHELL -> it.mode == ProjectPermissionMode.AUTONOMOUS
                else -> false
            }
        }
    fun remote(base: File, project: String, action: ProjectPermissionAction,
        binding: ProjectBindingIdentity, branch: String, defaultBranch: String): ProjectPermissionLease? {
        if (branch == defaultBranch || binding.repository.equals("zmzima1986-tech/Agora-Backup", true)) return null
        return current(base, project)?.takeIf {
            it.remote == ProjectRemoteScope(binding, branch) && when (action) {
                ProjectPermissionAction.CLONE, ProjectPermissionAction.PULL -> true
                ProjectPermissionAction.PUSH, ProjectPermissionAction.BUILD, ProjectPermissionAction.APK ->
                    it.mode == ProjectPermissionMode.AUTONOMOUS
                else -> false
            }
        }
    }
}

internal val projectPermissions = ProjectPermissionStore()
