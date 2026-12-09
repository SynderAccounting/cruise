package com.synder.cruise.delivery.needshuman.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.dto.QaAgentWorkingInfo
import com.synder.cruise.delivery.external.QaAgentActivity
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import com.synder.cruise.delivery.needshuman.repository.NeedsHumanFlagRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.CardSettings
import java.time.Instant
import org.springframework.stereotype.Component

/**
 * Stops a task whose QA agent went silent: one at work on it ([QaAgentActivity.workingOn]) and not heard from for longer than
 * the project's [DeliverySettingKeys.QA_AGENT_SILENCE_MINUTES] raises its flag, with the agent's last note — once a silence:
 * a flag raised since the agent was last heard stands for this one, settled or not. Cruise clears the flag itself when the
 * agent is heard again, or no longer works on the task — it handed the task to people, reported on its phase, or the task
 * left QA. A heartbeat lost with a restart says nothing either way: the flag then waits for a person or the agent.
 * The phase watchdog runs it every few minutes, for each project.
 */
@Component
class QaSilenceWatch(
    private val tasks: DeliveryTaskRepository,
    private val activity: QaAgentActivity,
    private val settings: DeliverySettingsResolver,
    private val needsHumanFlagsService: NeedsHumanFlagsService,
    private val flagRepository: NeedsHumanFlagRepository,
) {
    fun sweep(now: Instant = Instant.now()) {
        val threshold = settings.getInt(DeliverySettingKeys.QA_AGENT_SILENCE_MINUTES, CardSettings.DEFAULT_QA_SILENCE_MINUTES).coerceAtLeast(1)
        clearWhereHeardOrGone()
        for (task in tasks.findByPhaseIn(QA_PHASES)) {
            if (!agentMayWorkOn(task)) continue
            val working = activity.workingOn(task) ?: continue
            val silent = working.silentAfter(threshold, now).silentMinutes ?: continue
            if (needsHumanFlagsService.raisedSince(task.id!!, NeedsHumanReason.QA_AGENT_SILENT, working.lastHeardAt)) continue
            needsHumanFlagsService.raise(task, NeedsHumanReason.QA_AGENT_SILENT, detail(working, silent, threshold), working.agent)
        }
    }

    private fun clearWhereHeardOrGone() {
        val standing = flagRepository.findByReasonAndClearedAtIsNull(NeedsHumanReason.QA_AGENT_SILENT)
        if (standing.isEmpty()) return
        // Their tasks in one statement, not one each.
        val byId = tasks.findAllById(standing.map { it.taskId }.toSet()).associateBy { it.id }
        for (flag in standing) {
            val task = byId[flag.taskId] ?: continue
            val raisedAt = flag.createdAt ?: continue
            val why =
                when {
                    !agentMayWorkOn(task) -> "the QA agent no longer works on the task"
                    activity.workingOn(task)?.lastHeardAt?.isAfter(raisedAt) == true -> "the QA agent was heard from again"
                    else -> null
                }
            if (why != null) needsHumanFlagsService.clearByCruise(task, NeedsHumanReason.QA_AGENT_SILENT, why)
        }
    }

    /** A task a QA agent may still be at work on: in QA, not handed to people, its phase not reported on. */
    private fun agentMayWorkOn(task: DeliveryTask): Boolean =
        task.phase.isQaPhase && task.qaHandedOverAt == null && task.qaAgentResolutionPhase != task.phase

    private fun detail(
        working: QaAgentWorkingInfo,
        silentMinutes: Long,
        threshold: Int,
    ): String {
        val note =
            working.note
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { "Its last note: $it" } ?: "It left no note."
        return "${working.agent} has not been heard from for $silentMinutes minutes, more than the $threshold the project allows. " +
            (if (note.last() in ".!?") note else "$note.")
    }

    private companion object {
        val QA_PHASES = DeliveryPhase.entries.filter { it.isQaPhase }
    }
}
