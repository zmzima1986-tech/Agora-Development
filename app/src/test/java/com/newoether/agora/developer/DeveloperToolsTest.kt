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
