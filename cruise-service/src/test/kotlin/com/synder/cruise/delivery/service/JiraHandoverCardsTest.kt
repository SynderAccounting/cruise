package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverState
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/**
 * The hand-overs of a list of cards: one read for every task in the phase a hand-over leaves, and the question whether
 * anything ran since an attempt failed answered from the runs the list holds, as the database answers it for one card.
 */
class JiraHandoverCardsTest {
    private val attempts = mutableListOf<JiraHandover>()
    private val asked = mutableListOf<Collection<*>>()

    private val handovers: JiraHandoverRepository =
        Mockito.mock(JiraHandoverRepository::class.java) { call ->
            if (call.method.name != "findLatestByTaskIdIn") return@mock null
            val ids = call.arguments[0] as Collection<*>
            asked += ids
            attempts.filter { it.taskId in ids }
        }

    private val cards = JiraHandoverCards(handovers)

    @Test
    fun `the latest attempts are read once, for the tasks in the phase a hand-over leaves while it runs or waits`() {
        val reviewing = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        val handingOver = task(DeliveryPhase.IMPLEMENT, PhaseStatus.RUNNING, phases = "PLAN,IMPLEMENT")
        val implementing = task(DeliveryPhase.IMPLEMENT, PhaseStatus.RUNNING)
        val failedReview = task(DeliveryPhase.REVIEW, PhaseStatus.FAILED)
        attempts += failed(reviewing)
        attempts += JiraHandover(handingOver.id!!, DeliveryPhase.IMPLEMENT, JiraHandoverTrigger.APPROVE, "kate@acme.example")

        val shown = cards.of(listOf(reviewing, handingOver, implementing, failedReview)) { emptyList() }

        assertThat(asked).containsExactly(listOf(reviewing.id, handingOver.id))
        assertThat(shown.keys).containsExactlyInAnyOrder(reviewing.id, handingOver.id)
        assertThat(shown.getValue(reviewing.id!!).state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(shown.getValue(handingOver.id!!).state).isEqualTo(JiraHandoverState.RUNNING)
        assertThat(shown.getValue(handingOver.id!!).qaSkipped).describedAs("nothing but DONE after its IMPLEMENT").isTrue()
    }

    @Test
    fun `a list with no task handing over reads no attempt`() {
        val shown = cards.of(listOf(task(DeliveryPhase.IMPLEMENT, PhaseStatus.WAITING_APPROVAL))) { emptyList() }

        assertThat(shown).isEmpty()
        assertThat(asked).isEmpty()
    }

    @Test
    fun `a failure is off the card once anything but a hand-over ran after it, as the task's runs say`() {
        val task = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        val attempt = failed(task).also { attempts += it }
        val finished = attempt.finishedAt!!

        fun shownWith(run: PhaseExecution) = cards.of(listOf(task)) { listOf(run) }[task.id]

        assertThat(shownWith(run(task, ExecutionKind.REVIEW_REWORK, at = finished.minusSeconds(60)))).describedAs("a round before it").isNotNull()
        assertThat(shownWith(run(task, ExecutionKind.QA_HANDOVER, at = finished.plusSeconds(60)))).describedAs("its own run after it").isNotNull()
        assertThat(shownWith(run(task, ExecutionKind.REVIEW_REWORK, at = finished))).describedAs("a round as it failed").isNotNull()
        assertThat(shownWith(run(task, ExecutionKind.REVIEW_REWORK, at = finished.plusSeconds(60)))).describedAs("a round after it").isNull()
    }

    @Test
    fun `an attempt of another phase, or one that wrote its fields, is not on the card`() {
        val task = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        attempts += JiraHandover(task.id!!, DeliveryPhase.IMPLEMENT, JiraHandoverTrigger.APPROVE, "kate@acme.example").apply { fail("old") }
        assertThat(cards.of(listOf(task)) { emptyList() }).isEmpty()

        attempts.clear()
        attempts +=
            JiraHandover(
                task.id!!,
                DeliveryPhase.REVIEW,
                JiraHandoverTrigger.APPROVE,
                "kate@acme.example",
            ).apply { written("notes", "None", "local session") }
        assertThat(cards.of(listOf(task)) { emptyList() }).isEmpty()
    }

    private fun task(
        phase: DeliveryPhase,
        status: PhaseStatus,
        phases: String = "PLAN,IMPLEMENT,REVIEW",
    ): DeliveryTask = stamped(DeliveryTask(issueKey = "ACME-${attempts.size}", phases = phases, phase = phase, phaseStatus = status))

    private fun failed(task: DeliveryTask): JiraHandover =
        JiraHandover(task.id!!, task.phase, JiraHandoverTrigger.APPROVE, "kate@acme.example", startedAt = Instant.parse("2026-12-01T10:00:00Z"))
            .apply { fail("Jira did not take the fields", at = Instant.parse("2026-12-01T10:05:00Z")) }

    private fun run(
        task: DeliveryTask,
        kind: ExecutionKind,
        at: Instant,
    ): PhaseExecution =
        stamped(
            PhaseExecution(taskId = task.id, kind = kind, issueKey = task.issueKey, phaseKey = task.phase.name, state = ExecutionState.COMPLETED),
            at,
        )

    /** Sets [BaseEntity]'s id and creation time as a save would: the entity gives no setter for the id. */
    private fun <T : BaseEntity> stamped(
        entity: T,
        at: Instant = Instant.now(),
    ): T =
        entity.apply {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(this, UUID.randomUUID())
            createdAt = at
        }
}
