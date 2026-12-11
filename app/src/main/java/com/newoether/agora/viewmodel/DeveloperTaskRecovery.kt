package com.newoether.agora.viewmodel

import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.developer.isDeveloperProject
import com.newoether.agora.model.RunEndReason
import com.newoether.agora.util.Constants
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock

/** Re-admit through the standard Run launcher after ordinary conversation recovery releases its lock. */
internal class DeveloperTaskRecovery(
    private val base: File,
    private val conversations: ConversationRepository,
    private val registry: ConversationStateRegistry,
    private val requests: GenerationRequestBuilder,
    private val launcher: StandardGenerationContinuationLauncher,
    private val report: (String) -> Unit,
) {
    private suspend fun visibleTip(project: String) = conversations.getProviderContextTopologySnapshot(project)
        ?.let(::selectedVisibleContextMessageIds)?.lastOrNull()

    suspend fun compactContinuation(request: AutomaticCompactContinuationRequest, parent: String): StandardGenerationContinuationRequest? {
        val gen = request.generationRequest
        val ordinary = StandardGenerationContinuationRequest(gen.conversationId, parent, gen.snapshot,
            touchConversationOnAdmission = false)
        if (!request.developerTask) return ordinary
        val journal = DeveloperTaskJournal(base, gen.conversationId)
        val current = journal.snapshot() ?: return null
        if (current.phase != "compacting" || current.run != gen.runId) return null
        val compact = conversations.getMessage(parent) ?: return null
        if (compact.parentId != current.visible || compact.conversationId != gen.conversationId ||
            compact.status != com.newoether.agora.model.MessageStatus.SUCCESS) return null
        val nextId = UUID.randomUUID().toString()
        val claimed = journal.change {
            check(it == current) { "Задача изменилась во время сжатия контекста" }
            current.copy(visible = parent, anchor = parent, phase = "resuming", reservation = nextId)
        }
        return ordinary.copy(requestKind = "developer_resume:${current.run}", modelMessageId = nextId,
            admissionGuard = { journal.snapshot() == claimed && visibleTip(gen.conversationId) == parent })
    }

    suspend fun control(project: String, action: String, stop: (String) -> Unit): SendAcceptance.Control? {
        val journal = DeveloperTaskJournal(base, project)
        try {
            val point = if (action.startsWith("продолжить ")) {
                check(registry.get(project)?.generating?.value != true && conversations.getLiveRun(project) == null)
                journal.select(action.substringAfter(' ').trim())
            } else journal.snapshot() ?: error("В проекте ещё нет задачи ИИ")
            when (action.substringBefore(' ')) {
                "список" -> report(journal.list().joinToString("\n"))
                "статус" -> report("${point.task} · ${point.phase} · раундов: ${point.rounds}. ${point.reason}")
                "пауза", "стоп" -> {
                    check(point.phase !in setOf("done", "stopped")) { "Задача уже завершена" }
                    val stopping = action == "стоп"
                    val changed = journal.change { latest ->
                        check(latest != null && latest.task == point.task && latest.phase !in setOf("done", "stopped"))
                        latest.copy(phase = if (stopping) "stopped" else "paused",
                            reason = if (stopping) "Остановлена владельцем" else "Пауза по запросу владельца",
                            reservation = null)
                    }
                    if (stopping && registry.get(project)?.controlsRun(changed.run) == true) stop(project)
                    report(if (stopping) "Задача остановлена" else "Пауза сохранена. Начатый вызов может завершиться.")
                }
                "сверено" -> {
                    require(action == "сверено ${point.task}") { "После ручной проверки укажите: /задача сверено ${point.task}" }
                    check(point.phase == "review" && point.inFlight && point.dispatchJournalVersion == 1) {
                        "Нет незавершённой операции с журналом допуска"
                    }
                    check(!registry.getOrCreate(project).generating.value && conversations.getLiveRun(project) == null)
                    check(visibleTip(project) == point.visible) { "Откройте ветку этой задачи" }
                    val priorRun = conversations.getRun(point.run)
                    check(priorRun != null && priorRun.conversationId == project && priorRun.status.isTerminal &&
                        priorRun.stopRequestedAt == null && priorRun.endReason != RunEndReason.USER_STOPPED)
                    val staged = point.stagedResult?.let { conversations.getMessage(it) }
                    journal.change { latest ->
                        check(latest == point) { "Задача изменилась" }
                        if (staged != null) {
                            check(staged.runId == point.run && staged.conversationId == project && staged.id == point.stagedResult)
                            point.commitRound(staged.id).copy(phase = "paused", reason = "Восстановлен записанный результат")
                        } else point.copy(phase = "paused", inFlight = false, stagedResult = null,
                            effects = (point.effects + point.pendingKeys).distinct(), pendingKeys = emptyList(),
                            reason = "Владелец сверил состояние. Повтор допущенных изменений заблокирован.")
                    }
                    report("Сверка сохранена. Для продолжения: /задача продолжить")
                }
                "продолжить" -> check(resume(project, manual = true)) {
                    "Продолжение недоступно. Проверьте статус задачи и дождитесь завершения текущего вызова."
                }
                else -> error("Команды: /задача статус, список, пауза, продолжить, стоп, сверено <ID>")
            }
            return SendAcceptance.Control(point.visible, project)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { report(e.message ?: "Не удалось изменить состояние задачи"); return null }
    }

    suspend fun opened(project: String) {
        if (!isDeveloperProject(project)) return
        try { resume(project, manual = false) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { report(e.message ?: "Не удалось восстановить задачу Developer") }
    }

    suspend fun resume(project: String, manual: Boolean): Boolean {
        require(isDeveloperProject(project))
        val journal = DeveloperTaskJournal(base, project)
        var point = journal.snapshot() ?: return false
        if (point.phase in setOf("done", "stopped") || !manual && point.phase == "paused") return false
        val onlyObservations = point.inFlight && point.dispatchJournalVersion == 1 && point.pendingKeys.isEmpty()
        if (!manual && point.phase == "review" && !onlyObservations) return false
        val state = registry.getOrCreate(project)
        if (state.generating.value || state.stopping.value || conversations.getLiveRun(project) != null) return false
        val run = conversations.getRun(point.run) ?: return false
        if (run.conversationId != project || !run.status.isTerminal) return false
        if (run.stopRequestedAt != null || run.endReason == RunEndReason.USER_STOPPED) {
            val stopped = point
            journal.change { check(it == stopped); stopped.copy(phase = "stopped", reservation = null,
                reason = "Остановлена владельцем") }
            return false
        }
        // Compact is a separate authorized Run. Adopt only its confirmed child on the selected path.
        if (point.phase in setOf("compacting", "paused") && visibleTip(project) != point.visible) {
            val compact = visibleTip(project)?.let { conversations.getMessage(it) }
            if (compact == null || !compact.id.startsWith(Constants.COMPACT_MSG_PREFIX) ||
                compact.parentId != point.visible || compact.conversationId != project ||
                compact.status != com.newoether.agora.model.MessageStatus.SUCCESS) return false
            val prior = point
            point = journal.change { check(it == prior); prior.copy(visible = compact.id, anchor = compact.id) }
        }
        if (point.phase == "resuming") {
            val child = point.reservation?.let { conversations.getMessage(it) }
            // The new Run may have bound its placeholder but died before entering the journal.
            if (child != null && (child.conversationId != project || child.parentId != point.visible ||
                conversations.getRun(child.runId)?.endReason != RunEndReason.PROCESS_RECOVERED)) return false
            val prior = point
            point = journal.change { check(it == prior); prior.copy(phase = "paused", reservation = null,
                run = child?.runId ?: prior.run, visible = child?.id ?: prior.visible) }
        } else if (point.phase == "active" && run.endReason != RunEndReason.PROCESS_RECOVERED) {
            // Room may have settled while the process was dying. Its terminal decision wins.
            val prior = point
            journal.change { check(it == prior); prior.copy(phase = when (run.endReason) {
                RunEndReason.MODEL_COMPLETED -> "done"
                RunEndReason.USER_STOPPED -> "stopped"
                else -> "paused"
            }) }
            return false
        }
        if (point.inFlight) {
            val prior = point
            val staged = prior.stagedResult?.let { conversations.getMessage(it) }
            point = journal.change {
                check(it == prior)
                if (staged != null && staged.runId == prior.run && staged.conversationId == project && staged.id == prior.stagedResult)
                    prior.commitRound(staged.id)
                else if (onlyObservations && run.endReason == RunEndReason.PROCESS_RECOVERED)
                    prior.copy(phase = if (prior.phase == "paused") "paused" else "active",
                        inFlight = false, stagedResult = null, reason = "")
                else prior.copy(phase = "review", reason = if (prior.dispatchJournalVersion == 1)
                    "Проверьте фактический результат операции, затем /задача сверено ${prior.task}. Повтор отключён."
                    else "Исход операции старого журнала неизвестен. Проверьте проект и начните новую задачу.")
            }
            if (point.inFlight) { report(point.reason); return false }
            if (!manual && point.phase != "active") return false
        }
        check(visibleTip(project) == point.visible) { "Ветка чата изменилась. Восстановление пропущено." }
        check(conversations.getMessage(point.anchor)?.conversationId == project) { "Утеряна точка продолжения" }
        val snapshot = requests.captureAdmissionSnapshot(project, UUID.randomUUID().toString(), point.model)
        check(snapshot.selectedModelId == point.model) { "Изменилась модель задачи" }
        val nextId = UUID.randomUUID().toString()
        val expected = point
        val launch = state.queueMutationMutex.withLock {
            if (state.generating.value || state.stopping.value || state.queuedSends.value.isNotEmpty()) return false
            val claimed = journal.change {
                check(it == expected) { "Состояние задачи изменилось" }
                expected.copy(phase = "resuming", reservation = nextId, reason = "",
                    budgetStart = if (manual) expected.rounds else expected.budgetStart,
                    recent = if (manual) emptyList() else expected.recent)
            }
            launcher.launch(StandardGenerationContinuationRequest(project, claimed.visible, snapshot,
                modelMessageId = nextId, requestKind = "developer_resume:${claimed.run}", touchConversationOnAdmission = false,
                admissionGuard = { journal.snapshot() == claimed && visibleTip(project) == claimed.visible &&
                    state.queuedSends.value.isEmpty() }), state)
        }
        if (launch?.started?.await() == true) return true
        journal.change { current -> requireNotNull(current).let {
            if (it.reservation == nextId) it.copy(phase = "paused", reservation = null, reason = "Не удалось принять продолжение") else it
        } }
        return false
    }
}
