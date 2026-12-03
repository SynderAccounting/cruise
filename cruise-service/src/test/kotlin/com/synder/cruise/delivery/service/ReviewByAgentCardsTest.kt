package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** Who runs each REVIEW of a list of cards: the implementer read off each task's runs, the active agents once for the list. */
class ReviewByAgentCardsTest {
    private var agentReads = 0

    private val agents: DeliveryAgentRepository =
        Mockito.mock(DeliveryAgentRepository::class.java) { call ->
            if (call.method.name != "findAll" || call.arguments.isNotEmpty()) return@mock null
            agentReads++
            listOf(
                DeliveryAgent(name = "mac-1", ownerEmail = "kate@acme.example", phases = "IMPLEMENT,REVIEW"),
                DeliveryAgent(name = "mac-2", ownerEmail = "kate@acme.example", phases = "IMPLEMENT"),
            )
        }

    /** Every setting answers its default: IMPLEMENT runs here unless a task says otherwise. */
    private val settings: DeliverySettingsResolver =
        Mockito.mock(DeliverySettingsResolver::class.java) { call -> if (call.method.name == "getString") call.arguments[1] else null }

    private val cards = ReviewByAgentCards(PhaseExecutorPolicyService(settings, agents))

    @Test
    fun `the agents are read once for every card in REVIEW, and who implemented each is read off its runs`() {
        val byReviewer = task(DeliveryPhase.REVIEW)
        val byImplementerOnly = task(DeliveryPhase.REVIEW)
        val local = task(DeliveryPhase.REVIEW)
        val implementing = task(DeliveryPhase.IMPLEMENT)
        val runs =
            mapOf(
                byReviewer.id to listOf(claimed(byReviewer, "mac-1")),
                byImplementerOnly.id to listOf(claimed(byImplementerOnly, "mac-2")),
                implementing.id to listOf(claimed(implementing, "mac-1")),
            )

        val reviewsByAgent = cards.of(listOf(byReviewer, byImplementerOnly, local, implementing)) { runs[it.id].orEmpty() }

        assertThat(reviewsByAgent).describedAs("mac-2 does not serve REVIEW; nobody implemented the local one").containsExactly(byReviewer.id)
        assertThat(agentReads).isEqualTo(1)
    }

    @Test
    fun `a list with no card in REVIEW reads no agent`() {
        val implementing = task(DeliveryPhase.IMPLEMENT)

        assertThat(cards.of(listOf(implementing)) { listOf(claimed(implementing, "mac-1")) }).isEmpty()
        assertThat(agentReads).isZero()
    }

    private fun task(phase: DeliveryPhase): DeliveryTask =
        DeliveryTask(issueKey = "ACME-1", phase = phase).apply {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(this, UUID.randomUUID())
        }

    /** [task]'s IMPLEMENT run outside, taken by [agent]. */
    private fun claimed(
        task: DeliveryTask,
        agent: String,
    ) = PhaseExecution(
        taskId = task.id,
        kind = ExecutionKind.PHASE,
        issueKey = task.issueKey,
        phaseKey = DeliveryPhase.IMPLEMENT.name,
        workerId = EXTERNAL_WORKER_ID,
        state = ExecutionState.COMPLETED,
        claimedBy = agent,
    )
}
