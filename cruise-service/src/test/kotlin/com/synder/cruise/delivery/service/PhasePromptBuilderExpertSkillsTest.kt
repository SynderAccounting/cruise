package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class PhasePromptBuilderExpertSkillsTest {
    @Test
    fun `expertSkills exposes exactly the curated expert phases`() {
        val skills = PhasePromptBuilder.expertSkills()
        assertEquals(
            setOf(
                DeliveryPhase.RESEARCH,
                DeliveryPhase.DESIGN,
                DeliveryPhase.PLAN,
                DeliveryPhase.IMPLEMENT,
                DeliveryPhase.REVIEW,
            ),
            skills.keys,
            "Only the five curated phases should be exposed (no QA/DONE).",
        )
    }

    @Test
    fun `expertSkills lists the expected skill names per phase in order`() {
        val skills = PhasePromptBuilder.expertSkills()

        assertEquals(
            listOf(
                "/investigate",
                "/office-hours",
                "/learn",
                "superpowers:systematic-debugging",
                "superpowers:brainstorming",
            ),
            skills.getValue(DeliveryPhase.RESEARCH).map { it.name },
        )
        assertEquals(
            listOf(
                "/design-consultation",
                "/plan-design-review",
                "/design-shotgun",
                "/office-hours",
            ),
            skills.getValue(DeliveryPhase.DESIGN).map { it.name },
        )
        assertEquals(
            listOf(
                "/plan-eng-review",
                "/plan-ceo-review",
                "/plan-devex-review",
                "/autoplan",
                "/plan-tune",
                "superpowers:writing-plans",
                "superpowers:brainstorming",
            ),
            skills.getValue(DeliveryPhase.PLAN).map { it.name },
        )
        assertEquals(
            listOf(
                "/investigate",
                "/careful",
                "/qa",
                "/design-html",
                "/freeze",
                "superpowers:test-driven-development",
                "superpowers:executing-plans",
                "superpowers:using-git-worktrees",
            ),
            skills.getValue(DeliveryPhase.IMPLEMENT).map { it.name },
        )
        assertEquals(
            listOf(
                "/review",
                "/cso",
                "/codex",
                "/devex-review",
                "/design-review",
                "superpowers:requesting-code-review",
                "superpowers:receiving-code-review",
                "superpowers:verification-before-completion",
            ),
            skills.getValue(DeliveryPhase.REVIEW).map { it.name },
        )
    }

    @Test
    fun `source is derived from the skill name`() {
        val skills = PhasePromptBuilder.expertSkills()

        skills.values.flatten().forEach { skill ->
            val expected = if (skill.name.startsWith("superpowers:")) "superpowers" else "gstack"
            assertEquals(expected, skill.source, "source for ${skill.name} should be derived as $expected")
        }

        // Spot-check both branches explicitly.
        val research = skills.getValue(DeliveryPhase.RESEARCH).associateBy { it.name }
        assertEquals("gstack", research.getValue("/investigate").source)
        assertEquals("superpowers", research.getValue("superpowers:systematic-debugging").source)
    }

    @Test
    fun `every skill carries a non-blank description`() {
        val skills = PhasePromptBuilder.expertSkills()
        skills.values.flatten().forEach { skill ->
            assertTrue(skill.desc.isNotBlank(), "desc for ${skill.name} must not be blank")
        }
        // The exposed description is the verbose backend prompt text (the single source of truth).
        assertTrue(
            skills
                .getValue(DeliveryPhase.RESEARCH)
                .first { it.name == "/investigate" }
                .desc
                .startsWith("Systematic debugging"),
        )
    }

    @Test
    fun `only the five curated phases are present`() {
        val skills = PhasePromptBuilder.expertSkills()
        assertFalse(skills.containsKey(DeliveryPhase.TESTING))
        assertFalse(skills.containsKey(DeliveryPhase.DONE))
    }
}
