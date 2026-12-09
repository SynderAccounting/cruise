package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.delivery.service.autopilotStopsAtLastPhase
import java.util.UUID
import mu.KotlinLogging
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Advances an autopilot task after a clean external result — the external counterpart of what
 * AgentSessionManager's onComplete does for a local session. Its own class purely to break the DI
 * cycle DeliveryService → dispatch → API → processor → DeliveryService (hence the @Lazy injection).
 *
 * Never past the task's last phase: leaving it closes the task and tells Jira to merge to prod, which stays a person's
 * call — as for a local session.
 */
@Service
class ExternalAutopilotAdvancerService(
    private val taskRepository: DeliveryTaskRepository,
    @Lazy private val deliveryService: DeliveryService,
    private val taskLog: TaskLog,
    /** The flags that stop a task for a person: they hold the autopilot. Null only in tests that build this by hand. */
    private val needsHumanFlagsService: NeedsHumanFlagsService? = null,
) {
    fun advanceIfAutopilot(taskId: UUID) {
        val task = taskRepository.findById(taskId).orElse(null) ?: return
        if (!task.autopilot || task.phaseStatus != PhaseStatus.WAITING_APPROVAL) return
        if (needsHumanFlagsService?.isHeld(taskId) == true) {
            taskLog.append(task, "\n--- ${NeedsHumanFlagsService.AUTOPILOT_WAITS} ---\n")
            return
        }
        if (task.phaseAfter() == DeliveryPhase.DONE) {
            taskLog.append(task, "\n--- ${autopilotStopsAtLastPhase(task.phase)} ---\n")
            logger.info { "external: ${task.issueKey}: ${autopilotStopsAtLastPhase(task.phase)}" }
            return
        }
        try {
            deliveryService.advancePhase(taskId, autoStart = true)
            logger.info { "external: autopilot advanced ${task.issueKey} past ${task.phase}" }
        } catch (e: Exception) {
            logger.warn { "external: autopilot advance failed for ${task.issueKey}: ${e.message}" }
        }
    }
}
