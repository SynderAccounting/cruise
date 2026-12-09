package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.phaseTitle
import com.synder.cruise.notifications.service.NotifierService
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Says a phase has finished its work and waits for a person ([EventType.PHASE_WAITING]): what a project's "your turn" message
 * is sent on (Settings → Notifications, narrowed to the phases it picks, to the people it names). Raised where a phase's run
 * ends — a local session ([DeliveryService]) or an agent's result
 * ([com.synder.cruise.delivery.external.service.ExternalResultProcessorService]) — once the autopilot has had its say, and only
 * while the task is still WAITING_APPROVAL in the phase that ended: a phase the autopilot carried on is never announced.
 * Nothing goes out until a project adds a message on the event. Never throws: a notice that fails is logged.
 */
@Component
class PhaseWaitingNotice(
    private val tasks: DeliveryTaskRepository,
    private val notifierService: NotifierService,
) {
    fun announce(
        taskId: UUID,
        phase: DeliveryPhase,
    ) {
        try {
            val task = tasks.findById(taskId).orElse(null) ?: return
            if (task.phase != phase || task.phaseStatus != PhaseStatus.WAITING_APPROVAL) return
            notifierService.notify(
                NotificationEvent(
                    EventType.PHASE_WAITING,
                    task,
                    mapOf("phase" to phaseTitle(phase), "nextPhase" to phaseTitle(task.phaseAfter())),
                    phase = phase,
                ),
            )
        } catch (e: Exception) {
            logger.warn(e) { "Could not announce that phase $phase of task $taskId waits for a person: ${e.message}" }
        }
    }
}
