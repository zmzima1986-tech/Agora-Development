package com.newoether.agora.developer

import com.newoether.agora.model.RunEffectIdentity
import com.newoether.agora.viewmodel.AuthorizedToolCall
import com.newoether.agora.viewmodel.GenerationContext
import com.newoether.agora.viewmodel.GenerationToolExecutor
import com.newoether.agora.viewmodel.ShellConfirmationController
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

class DeveloperToolsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun onlyProjectRunsCanWriteAfterApproval() = kotlinx.coroutines.runBlocking {
        val id = DEVELOPER_PREFIX + UUID.randomUUID()
        var allowed = false
        val provider = DeveloperTools(folder.root) { requested, path, text ->
            assertEquals(id, requested)
            assertEquals("a", path)
            assertEquals("hi", text)
            allowed
        }
        val executor = GenerationToolExecutor.forTest(listOf(provider))
        val ctx = GenerationContext(conversationId = id)
        assertTrue(executor.definitions(GenerationContext()).isEmpty())
        val names = executor.minimalDefinitions(ctx).map { it.function.name }.toSet()
        assertTrue("project_write" in names)
        val call = AuthorizedToolCall(RunEffectIdentity(id, 1, "r", 0, "effect"), "1", "project_write",
            """{"path":"a","text":"hi","expected":"new"}""", ctx, names)
        assertTrue(executor.execute(call) {}.result.isError)
        assertTrue(DeveloperWorkspace(folder.root, id).list("").isEmpty())
        allowed = true
        assertTrue(executor.execute(call.copy(authorizedToolNames = emptySet())) {}.result.isError)
        assertFalse(executor.execute(call) {}.result.isError)
        assertEquals("hi", DeveloperWorkspace(folder.root, id).read("a").text)
        assertTrue(executor.execute(call) {}.result.isError)
    }

    @Test fun approvedProjectShellUsesProjectRunnerAndDeniedShellDoesNotRun() = kotlinx.coroutines.runBlocking {
        val id = DEVELOPER_PREFIX + UUID.randomUUID()
        val command = "printf '%s' hello; git status"
        val sandbox = io.mockk.mockk<com.newoether.agora.sandbox.SandboxManager>()
        var allowed = false
        var approvals = 0
        val provider = DeveloperTools(folder.root, sandbox, approveCommand = { project, summary ->
            assertEquals(id, project)
            assertTrue(summary.contains(command))
            approvals++
            allowed
        }) { _, _, _ -> false }
        io.mockk.coEvery { sandbox.executeProjectShell(id, command, 20_000, any()) } returns
            com.newoether.agora.sandbox.SandboxManager.SandboxResult("actual output", "", 0)
        val executor = GenerationToolExecutor.forTest(listOf(provider))
        val ctx = GenerationContext(conversationId = id)
        val names = executor.minimalDefinitions(ctx).map { it.function.name }.toSet()
        assertTrue("project_shell" in names)
        assertFalse(provider.definitions(GenerationContext()).any { it.function.name == "project_shell" })
        fun call(sequence: Int) = AuthorizedToolCall(RunEffectIdentity(id, 1, "r", sequence, "effect-$sequence"),
            sequence.toString(), "project_shell",
            """{"command":"printf '%s' hello; git status","timeout_ms":20000}""", ctx, names)
        assertTrue(executor.execute(call(0)) {}.result.isError)
        io.mockk.coVerify(exactly = 0) { sandbox.executeProjectShell(any(), any(), any(), any()) }
        allowed = true
        assertFalse(executor.execute(call(1)) {}.result.isError)
        io.mockk.coVerify(exactly = 1) { sandbox.executeProjectShell(id, command, 20_000, any()) }
        assertEquals(2, approvals)
    }

    @Test fun scopedTrustStillRequiresAuthorizedCallsAndRevisionChecks() = kotlinx.coroutines.runBlocking {
        val id = DEVELOPER_PREFIX + UUID.randomUUID()
        val base = folder.root
        var approvals = 0
        val provider = DeveloperTools(base) { _, _, _ -> approvals++; false }
        val executor = GenerationToolExecutor.forTest(listOf(provider))
        val ctx = GenerationContext(conversationId = id)
        val names = executor.minimalDefinitions(ctx).map { it.function.name }.toSet()
        val call = AuthorizedToolCall(RunEffectIdentity(id, 1, "r", 0, "effect"), "1", "project_write",
            """{"path":"a","text":"hi","expected":"new"}""", ctx, names)
        projectPermissions.set(base, id, ProjectPermissionMode.TRUSTED)
        try {
            assertTrue(executor.execute(call.copy(authorizedToolNames = emptySet())) {}.result.isError)
            assertFalse(executor.execute(call) {}.result.isError)
            assertEquals("hi", DeveloperWorkspace(base, id).read("a").text)
            assertTrue(executor.execute(call) {}.result.isError)
            assertEquals(0, approvals)
            projectPermissions.revoke(base, id)
            assertTrue(executor.execute(call) {}.result.isError)
            assertEquals(0, approvals) // Stale revision rejected before any approval.
            val newFile = AuthorizedToolCall(RunEffectIdentity(id, 1, "r", 1, "effect-1"),
                "2", "project_write", """{"path":"b","text":"hi","expected":"new"}""", ctx, names)
            assertTrue(executor.execute(newFile) {}.result.isError)
            assertEquals(1, approvals)
        } finally { projectPermissions.revoke(base, id) }
    }

    @Test fun autonomousShellRequiresExplicitProjectGrant() = kotlinx.coroutines.runBlocking {
        val id = DEVELOPER_PREFIX + UUID.randomUUID()
        val base = folder.root
        val sandbox = io.mockk.mockk<com.newoether.agora.sandbox.SandboxManager>()
        io.mockk.coEvery { sandbox.executeProjectShell(id, "pwd", 20_000, any()) } returns
            com.newoether.agora.sandbox.SandboxManager.SandboxResult("project", "", 0)
        var approvals = 0
        val provider = DeveloperTools(base, sandbox, approveCommand = { _, _ -> approvals++; false }) { _, _, _ -> false }
        val executor = GenerationToolExecutor.forTest(listOf(provider))
        val ctx = GenerationContext(conversationId = id)
        val names = executor.minimalDefinitions(ctx).map { it.function.name }.toSet()
        val call = AuthorizedToolCall(RunEffectIdentity(id, 1, "r", 0, "effect"), "1", "project_shell",
            """{"command":"pwd","timeout_ms":20000}""", ctx, names)
        try {
            projectPermissions.set(base, id, ProjectPermissionMode.TRUSTED)
            assertTrue(executor.execute(call) {}.result.isError)
            projectPermissions.set(base, id, ProjectPermissionMode.AUTONOMOUS)
            assertFalse(executor.execute(call) {}.result.isError)
            io.mockk.coVerify(exactly = 1) { sandbox.executeProjectShell(id, "pwd", 20_000, any()) }
            assertEquals(1, approvals)
            DeveloperWorkspaceMode.setEnabled(base, false)
            assertNull(projectPermissions.current(base, id))
            assertTrue(executor.execute(call) {}.result.isError)
        } finally { projectPermissions.revoke(base, id) }
    }

    @Test fun projectShellRejectsInvalidInputAndDeadline() {
        validateProjectShell("git status; pwd", 30_000)
        for (command in listOf("", " ", "a\u0000b", "x".repeat(65_537))) {
            assertTrue(runCatching { validateProjectShell(command, 30_000) }.isFailure)
        }
        for (timeout in listOf(0, 999, 120_001)) {
            assertTrue(runCatching { validateProjectShell("pwd", timeout) }.isFailure)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun globalShellTrustCannotApproveAProjectWrite() = runTest {
        val controller = ShellConfirmationController(MutableStateFlow(false)) {}
        repeat(2) {
            val waiting = async { controller.confirmProjectWrite("project", "a", "data") }
            runCurrent()
            val prompt = requireNotNull(controller.pendingShellCommand.value)
            assertTrue(prompt.singleUse)
            controller.resolve(prompt.id, allow = true, alwaysAllowServer = true)
            assertTrue(waiting.await())
        }
    }
}
