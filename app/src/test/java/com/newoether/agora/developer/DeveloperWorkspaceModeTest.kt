package com.newoether.agora.developer

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeveloperWorkspaceModeTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun modePersistsWithoutDeletingProjectData() {
        val root = folder.newFolder()
        val project = File(root, "developer-projects").apply { mkdir() }
        val source = File(project, "fixture.txt").apply { writeText("keep") }
        assertTrue(DeveloperWorkspaceMode.isEnabled(root))
        DeveloperWorkspaceMode.setEnabled(root, false)
        assertFalse(DeveloperWorkspaceMode.isEnabled(root))
        assertEquals("keep", source.readText())
        DeveloperWorkspaceMode.setEnabled(root, true)
        assertTrue(DeveloperWorkspaceMode.isEnabled(root))
        assertEquals("keep", source.readText())
    }

    @Test fun disconnectRevokesAllProjectGrants() {
        val base = folder.newFolder()
        val first = DEVELOPER_PREFIX + java.util.UUID.randomUUID()
        val second = DEVELOPER_PREFIX + java.util.UUID.randomUUID()
        projectPermissions.set(base, first, ProjectPermissionMode.TRUSTED)
        projectPermissions.set(base, second, ProjectPermissionMode.AUTONOMOUS)
        DeveloperWorkspaceMode.setEnabled(base, false)
        DeveloperWorkspaceMode.setEnabled(base, true)
        assertNull(projectPermissions.current(base, first))
        assertNull(projectPermissions.current(base, second))
    }

    @Test fun corruptStoredPreferenceFailsClosed() {
        val root = folder.newFolder()
        File(root, "developer-workspace-mode").writeText("invalid")
        assertFalse(DeveloperWorkspaceMode.isEnabled(root))
    }
}
