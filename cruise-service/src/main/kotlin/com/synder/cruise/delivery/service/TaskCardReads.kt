package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.ResearchConflictCards
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.needshuman.service.NeedsHumanCards
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import org.springframework.stereotype.Component

/**
 * What the cards of a list of tasks read besides the tasks themselves, read once for the whole list rather than once a card,
 * so a page of the delivery list takes the same statements for twelve tasks as for three, whatever their states: every run
 * of each, their GitHub owners, the settings every card reads, the QA hand-overs ([JiraHandoverCards]), the Research
 * conflicts and their Slack questions ([ResearchConflictCards]), the agents that may run a REVIEW ([ReviewByAgentCards]) and the
 * hand-over fields left as a person wrote them ([HandoverKeptCards]) and the flags nobody settled ([NeedsHumanCards]).
 * What a card asks of its own runs — an agent's run still open, who implemented the task, whether anything ran since a
 * hand-over failed — is answered from the runs. A single card reads through here too, as a list of one.
 */
@Component
class TaskCardReads(
    private val phaseExecutionRepository: PhaseExecutionRepository,
    private val taskOwnersReader: TaskOwnersReader,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val jiraHandoverCards: JiraHandoverCards,
    private val researchConflictCards: ResearchConflictCards,
    private val reviewByAgentCards: ReviewByAgentCards,
    private val handoverKeptCards: HandoverKeptCards,
    private val needsHumanCards: NeedsHumanCards,
) {
    fun of(tasks: List<DeliveryTask>): TaskCards {
        val ids = tasks.mapNotNull { it.id }
        val runs = if (ids.isEmpty()) emptyMap() else phaseExecutionRepository.findByTaskIdInOrderByCreatedAtDesc(ids).groupBy { it.taskId }
        val runsOf = { task: DeliveryTask -> runs[task.id].orEmpty() }
        return TaskCards(
            runs = runs,
            owners = taskOwnersReader.ownersOf(tasks),
            cardSettings = CardSettings.of(deliverySettingsResolver),
            handovers = jiraHandoverCards.of(tasks, runsOf),
            researchConflicts = researchConflictCards.of(tasks),
            reviewsByAgent = reviewByAgentCards.of(tasks, runsOf),
            handoverKept = handoverKeptCards.of(tasks),
            needsHuman = needsHumanCards.of(tasks),
            roundLimitsPassed = needsHumanCards.roundLimitsPassed(tasks),
        )
    }
}
