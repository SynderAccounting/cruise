package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.docs.domain.ResearchConflict
import com.synder.cruise.delivery.docs.repository.ResearchConflictRepository
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.notifications.QuestionKind
import com.synder.cruise.notifications.slack.domain.SlackQuestion
import com.synder.cruise.notifications.slack.repository.SlackQuestionRepository
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/**
 * The Research conflicts of a list of cards: the rows of every task whose Research waits for approval in one read, the Slack
 * questions in one more once a card shows conflicts, and each card as [ResearchConflicts.cardInfo] shows it alone.
 */
class ResearchConflictCardsTest {
    private val started = Instant.parse("2026-12-01T09:00:00Z")
    private val rows = mutableListOf<ResearchConflict>()
    private val questions = mutableListOf<SlackQuestion>()
    private val reads = mutableListOf<String>()

    private val repository: ResearchConflictRepository =
        Mockito.mock(ResearchConflictRepository::class.java) { call ->
            if (call.method.name != "findByTaskIdInOrderByCreatedAtDesc") return@mock null
            reads += call.method.name
            val ids = call.arguments[0] as Collection<*>
            rows.filter { it.taskId in ids }.sortedByDescending { it.createdAt }
        }

    private val slackQuestions: SlackQuestionRepository =
        Mockito.mock(SlackQuestionRepository::class.java) { call ->
            if (call.method.name != "findByTaskIdInAndKindOrderByAskedAtDesc") return@mock null
            reads += call.method.name
            val ids = call.arguments[0] as Collection<*>
            questions.filter { it.taskId in ids && it.kind == call.arguments[1] }.sortedByDescending { it.askedAt }
        }

    private val cards = ResearchConflictCards(repository, slackQuestions)

    @Test
    fun `each waiting task shows its latest conflicts, and the question asked for the same conflicts before`() {
        val rerun = waiting()
        val asked = row(rerun, "a vs b", minutes = 1)
        row(rerun, "a vs b", minutes = 2)
        question(rerun, asked, answer = "Take b")
        val changed = waiting()
        val before = row(changed, "c vs d", minutes = 1)
        row(changed, "e vs f", minutes = 2)
        question(changed, before, answer = "Take d")
        val designing = stamped(DeliveryTask(issueKey = "ACME-3", phase = DeliveryPhase.DESIGN, phaseStatus = PhaseStatus.WAITING_APPROVAL))

        val shown = cards.of(listOf(rerun, changed, designing))

        assertThat(reads).containsExactly("findByTaskIdInOrderByCreatedAtDesc", "findByTaskIdInAndKindOrderByAskedAtDesc")
        assertThat(shown.keys).containsExactlyInAnyOrder(rerun.id, changed.id)
        assertThat(shown.getValue(rerun.id!!).conflicts).containsExactly("a vs b")
        assertThat(shown.getValue(rerun.id!!).answer).describedAs("the rerun's row takes the question over").isEqualTo("Take b")
        assertThat(shown.getValue(changed.id!!).conflicts).containsExactly("e vs f")
        assertThat(shown.getValue(changed.id!!).askedInSlack).describedAs("asked about other conflicts").isFalse()
    }

    @Test
    fun `a row from before the run's start shows nothing and asks Slack nothing`() {
        val task = waiting()
        row(task, "a vs b", minutes = -1)

        assertThat(cards.of(listOf(task))).isEmpty()
        assertThat(reads).containsExactly("findByTaskIdInOrderByCreatedAtDesc")
    }

    @Test
    fun `a list with no Research waiting, or none on the clock, reads nothing`() {
        val running = stamped(DeliveryTask(issueKey = "ACME-1", phase = DeliveryPhase.RESEARCH, phaseStatus = PhaseStatus.RUNNING))
        val cleared = stamped(DeliveryTask(issueKey = "ACME-2", phase = DeliveryPhase.RESEARCH, phaseStatus = PhaseStatus.WAITING_APPROVAL))

        assertThat(cards.of(listOf(running, cleared))).isEmpty()
        assertThat(reads).isEmpty()
    }

    /** A task whose Research, started at [started], waits for approval. */
    private fun waiting(): DeliveryTask =
        stamped(DeliveryTask(issueKey = "ACME-${rows.size}", phase = DeliveryPhase.RESEARCH, phaseStatus = PhaseStatus.WAITING_APPROVAL)).apply {
            phaseTimings += DeliveryPhaseTiming(taskId = id!!, phase = DeliveryPhase.RESEARCH, startedAt = started)
        }

    private fun row(
        task: DeliveryTask,
        conflicts: String,
        minutes: Long,
    ): ResearchConflict = stamped(ResearchConflict(task.id!!, conflicts, "local"), started.plusSeconds(minutes * 60)).also { rows += it }

    private fun question(
        task: DeliveryTask,
        row: ResearchConflict,
        answer: String,
    ) {
        questions += SlackQuestion(task.id!!, QuestionKind.RESEARCH, row.id!!, "C1", "${questions.size}.0").apply { answerText = answer }
    }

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
