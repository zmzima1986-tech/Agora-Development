package com.newoether.agora.viewmodel

import android.util.AtomicFile
import com.newoether.agora.developer.isDeveloperProject
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** References to Room history only. Provider configuration, tool arguments and results stay out of this file. */
@Serializable
internal data class DeveloperTaskPoint(
    val task: String,
    val run: String,
    val model: String,
    val anchor: String,
    val visible: String = anchor,
    val reservation: String? = null,
    val phase: String = "active",
    val inFlight: Boolean = false,
    val stagedResult: String? = null,
    val rounds: Int = 0,
    val budgetStart: Int = 0,
    val effects: List<String> = emptyList(),
    val pendingKeys: List<String> = emptyList(),
    val recent: List<String> = emptyList(),
    val reason: String = "",
    val dispatchJournalVersion: Int = 0,
)

internal class DeveloperTaskJournal(base: File, project: String) {
    init { require(isDeveloperProject(project)) }
    private val file = AtomicFile(File(base, "developer-autonomy/$project.json"))
    private val history = File(base, "developer-autonomy/$project")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun read(source: AtomicFile = file): DeveloperTaskPoint? {
        val stream = try { source.openRead() } catch (e: java.io.FileNotFoundException) {
            if (source.baseFile.exists()) throw e
            return null
        }
        return stream.use { json.decodeFromString<DeveloperTaskPoint>(it.readBytes().decodeToString()) }
    }
    private fun write(point: DeveloperTaskPoint, target: AtomicFile = file) {
        val out = target.startWrite()
        try {
            out.write(json.encodeToString(point).toByteArray())
            out.fd.sync()
            target.finishWrite(out)
        } catch (e: Throwable) { target.failWrite(out); throw e }
        check(read(target) == point) { "Не удалось сохранить контрольную точку" }
    }
    suspend fun snapshot() = withContext(Dispatchers.IO) { synchronized(lock) { read() } }
    private fun archived(task: String): AtomicFile {
        require(task.matches(Regex("[A-Za-z0-9_-]{1,160}"))) { "Неверный ID задачи" }
        return AtomicFile(File(history, "$task.json"))
    }
    suspend fun select(task: String): DeveloperTaskPoint = change { current ->
        if (current?.task == task) current else {
            check(current == null || current.phase !in setOf("active", "compacting", "resuming")) {
                "Сначала поставьте текущую задачу на паузу"
            }
            val saved = read(archived(task))
            check(saved != null && saved.task == task) { "Задача не найдена в этом проекте" }
            saved
        }
    }
    suspend fun list(): List<String> = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val current = read()
            val ids = history.listFiles().orEmpty().filter { it.extension == "json" }
                .sortedByDescending { it.lastModified() }.map { it.nameWithoutExtension }
            (listOfNotNull(current?.task) + ids).distinct()
        }
    }
    suspend fun change(update: (DeveloperTaskPoint?) -> DeveloperTaskPoint) =
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val previous = read()
                val next = update(previous)
                if (previous != null && previous.task != next.task) write(previous, archived(previous.task))
                if (next != previous) write(next)
                next
            }
        }

    companion object { private val lock = Any() }
}

internal class DeveloperTaskRun(private val journal: DeveloperTaskJournal, private val run: String,
    private val kind: String, private val model: String) {
    suspend fun begin(parent: String?, placeholder: String) = journal.change { old ->
        if (kind.startsWith("developer_resume:")) {
            check(old != null && kind.substringAfter(':') == old.run && parent == old.visible && old.reservation == placeholder &&
                !old.inFlight && old.phase == "resuming") { "Контрольная точка задачи изменилась" }
            old.copy(run = run, visible = placeholder, reservation = null, phase = "active", reason = "")
        } else DeveloperTaskPoint(run, run, model, parent ?: placeholder, visible = placeholder)
    }

    private suspend fun owned(edit: (DeveloperTaskPoint) -> DeveloperTaskPoint) = journal.change {
        check(it != null && it.run == run) { "Задача уже сменила владельца" }
        edit(it)
    }
    suspend fun beforeBatch(calls: List<com.newoether.agora.api.StreamEvent.ToolCallRequest>) {
        val point = owned { it.admitBatch(calls) }
        check(point.inFlight) { point.reason }
    }
    suspend fun refusalBeforeCall(call: com.newoether.agora.api.StreamEvent.ToolCallRequest): String? {
        val point = owned { it.recordDispatch(call) }
        return if (point.phase == "active") null else "Вызов пропущен: ${point.reason}"
    }
    suspend fun staging(id: String, calls: List<com.newoether.agora.model.ToolCallData>) =
        owned { it.stageRound(id, calls) }
    suspend fun committed(id: String) = owned { it.commitRound(id) }
    suspend fun requireActive() {
        val point = journal.snapshot()
        check(point?.run == run && point.phase == "active") { point?.reason.orEmpty().ifEmpty { "Задача приостановлена" } }
    }
    suspend fun finish(status: com.newoether.agora.model.MessageStatus, compact: Boolean) = owned {
        when {
            it.phase != "active" -> it
            it.inFlight -> it.copy(phase = "review", reason = "Проверьте результат незавершённой операции")
            status == com.newoether.agora.model.MessageStatus.SUCCESS -> it.copy(phase = if (compact) "compacting" else "done")
            status == com.newoether.agora.model.MessageStatus.STOPPED -> it.copy(phase = "stopped")
            else -> it.copy(phase = "paused", reason = "Генерация остановилась с ошибкой")
        }
    }
}
