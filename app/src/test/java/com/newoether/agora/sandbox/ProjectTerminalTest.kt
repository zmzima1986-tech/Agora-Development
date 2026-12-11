package com.newoether.agora.sandbox

import com.newoether.agora.developer.DEVELOPER_PREFIX
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectTerminalTest {
    @get:Rule val temporary = TemporaryFolder()
    private val project = DEVELOPER_PREFIX + UUID.randomUUID()
    private val other = DEVELOPER_PREFIX + UUID.randomUUID()
    private fun parse(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun JsonObject.value(key: String) = getValue(key).jsonPrimitive.content

    @Test fun queuedJobIsScopedAndCanBeStoppedWithoutAcquiringRootfsLock(): Unit = runBlocking {
        withTimeout(5_000) {
            val mutex = Mutex(locked = true)
            val store = SandboxJobStore(temporary.newFolder(), mutex,
                { _, _ -> error("Not a generic job") },
                projectRunner = { _, _, _ -> error("Queued job must never execute") })
            try {
                val job = parse(store.start("echo fixture", "", 60_000, "", project, false))
                val id = job.value("job_id")
                assertEquals("queued", job.value("state"))
                assertEquals("user", job.value("owner"))
                assertEquals(1, parse(store.list(0, 10, project))["jobs"]!!.jsonArray.size)
                assertTrue(parse(store.list(0, 10, other))["jobs"]!!.jsonArray.isEmpty())
                assertTrue(parse(store.list(0, 10, project, true))["jobs"]!!.jsonArray.isEmpty())
                assertTrue(runCatching { store.get(id, other) }.isFailure)
                assertTrue(runCatching { store.get(id) }.isFailure)
                assertTrue(runCatching { store.get(id, project, true) }.isFailure)
                assertTrue(runCatching { store.readProjectOutput(other, id, 0, 32) }.isFailure)
                assertTrue(runCatching { store.stop(id, project, true) }.isFailure)
                assertEquals("cancelled", parse(store.stop(id, project)).value("state"))
            } finally { mutex.unlock() }
        }
    }

    @Test fun agentJobPublishesActualOutputAndExitCodeAndRetainsHistory(): Unit = runBlocking {
        org.junit.Assume.assumeTrue(!System.getProperty("os.name").startsWith("Windows"))
        withTimeout(15_000) {
            val directory = temporary.newFolder()
            val runner: ProjectJobRunner = { run, started, output ->
                SandboxProcessRunner.execute(ProcessBuilder("sh", "-c", run.command), run.timeoutMs, started, output)
            }
            val store = SandboxJobStore(directory, Mutex(), { _, _ -> error("Wrong execution path") }, projectRunner = runner)
            val id = parse(store.start("printf 'first'; printf 'second' >&2; exit 7", "", 5_000, "", project, true)).value("job_id")
            try {
                while (parse(store.get(id, project, true)).value("state") in setOf("queued", "running", "stopping")) delay(20)
                val result = parse(store.get(id, project, true))
                assertEquals("failed", result.value("state"))
                assertEquals("7", result.value("exit_code"))
                assertEquals("agent", result.value("owner"))
                val page = parse(store.readProjectOutput(project, id, 0, 32, true))
                assertEquals("stdout+stderr", page.value("stream"))
                assertEquals("firstsecond", page.value("text"))
                assertEquals("11", page.value("next_offset"))
                val reopened = SandboxJobStore(directory, Mutex(), { _, _ -> error("Must not replay") })
                assertEquals("firstsecond", parse(reopened.readProjectOutput(project, id, 0, 32)).value("text"))
            } finally { store.stop(id, project) }
        }
    }

    @Test fun interruptedProjectIsRecoveredWithoutReexecution(): Unit = runBlocking {
        val dir = temporary.newFolder()
        val id = UUID.randomUUID().toString()
        val output = "partial journal"
        File(dir, "$id.output").writeText(output)
        File(dir, "$id.json").writeText(buildJsonObject {
            put("jobId", id); put("command", "must not run"); put("description", "")
            put("workdir", "/home/agora"); put("timeoutMs", 1000); put("createdAt", 1L)
            put("state", "running"); put("outputBytes", output.toByteArray().size)
            put("project", project); put("agent", true)
        }.toString())
        val store = SandboxJobStore(dir, Mutex(), { _, _ -> error("Recovery must not execute") },
            projectRunner = { _, _, _ -> error("Recovery must not replay") })
        assertEquals("interrupted", parse(store.get(id, project, true)).value("state"))
        assertEquals(output, parse(store.readProjectOutput(project, id, 0, 32, true)).value("text"))
    }

    @Test fun pagesRespectUtf8BoundariesAndEvictedOffsets() {
        val bytes = "a🙂汉z".toByteArray()
        fun page(total: Long, offset: Long, limit: Int) = parse(projectOutputPage(total, bytes.size, offset, limit) { start, count ->
            bytes.copyOfRange(start, start + count)
        })
        val first = page(bytes.size.toLong(), 0, 4)
        assertEquals("a", first.value("text"))
        assertEquals("1", first.value("next_offset"))
        val second = page(bytes.size.toLong(), 1, 4)
        assertEquals("🙂", second.value("text"))
        assertEquals("5", second.value("next_offset"))
        val inside = page(bytes.size.toLong(), 2, 4)
        assertEquals("汉z", inside.value("text"))
        assertEquals("3", inside.value("dropped_bytes"))
        val evicted = page(bytes.size.toLong() + 100, 0, 4)
        assertEquals("100", evicted.value("dropped_bytes"))
        assertEquals("101", evicted.value("next_offset"))
        assertTrue(runCatching { page(bytes.size.toLong(), 100, 4) }.isFailure)
    }

    @Test fun credentialsAreRejectedAndRedactedAcrossChunks() {
        assertTrue(runCatching { validateTerminalRequest("echo ghp_fixture", 1000) }.isFailure)
        assertTrue(runCatching { validateTerminalRequest("echo ok", 86_400_001) }.isFailure)
        validateTerminalRequest("echo ok", 86_400_000)
        val filter = TerminalSecretFilter()
        val visible = filter.accept("prefix gh") + filter.accept("p_fixture") +
            filter.accept(" done -----BE") + filter.accept("GIN PRIVATE KEY-----\nfixture") + filter.finish()
        assertEquals("prefix [redacted] done [redacted]", visible)
    }
}
