package com.synder.cruise.delivery.needshuman.service

import com.synder.cruise.delivery.domain.DeliveryFeedback
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.external.service.ExternalAutopilotAdvancerService
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanDecision
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.DeliveryTaskWriter
import com.synder.cruise.delivery.service.TaskActionRefusal
import com.synder.cruise.delivery.service.TaskCloseService
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.shared.exception.NotFoundException
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * A person's answer to a task Cruise stopped for them ([NeedsHumanFlagsService]): Continue with Cruise settles every standing flag
 * and lets Cruise go on, Take over closes the task in Cruise for them to carry on by hand.
 *
 * Going on is what the task would have done had nothing stopped it: an autopilot in a development phase advances it, Review
 * waits for the review monitor's next look at its pull requests — the rounds a person let through and the pull request's new
 * baseline count from then ([NeedsHumanContinuation]) — and a QA phase waits for its agent or its testers. The person's note,
 * when they wrote one, is on the task's log and in its change requests, where the next agent reads it.
 */
@Service
class NeedsHumanDecisionsService(
    private val needsHumanFlagsService: NeedsHumanFlagsService,
    private val taskRepository: DeliveryTaskRepository,
    private val taskWriter: DeliveryTaskWriter,
    private val taskLog: TaskLog,
    private val taskCloseService: TaskCloseService,
    private val externalAutopilotAdvancerService: ExternalAutopilotAdvancerService,
    private val continuations: List<NeedsHumanContinuation> = emptyList(),
) {
    fun continueWithCruise(
        taskId: UUID,
        by: String,
        comment: String?,
    ) {
        val task = find(taskId)
        val note = comment?.trim()?.ifEmpty { null }
        val settled = needsHumanFlagsService.settle(taskId, NeedsHumanDecision.CONTINUE, by, note)
        if (settled.isEmpty()) throw TaskActionRefusal.conflict(NOTHING_WAITS, "${task.issueKey} waits for nobody: there is nothing to go on with")
        val reasons = settled.joinToString("; ") { it.reason.title + (it.repo?.let { repo -> " ($repo)" }.orEmpty()) }
        taskLog.append(task, "\n--- CONTINUE WITH CRUISE by $by: $reasons ---\n${note ?: "No note for the agent."}\n---\n")
        if (note != null) {
            taskWriter.update(taskId) { fresh ->
                fresh.feedbackHistory.add(DeliveryFeedback(taskId = taskId, phase = fresh.phase, author = by, comment = note))
            }
        }
        settled.forEach { flag ->
            continuations.forEach { continuation ->
                runCatching { continuation.onContinue(task, flag) }
                    .onFailure { logger.warn(it) { "${task.issueKey}: going on past ${flag.reason} failed in part: ${it.message}" } }
            }
        }
        logger.info { "${task.issueKey}: $by let Cruise go on — $reasons" }
        if (!task.phase.isQaPhase && task.phase != DeliveryPhase.REVIEW && task.phase != DeliveryPhase.DONE) {
            externalAutopilotAdvancerService.advanceIfAutopilot(taskId)
        }
    }

    /** Take over: the task is closed in Cruise ([TaskCloseService.takeOver]) and its flags are settled as taken over. */
    fun takeOver(
        taskId: UUID,
        by: String,
        comment: String?,
    ) {
        val task = find(taskId)
        val note = comment?.trim()?.ifEmpty { null }
        if (!needsHumanFlagsService.isHeld(taskId)) {
            throw TaskActionRefusal.conflict(NOTHING_WAITS, "${task.issueKey} waits for nobody: Close it instead")
        }
        taskCloseService.takeOver(taskId, note ?: "Cruise stopped it for a person, and they go on by hand")
        needsHumanFlagsService.settle(taskId, NeedsHumanDecision.TAKE_OVER, by, note)
        logger.info { "${task.issueKey}: taken over by $by" }
    }

    private fun find(taskId: UUID): DeliveryTask =
        taskRepository.findById(taskId).orElseThrow { NotFoundException("Delivery task not found: $taskId") }

    companion object {
        /** A decision on a task nothing stopped. */
        const val NOTHING_WAITS = "NOTHING_WAITS"
    }
}
