package com.newoether.agora.developer

import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ProjectPermissionStoreTest {
    private val base = File("fixture")
    private val project = DEVELOPER_PREFIX + UUID.randomUUID()
    private val other = DEVELOPER_PREFIX + UUID.randomUUID()
    private val binding = ProjectBindingIdentity("owner/repo", 1, "binding-a")
    private val branch = "work/test"

    @Test fun grantIsProjectScopedAndExpires() {
        var time = 0L
        val store = ProjectPermissionStore { time }
        assertNull(store.local(base, project, ProjectPermissionAction.WRITE))
        store.set(base, project, ProjectPermissionMode.TRUSTED, ProjectRemoteScope(binding, branch))
        assertNotNull(store.local(base, project, ProjectPermissionAction.WRITE))
        assertNotNull(store.local(base, project, ProjectPermissionAction.LOCAL_GIT))
        assertNull(store.local(base, project, ProjectPermissionAction.SHELL))
        assertNull(store.local(base, other, ProjectPermissionAction.WRITE))
        assertNotNull(store.remote(base, project, ProjectPermissionAction.PULL, binding, branch, "main"))
        assertNull(store.remote(base, project, ProjectPermissionAction.PUSH, binding, branch, "main"))
        time = 3_600_000_000_000L
        assertNull(store.current(base, project))
    }

    @Test fun autonomousGrantDoesNotAuthorizeAnotherRepositoryBranchOrBinding() {
        val store = ProjectPermissionStore { 0L }
        store.set(base, project, ProjectPermissionMode.AUTONOMOUS, ProjectRemoteScope(binding, branch))
        assertNotNull(store.local(base, project, ProjectPermissionAction.SHELL))
        assertNotNull(store.remote(base, project, ProjectPermissionAction.BUILD, binding, branch, "main"))
        assertNull(store.remote(base, project, ProjectPermissionAction.PUSH, binding, "work/other", "main"))
        assertNull(store.remote(base, project, ProjectPermissionAction.PUSH, binding.copy(revision = "binding-b"), branch, "main"))
        assertNull(store.remote(base, project, ProjectPermissionAction.PUSH, binding, branch, branch))
        store.revoke(base, project)
        assertNull(store.current(base, project))
    }
}
