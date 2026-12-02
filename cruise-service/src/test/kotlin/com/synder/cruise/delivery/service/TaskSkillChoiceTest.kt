package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.skills.domain.MappedSkill
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillStatus
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * When a task's choice of a phase's skills may change — the card's rule — and which skills it may turn off: only ones the
 * project offers the phase.
 */
class TaskSkillChoiceTest {
    private fun task(
        phase: DeliveryPhase,
        status: PhaseStatus,
    ) = DeliveryTask(issueKey = "ACME-7", summary = "Partial refunds", phases = "RESEARCH,PLAN,IMPLEMENT,REVIEW", phase = phase, phaseStatus = status)

    @Test
    fun `a phase the task skips, one done and the current one while it runs cannot change, and say why`() {
        val inPlan = task(DeliveryPhase.PLAN, PhaseStatus.RUNNING)

        assertThat(TaskSkillChoice.refusal(inPlan, DeliveryPhase.DESIGN)).isEqualTo("This task skips Design")
        assertThat(TaskSkillChoice.refusal(inPlan, DeliveryPhase.RESEARCH)).isEqualTo("Research is done: its skills cannot change now")
        assertThat(TaskSkillChoice.refusal(inPlan, DeliveryPhase.PLAN)).isEqualTo("Plan is running: its skills cannot change now")
        assertThat(TaskSkillChoice.refusal(inPlan, DeliveryPhase.IMPLEMENT)).isNull()
        assertThat(TaskSkillChoice.refusal(task(DeliveryPhase.DONE, PhaseStatus.COMPLETED), DeliveryPhase.REVIEW))
            .isEqualTo("Review is done: its skills cannot change now")
    }

    @Test
    fun `the current phase waiting for approval, failed or not started may change`() {
        for (status in listOf(PhaseStatus.WAITING_APPROVAL, PhaseStatus.FAILED, PhaseStatus.PENDING)) {
            assertThat(TaskSkillChoice.refusal(task(DeliveryPhase.PLAN, status), DeliveryPhase.PLAN)).describedAs("$status").isNull()
        }
    }

    @Test
    fun `a task turns off only skills the project offers the phase, and runs the phase without them`() {
        val offered = skill("investigate", SkillMode.OFFER)
        val required = skill("plan-eng-review", SkillMode.REQUIRE)
        val given = listOf(offered, required)

        assertThat(TaskSkillChoice.checked(DeliveryPhase.PLAN, listOf(offered.skillId, offered.skillId), given)).containsExactly(offered.skillId)
        assertThatThrownBy { TaskSkillChoice.checked(DeliveryPhase.PLAN, listOf(required.skillId), given) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("plan-eng-review is required by the project in Plan")
        val unknown = UUID.randomUUID()
        assertThatThrownBy { TaskSkillChoice.checked(DeliveryPhase.PLAN, listOf(unknown), given) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("A skill turned off is not one the project offers in Plan now: read the task again")
        assertThat(TaskSkillChoice.kept(given, setOf(offered.skillId, required.skillId))).containsExactly(required)
    }

    @Test
    fun `a phase the project gives no skill — the root project's, say — has none to turn off, and says so without an id`() {
        assertThatThrownBy { TaskSkillChoice.checked(DeliveryPhase.PLAN, listOf(UUID.randomUUID()), emptyList()) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("The project gives Plan no skill, so there is none to turn off")
        assertThat(TaskSkillChoice.checked(DeliveryPhase.PLAN, emptyList(), emptyList())).isEmpty()
    }

    private fun skill(
        name: String,
        mode: SkillMode,
    ) = MappedSkill(
        phase = DeliveryPhase.PLAN,
        mode = mode,
        skillId = UUID.randomUUID(),
        name = name,
        description = "What $name does.",
        collectionId = UUID.randomUUID(),
        collection = "gstack",
        path = name,
        status = SkillStatus.READY,
        needsTests = false,
        hasScripts = false,
    )
}
