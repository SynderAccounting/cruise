package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * The server's half of [TaskActionPermission]: each write endpoint of the Delivery area calls one of these first, so a caller
 * who may not act is answered 403 with the rule's sentence ([TaskActionRefusal]) before anything runs.
 */
@Component
class TaskActionGuard(
    private val tasks: DeliveryTaskRepository,
) {
    /** Refuses a caller who may not act in the project at all: for what no task's phase decides. */
    fun requireMayActInProject() = refuse(TaskActionPermission.callerRefusal(null))

    /** Refuses a caller who may not act on task [taskId] at the phase it is in now. A task not found is the endpoint's to answer. */
    fun requireMayActOn(taskId: UUID) = refuse(TaskActionPermission.callerRefusal(tasks.findPhaseById(taskId)))

    private fun refuse(reason: String?) {
        if (reason == null) return
        val code = if (reason == TaskActionPermission.VIEW_ONLY) TaskActionRefusal.VIEW_ONLY else TaskActionRefusal.BEFORE_REVIEW_ONLY
        throw TaskActionRefusal.forbidden(code, reason)
    }
}
