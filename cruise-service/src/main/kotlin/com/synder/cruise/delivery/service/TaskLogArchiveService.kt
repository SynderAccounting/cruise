package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryLogArchive
import com.synder.cruise.delivery.repository.DeliveryLogArchiveRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.shared.exception.NotFoundException
import java.util.UUID
import org.springframework.stereotype.Service

/**
 * The logs a task's log replaced, for reading: what [TaskLog.replace] archived when the task moved on, a phase started
 * again, the phase list moved the task, or a full rework started it over.
 */
@Service
class TaskLogArchiveService(
    private val archive: DeliveryLogArchiveRepository,
    private val tasks: DeliveryTaskRepository,
) {
    /** Task [taskId]'s archived logs without their text, newest first. */
    fun summaries(taskId: UUID): List<DeliveryLogArchiveRepository.Summary> {
        if (!tasks.existsById(taskId)) throw NotFoundException("Delivery task not found: $taskId")
        return archive.summariesOf(taskId)
    }

    /** One archived log of task [taskId], whole; another task's is as unknown as a missing one. */
    fun log(
        taskId: UUID,
        logId: UUID,
    ): DeliveryLogArchive = archive.findByIdAndTaskId(logId, taskId) ?: throw NotFoundException("Archived log not found: $logId")
}
