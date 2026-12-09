package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.HandoverKeptView
import com.synder.cruise.delivery.dto.JiraHandoverInfo
import com.synder.cruise.delivery.dto.ResearchConflictsView
import com.synder.cruise.delivery.external.service.ExternalRuns
import com.synder.cruise.delivery.needshuman.dto.NeedsHumanView
import java.util.UUID

/** What the cards of a list of tasks read besides the tasks, read for the whole list at once ([TaskCardReads]). */
class TaskCards(
    private val runs: Map<UUID?, List<PhaseExecution>>,
    private val owners: Map<UUID, GitHubOwners>,
    /** The settings every card reads. */
    val cardSettings: CardSettings,
    /** The QA hand-over each card that shows one shows, by task id. */
    private val handovers: Map<UUID, JiraHandoverInfo>,
    /** The Research conflicts each card that shows them shows, by task id. */
    private val researchConflicts: Map<UUID, ResearchConflictsView>,
    /** The tasks in a REVIEW the external agent runs. */
    private val reviewsByAgent: Set<UUID>,
    /** The hand-over fields each card shows as left as a person wrote them, by task id. */
    private val handoverKept: Map<UUID, List<HandoverKeptView>> = emptyMap(),
    /** The flags nobody settled that each card shows, by task id. */
    private val needsHuman: Map<UUID, List<NeedsHumanView>> = emptyMap(),
    /** How often a person let Cruise go on past a pull request's round limit: by task, then by repository and number. */
    private val roundLimitsPassed: Map<UUID, Map<Pair<String?, Int?>, Int>> = emptyMap(),
) {
    /** Every run of [task], newest first. */
    fun runsOf(task: DeliveryTask): List<PhaseExecution> = runs[task.id].orEmpty()

    /** [task]'s GitHub owners; nobody when they could not be read. */
    fun ownersOf(task: DeliveryTask): GitHubOwners = owners[task.id] ?: NOBODY

    /** The QA hand-over [task]'s card shows; null when it shows none. */
    fun handoverOf(task: DeliveryTask): JiraHandoverInfo? = handovers[task.id]

    /** The hand-over fields [task]'s card shows as left as a person wrote them; none for most. */
    fun handoverKeptOf(task: DeliveryTask): List<HandoverKeptView> = handoverKept[task.id].orEmpty()

    /** The review rounds [target]'s pull request may have now: the project's limit, again for each time a person let Cruise go on. */
    fun reviewRoundsAllowed(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ): Int {
        val passed = roundLimitsPassed[task.id]?.get(target.repo to PrUrls.numberOf(target.prUrl)) ?: 0
        return cardSettings.reviewRoundsMax * (1 + passed)
    }

    /** Why [task] waits for a person, a flag each; none for most. */
    fun needsHumanOf(task: DeliveryTask): List<NeedsHumanView> = needsHuman[task.id].orEmpty()

    /** The Research conflicts [task]'s card shows; null when it shows none. */
    fun researchConflictsOf(task: DeliveryTask): ResearchConflictsView? = researchConflicts[task.id]

    /** Whether [task] is in a REVIEW the external agent runs. */
    fun reviewByAgent(task: DeliveryTask): Boolean = task.id in reviewsByAgent

    /** Whether an agent runs [task]'s IMPLEMENT now: the phase RUNNING with an external run of the task still open, read off its runs. */
    fun externalImplement(task: DeliveryTask): Boolean =
        task.phase == DeliveryPhase.IMPLEMENT && task.phaseStatus == PhaseStatus.RUNNING && runsOf(task).any(ExternalRuns::isOpen)

    private companion object {
        val NOBODY = GitHubOwners(owner = null, tokenOwner = null)
    }
}
