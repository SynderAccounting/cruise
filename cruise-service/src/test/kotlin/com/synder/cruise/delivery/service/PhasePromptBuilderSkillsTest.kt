package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.skills.domain.MappedSkill
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillStatus
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A phase's skills in its prompt: the project's mapping for the phase, while the task runs the phase with its skills on a
 * Claude session — the required ones and the offered ones in two groups, one line each, installed skills only, a skill that
 * needs tests left out while the project's sessions run none — followed by how to report what a skill found.
 */
class PhasePromptBuilderSkillsTest {
    private val required = mapped("writing-plans", "A step-by-step plan\n  with tests and a definition of done.", SkillMode.REQUIRE)
    private val offered = mapped("plan-eng-review", "Engineering review of the plan.", SkillMode.OFFER)
    private val testDriven = mapped("test-driven-development", "A failing test before every change.", SkillMode.OFFER, needsTests = true)
    private val broken = mapped("broken", "Not installed.", SkillMode.REQUIRE, status = SkillStatus.FAILED)

    @Test
    fun `the phase's required and offered skills are listed in two groups, one line each, with how to report what they found`() {
        val prompt = prompt(DeliveryPhase.PLAN, listOf(required, offered, testDriven, broken))

        assertThat(prompt).contains(PhasePromptBuilder.SKILLS_HEADING)
        assertThat(prompt).contains("Use these skills in this phase:\n- `writing-plans` — A step-by-step plan with tests and a definition of done.\n")
        assertThat(prompt).contains(
            "Use one when the task fits:\n- `plan-eng-review` — Engineering review of the plan.\n- `test-driven-development` — A failing test before every change.\n",
        )
        assertThat(prompt).doesNotContain("`broken`")
        assertThat(prompt).contains("=== SKILL INSIGHT ===", "source: <skill-name>", "=== END INSIGHT ===")
        assertThat(prompt).doesNotContain("gstack", "superpowers")
    }

    @Test
    fun `a skill built around tests is left out while the project's sessions run none`() {
        val prompt = prompt(DeliveryPhase.IMPLEMENT, listOf(testDriven, offered), runTests = false)

        assertThat(prompt).doesNotContain("`test-driven-development`").contains("`plan-eng-review`")
        assertThat(prompt).doesNotContain("Use these skills in this phase:")
    }

    @Test
    fun `no block without a usable skill, with the phase's skills off, or on another engine than Claude`() {
        val none = prompt(DeliveryPhase.PLAN, emptyList())

        assertThat(none).doesNotContain(PhasePromptBuilder.SKILLS_HEADING)
        assertThat(prompt(DeliveryPhase.PLAN, listOf(required), skillsOn = false)).isEqualTo(none)
        assertThat(prompt(DeliveryPhase.PLAN, listOf(required), engineId = EngineId.CODEX)).doesNotContain(PhasePromptBuilder.SKILLS_HEADING)
        assertThat(prompt(DeliveryPhase.PLAN, listOf(broken))).isEqualTo(none)
        assertThat(
            prompt(DeliveryPhase.PLAN, listOf(testDriven), runTests = false),
        ).isEqualTo(prompt(DeliveryPhase.PLAN, emptyList(), runTests = false))
    }

    @Test
    fun `a long description is cut to one readable line`() {
        val long = mapped("investigate", "Reproduce, isolate and prove the cause. ".repeat(40), SkillMode.OFFER)

        val line = prompt(DeliveryPhase.RESEARCH, listOf(long)).lines().single { it.startsWith("- `investigate`") }

        assertThat(line.length).isLessThan(560)
        assertThat(line).endsWith("…")
    }

    private fun prompt(
        phase: DeliveryPhase,
        skills: List<MappedSkill>,
        skillsOn: Boolean = true,
        engineId: EngineId = EngineId.CLAUDE,
        runTests: Boolean = true,
    ): String {
        val task = DeliveryTask(issueKey = "ACME-7", summary = "Partial refunds", phase = phase)
        return PhasePromptBuilder.buildPrompt(
            task = task,
            target = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "backend", branch = "ACME-7-AI-refunds"),
            skillsOn = skillsOn,
            phaseSkills = skills.map { it.copy(phase = phase) },
            engineId = engineId,
            runTests = runTests,
            commitDocuments = true,
        )
    }

    private fun mapped(
        name: String,
        description: String,
        mode: SkillMode,
        needsTests: Boolean = false,
        status: SkillStatus = SkillStatus.READY,
    ) = MappedSkill(
        phase = DeliveryPhase.PLAN,
        mode = mode,
        skillId = UUID.randomUUID(),
        name = name,
        description = description,
        collectionId = UUID.randomUUID(),
        collection = "gstack",
        path = name,
        status = status,
        needsTests = needsTests,
        hasScripts = false,
    )
}
