package com.synder.cruise.delivery.prompts.service

import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.execution.SessionPrompts
import com.synder.cruise.delivery.execution.repository.SessionPromptRepository
import com.synder.cruise.delivery.prompts.dto.SessionPromptDetail
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.shared.exception.NotFoundException
import java.util.UUID
import org.springframework.stereotype.Service

/**
 * The prompt one of a task's local sessions was started with — a phase's or a side session's — whole. Whoever sees the
 * task sees it: the task, its runs and their prompts are all its project's rows, so a task of another project is not found.
 */
@Service
class TaskPromptsService(
    private val tasks: DeliveryTaskRepository,
    private val executions: PhaseExecutionRepository,
    private val prompts: SessionPromptRepository,
    private val sessionPrompts: SessionPrompts,
) {
    fun get(
        taskId: UUID,
        executionId: UUID,
    ): SessionPromptDetail {
        requireTask(taskId)
        val run: PhaseExecution =
            executions.findById(executionId).orElse(null)?.takeIf { it.taskId == taskId }
                ?: throw NotFoundException("No run $executionId of this task")
        val kept = prompts.findByExecutionId(executionId) ?: throw NotFoundException("The prompt of run $executionId was not kept")
        return SessionPromptDetail(
            kept.prompt,
            run.id!!,
            run.phaseKey,
            run.kind.name,
            run.repo,
            run.startedAt,
            run.engineId,
            sessionPrompts.templatesOf(kept.templates),
        )
    }

    private fun requireTask(taskId: UUID) {
        if (!tasks.existsById(taskId)) throw NotFoundException("Delivery task not found: $taskId")
    }
}
