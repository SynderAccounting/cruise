package com.synder.cruise.delivery.external

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.QaVerdict
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test

/**
 * What a QA agent's heartbeat and log leave in memory: the card's "who is at work" — only for the phase the task is in,
 * and only until the agent reports on it — the agent's lines as the Log tab shows them, and the seqs that make a retried
 * chunk a no-op.
 */
class QaAgentActivityTest {
    private val activity = QaAgentActivity()

    private fun task(phase: DeliveryPhase = DeliveryPhase.TESTING): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-77", phase = phase, phaseStatus = PhaseStatus.WAITING_APPROVAL)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())
        return task
    }

    // ── the card ────────────────────────────────────────────────────────────────

    @Test
    fun `the card shows the agent heard on the phase the task is in, with its note`() {
        val task = task()

        activity.heard(task.id!!, DeliveryPhase.TESTING, "qa-bot", "checking the CSV export")

        val working = activity.workingOn(task)
        assertThat(working?.agent).isEqualTo("qa-bot")
        assertThat(working?.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(working?.note).isEqualTo("checking the CSV export")
        assertThat(working?.lastHeardAt).isCloseTo(Instant.now(), within(5, ChronoUnit.SECONDS))
    }

    @Test
    fun `nobody is shown for a task nobody was heard on`() {
        assertThat(activity.workingOn(task())).isNull()
    }

    /** A person approved the phase: the agent was at work on one that is over. */
    @Test
    fun `a heartbeat on a phase the task has left shows nothing`() {
        val task = task(DeliveryPhase.TESTING)
        activity.heard(task.id!!, DeliveryPhase.TESTING, "qa-bot", null)

        task.phase = DeliveryPhase.TEST_RESULT

        assertThat(activity.workingOn(task)).isNull()
    }

    @Test
    fun `a task handed over to people shows no agent at work`() {
        val task = task()
        activity.heard(task.id!!, DeliveryPhase.TESTING, "qa-bot", null)

        task.qaHandedOverAt = Instant.now()

        assertThat(activity.workingOn(task)).isNull()
    }

    @Test
    fun `the agent's report on the phase ends its work there, until it is heard again`() {
        val task = task()
        activity.heard(task.id!!, DeliveryPhase.TESTING, "qa-bot", "testing")
        task.qaAgentResolution = QaVerdict.PASSED
        task.qaAgentResolutionPhase = DeliveryPhase.TESTING
        task.qaAgentResolutionAt = Instant.now().plusSeconds(1)

        assertThat(activity.workingOn(task)).describedAs("reported after its last heartbeat").isNull()

        task.qaAgentResolutionAt = Instant.now().minusSeconds(60)
        assertThat(activity.workingOn(task)?.agent).describedAs("heard after its report").isEqualTo("qa-bot")
    }

    @Test
    fun `a report on an earlier phase does not hide the agent at work on this one`() {
        val task = task(DeliveryPhase.TESTING)
        task.qaAgentResolution = QaVerdict.PASSED
        task.qaAgentResolutionPhase = DeliveryPhase.PREPARATION
        task.qaAgentResolutionAt = Instant.now().plusSeconds(60)

        activity.heard(task.id!!, DeliveryPhase.TESTING, "qa-bot", null)

        assertThat(activity.workingOn(task)?.agent).isEqualTo("qa-bot")
    }

    @Test
    fun `the latest heartbeat on a task replaces the one before`() {
        val task = task()
        activity.heard(task.id!!, DeliveryPhase.TESTING, "qa-bot", "deploying")

        activity.heard(task.id!!, DeliveryPhase.TESTING, "qa-bot", null)

        assertThat(activity.workingOn(task)?.note).isNull()
    }

    @Test
    fun `a note is one trimmed line, cut at its limit`() {
        assertThat(QaAgentActivity.noteOf("  checking\n the   export \t")).isEqualTo("checking the export")
        assertThat(QaAgentActivity.noteOf("   ")).isNull()
        assertThat(QaAgentActivity.noteOf(null)).isNull()
        val cut = QaAgentActivity.noteOf("x".repeat(500))!!
        assertThat(cut).hasSize(QaAgentActivity.NOTE_MAX).endsWith("…")
    }

    // ── the log ─────────────────────────────────────────────────────────────────

    @Test
    fun `every line of a chunk is marked as the agent's, and the chunk ends a line`() {
        assertThat(QaAgentActivity.marked("qa-bot", "deploying\r\nup after 4 min"))
            .isEqualTo("[QA agent qa-bot] deploying\n[QA agent qa-bot] up after 4 min\n")
        assertThat(QaAgentActivity.marked("qa-bot", "one line\n")).isEqualTo("[QA agent qa-bot] one line\n")
        assertThat(QaAgentActivity.marked("qa-bot", "")).isEmpty()
    }

    /** The cap is on what lands in the row, so the count has to be exactly what [QaAgentActivity.marked] writes. */
    @Test
    fun `a chunk's length as written is counted exactly, without writing it`() {
        val chunks =
            listOf("x", "a\nb", "a\n", "\n", "\n\n", "a\r\nb\r\n", "a\r", "\r\r\n", "é ü ß\n€", "emoji \uD83D\uDE00 here", "x\n".repeat(500))
        for (chunk in chunks) {
            assertThat(QaAgentActivity.markedLength("qa-bot", chunk))
                .describedAs(chunk.take(20))
                .isEqualTo(
                    QaAgentActivity
                        .marked("qa-bot", chunk)
                        .toByteArray(Charsets.UTF_8)
                        .size
                        .toLong(),
                )
        }
        assertThat(QaAgentActivity.markedLength("qa-bot", "")).isZero()
    }

    @Test
    fun `a seq is admitted once per agent and phase, and given back when its chunk was not written`() {
        val id = UUID.randomUUID()

        assertThat(activity.admitChunk(id, DeliveryPhase.TESTING, "qa-bot", 1, 10)).isEqualTo(QaAgentActivity.Admission.WRITE)
        assertThat(activity.admitChunk(id, DeliveryPhase.TESTING, "qa-bot", 1, 10)).isEqualTo(QaAgentActivity.Admission.ALREADY_WRITTEN)
        assertThat(activity.admitChunk(id, DeliveryPhase.TESTING, "other-bot", 1, 10)).isEqualTo(QaAgentActivity.Admission.WRITE)
        assertThat(activity.admitChunk(UUID.randomUUID(), DeliveryPhase.TESTING, "qa-bot", 1, 10)).isEqualTo(QaAgentActivity.Admission.WRITE)

        activity.releaseChunk(id, DeliveryPhase.TESTING, "qa-bot", 1, 10)
        assertThat(activity.admitChunk(id, DeliveryPhase.TESTING, "qa-bot", 1, 10)).isEqualTo(QaAgentActivity.Admission.WRITE)
    }

    /** All of a phase's agents share its budget; a chunk it cannot take changes nothing, so its seq can be sent again. */
    @Test
    fun `a phase's log budget is shared by its agents, and a chunk past it takes neither its seq nor its bytes`() {
        val id = UUID.randomUUID()
        val half = QaAgentActivity.PHASE_BUDGET_BYTES / 2
        activity.admitChunk(id, DeliveryPhase.TESTING, "qa-bot", 1, half)
        activity.admitChunk(id, DeliveryPhase.TESTING, "other-bot", 1, half)

        assertThat(activity.admitChunk(id, DeliveryPhase.TESTING, "qa-bot", 2, 1)).isEqualTo(QaAgentActivity.Admission.OVER_BUDGET)
        activity.releaseChunk(id, DeliveryPhase.TESTING, "other-bot", 1, half)
        assertThat(
            activity.admitChunk(id, DeliveryPhase.TESTING, "qa-bot", 2, 1),
        ).describedAs("seq 2 is still free").isEqualTo(QaAgentActivity.Admission.WRITE)
    }

    /** An agent may count its chunks from 1 on every phase: a new phase is a new count and a new budget. */
    @Test
    fun `the task's next phase starts a new count, a new budget, and no heartbeat`() {
        val task = task(DeliveryPhase.TESTING)
        val id = task.id!!
        activity.heard(id, DeliveryPhase.PREPARATION, "qa-bot", "deploying")
        activity.admitChunk(id, DeliveryPhase.PREPARATION, "qa-bot", 1, QaAgentActivity.PHASE_BUDGET_BYTES)

        assertThat(activity.admitChunk(id, DeliveryPhase.TESTING, "qa-bot", 1, 1)).isEqualTo(QaAgentActivity.Admission.WRITE)
        assertThat(activity.workingOn(task)).describedAs("Preparation's heartbeat went with Preparation").isNull()
    }

    @Test
    fun `only the latest seqs are remembered`() {
        val id = UUID.randomUUID()
        (1L..QaAgentActivity.SEQS_KEPT + 1L).forEach { activity.admitChunk(id, DeliveryPhase.TESTING, "qa-bot", it, 1) }

        assertThat(
            activity.admitChunk(id, DeliveryPhase.TESTING, "qa-bot", 1, 1),
        ).describedAs("the oldest, forgotten").isEqualTo(QaAgentActivity.Admission.WRITE)
        assertThat(activity.admitChunk(id, DeliveryPhase.TESTING, "qa-bot", QaAgentActivity.SEQS_KEPT + 1L, 1))
            .isEqualTo(QaAgentActivity.Admission.ALREADY_WRITTEN)
    }

    // ── forgetting ──────────────────────────────────────────────────────────────

    @Test
    fun `a task is forgotten after its report or approval, and its card shows nobody`() {
        val task = task()
        activity.heard(task.id!!, DeliveryPhase.TESTING, "qa-bot", null)
        activity.admitChunk(task.id!!, DeliveryPhase.TESTING, "qa-bot", 1, 1)

        activity.forget(task.id!!)

        assertThat(activity.workingOn(task)).isNull()
        assertThat(activity.size()).isZero()
        assertThat(activity.admitChunk(task.id!!, DeliveryPhase.TESTING, "qa-bot", 1, 1)).isEqualTo(QaAgentActivity.Admission.WRITE)
    }

    @Test
    fun `a card that shows the task moved on or out of QA forgets it`() {
        val approved = task(DeliveryPhase.TESTING)
        val done = task(DeliveryPhase.TESTING)
        activity.heard(approved.id!!, DeliveryPhase.TESTING, "qa-bot", null)
        activity.heard(done.id!!, DeliveryPhase.TESTING, "qa-bot", null)

        approved.phase = DeliveryPhase.TEST_RESULT
        done.phase = DeliveryPhase.DONE
        activity.workingOn(approved)
        activity.workingOn(done)

        assertThat(activity.size()).isZero()
    }

    /** A copy of the task loaded just before a person approved it must not wipe what is known about the new phase. */
    @Test
    fun `a card behind the kept phase shows nobody and forgets nothing`() {
        val task = task(DeliveryPhase.TESTING)
        activity.heard(task.id!!, DeliveryPhase.TEST_RESULT, "qa-bot", "summarising")

        assertThat(activity.workingOn(task)).isNull()
        task.phase = DeliveryPhase.TEST_RESULT
        assertThat(activity.workingOn(task)?.note).isEqualTo("summarising")
    }

    @Test
    fun `at most 500 tasks are kept, the one touched longest ago going first`() {
        val first = task()
        activity.heard(first.id!!, DeliveryPhase.TESTING, "qa-bot", null)
        val others = (1..QaAgentActivity.TASKS_KEPT).map { UUID.randomUUID() }
        others.forEach { activity.heard(it, DeliveryPhase.TESTING, "qa-bot", null) }

        assertThat(activity.size()).isEqualTo(QaAgentActivity.TASKS_KEPT)
        assertThat(activity.workingOn(first)).describedAs("the oldest went").isNull()
    }
}
