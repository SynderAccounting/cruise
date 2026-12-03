package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.external.service.ExternalRuns
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * Which cards of a list are in a REVIEW the external agent runs ([PhaseExecutorPolicyService.reviewReworkExecutor]), as a
 * single card asks it: who ran each task's IMPLEMENT is read off the runs the list already holds, and the project's active
 * agents once for the whole list, only when a card asks for them.
 */
@Component
class ReviewByAgentCards(
    private val phaseExecutorPolicyService: PhaseExecutorPolicyService,
) {
    /** The ids of [tasks] in a REVIEW the agent runs; [runsOf] answers a task's runs, newest first. */
    fun of(
        tasks: List<DeliveryTask>,
        runsOf: (DeliveryTask) -> List<PhaseExecution>,
    ): Set<UUID> {
        val agents by lazy(LazyThreadSafetyMode.NONE) { phaseExecutorPolicyService.activeAgents() }
        return tasks
            .filter { it.id != null && it.phase == DeliveryPhase.REVIEW }
            .filter { task ->
                val implementer = ExternalRuns.lastClaimer(runsOf(task), DeliveryPhase.IMPLEMENT.name)
                phaseExecutorPolicyService.reviewReworkExecutor(task, implementer) { agents }.external
            }.mapTo(HashSet()) { it.id!! }
    }
}
