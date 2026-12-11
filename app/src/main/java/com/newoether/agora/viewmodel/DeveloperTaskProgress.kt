package com.newoether.agora.viewmodel

import com.newoether.agora.api.StreamEvent
import com.newoether.agora.model.ToolCallData
import java.security.MessageDigest
import kotlinx.serialization.json.*

private fun stableJson(value: JsonElement): JsonElement = when (value) {
    is JsonObject -> JsonObject(value.toSortedMap().mapValues { stableJson(it.value) })
    is JsonArray -> JsonArray(value.map(::stableJson))
    else -> value
}

private fun digest(vararg parts: String): String {
    val hash = MessageDigest.getInstance("SHA-256")
    for (part in parts) {
        val bytes = part.toByteArray()
        hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
        hash.update(bytes)
    }
    return android.util.Base64.encodeToString(hash.digest(), android.util.Base64.NO_WRAP)
}

private data class Operation(val key: String, val readOnly: Boolean)
private fun operation(name: String, args: String): Operation {
    val parsed = runCatching { Json.parseToJsonElement(args) }.getOrNull()
    val key = digest(name, parsed?.let(::stableJson)?.toString() ?: args)
    val action = ((parsed as? JsonObject)?.get("action") as? JsonPrimitive)?.content
    val readOnly = when (name) {
        "todo_read", "project_read", "project_search", "project_list" -> true
        "project_command" -> {
            val command = ((parsed as? JsonObject)?.get("command") as? JsonPrimitive)?.content.orEmpty()
            command in setOf("pwd", "ls", "git status", "git diff", "git diff --cached", "git log", "git branch",
                "git rev-parse HEAD", "git branch --show-current", "git --version", "bash --version", "python3 --version") ||
                listOf("ls ", "wc ", "sha256sum ").any(command::startsWith)
        }
        "project_package" -> action == "inspect"
        "project_android" -> action in setOf("environment", "inspect_apk")
        "project_terminal" -> action in setOf("list", "status", "output", "wait", "tail")
        "project_github" -> action in setOf("account", "repositories", "repository", "branches", "branch_tip",
            "remote_read", "workflows", "runs", "jobs", "logs", "artifacts", "builds", "run", "wait_run")
        else -> false
    }
    return Operation(key, readOnly)
}

internal fun DeveloperTaskPoint.admitBatch(calls: List<StreamEvent.ToolCallRequest>): DeveloperTaskPoint {
    val keys = calls.map { operation(it.name, it.arguments) }.filterNot { it.readOnly }.map { it.key }
    val reason = when {
        phase != "active" || inFlight -> error("Задача не принимает вызовы")
        keys.any { it in effects } || keys.size != keys.distinct().size -> "Повтор операции с теми же аргументами"
        effects.size + keys.size > 2048 -> "Достигнут предел журнала операций задачи"
        else -> return copy(inFlight = true, pendingKeys = emptyList(), dispatchJournalVersion = 1)
    }
    return copy(phase = "paused", reason = reason)
}

/** Only timed observations of the requested active job may repeat without a no-progress strike. */
private fun awaitingActiveJob(call: ToolCallData): Boolean {
    if (call.toolName !in setOf("project_terminal", "project_github")) return false
    val args = runCatching { Json.parseToJsonElement(call.arguments).jsonObject }.getOrNull() ?: return false
    val row = runCatching { Json.parseToJsonElement(call.result).jsonObject }.getOrNull() ?: return false
    fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    return when (args.field("action")) {
        "wait" -> call.toolName == "project_terminal" && !args.field("job").isNullOrEmpty() &&
            args.field("job") == row.field("job_id") && row.field("state") in setOf("queued", "running", "stopping", "settling")
        "wait_run" -> call.toolName == "project_github" && !args.field("run_id").isNullOrEmpty() &&
            args.field("run_id") == row.field("id") && args.field("sha") == row.field("head_sha") &&
            args.field("branch") == row.field("head_branch") && args.field("workflow_id") == row.field("workflow_id") &&
            row.field("status") in setOf("queued", "in_progress", "pending", "requested")
        else -> false
    }
}

internal fun DeveloperTaskPoint.stageRound(id: String, calls: List<ToolCallData>): DeveloperTaskPoint {
    check(inFlight)
    val observations = calls.map { digest(operation(it.toolName, it.arguments).key, it.result) }
    val outcome = if (calls.size == 1 && awaitingActiveJob(calls.single())) "waiting:$rounds"
        else digest(*observations.sorted().toTypedArray())
    return copy(stagedResult = id, recent = (recent + outcome).takeLast(16))
}

internal fun DeveloperTaskPoint.commitRound(id: String): DeveloperTaskPoint {
    check(stagedResult == id && inFlight)
    val next = rounds + 1
    val why = when {
        recent.count { it == recent.lastOrNull() } >= 3 -> "Три одинаковых раунда без изменения результата"
        next - budgetStart >= 256 -> "Выполнено 256 раундов; требуется решение владельца"
        else -> ""
    }
    return copy(anchor = id, rounds = next, inFlight = false, stagedResult = null,
        effects = effects + pendingKeys, pendingKeys = emptyList(),
        phase = if (phase == "active" && why.isNotEmpty()) "paused" else phase,
        reason = why.ifEmpty { reason })
}

internal fun DeveloperTaskPoint.recordDispatch(call: StreamEvent.ToolCallRequest): DeveloperTaskPoint {
    if (phase != "active") return this
    check(inFlight)
    val op = operation(call.name, call.arguments)
    if (op.readOnly) return this
    check(op.key !in pendingKeys && op.key !in effects) { "Операция уже была принята" }
    return copy(pendingKeys = pendingKeys + op.key)
}
