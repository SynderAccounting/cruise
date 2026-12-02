package com.synder.cruise.delivery.domain

import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What an agent says it has: kept clean and bounded, and matched against library skills by name, a plugin's too. */
class ReportedSkillsTest {
    @Test
    fun `names are kept without control characters or blanks, each cut, at most five hundred, once each`() {
        val long = "x".repeat(ReportedSkills.MAX_NAME_LENGTH + 50)

        assertThat(ReportedSkills.kept(listOf(" investigate ", "re\u0000view\n", "", null, "   ", "investigate", long)))
            .containsExactly("investigate", "review", "x".repeat(ReportedSkills.MAX_NAME_LENGTH))
        assertThat(ReportedSkills.kept((1..ReportedSkills.MAX_NAMES + 20).map { "skill-$it" })).hasSize(ReportedSkills.MAX_NAMES)
        assertThat(ReportedSkills.kept(null)).isEmpty()
    }

    @Test
    fun `a library skill is had by its name or as a plugin's, in any case`() {
        val reported = ReportedSkills(listOf("Investigate", "superpowers:brainstorming"), "anthropic", Instant.now())

        assertThat(reported.lacks(listOf("investigate", "brainstorming", "review", "superpowers"))).containsExactly("review", "superpowers")
    }

    @Test
    fun `an agent that never reported has no report, and one that did has what it kept`() {
        val agent = DeliveryAgent(name = "implement-bot-1", ownerEmail = "kate@acme.example", phases = "IMPLEMENT")
        assertThat(ReportedSkills.of(agent)).isNull()

        val at = Instant.parse("2026-12-02T10:00:00Z")
        agent.reportedSkills = "investigate\nreview"
        agent.reportedEngine = "anthropic"
        agent.skillsReportedAt = at

        assertThat(ReportedSkills.of(agent)).isEqualTo(ReportedSkills(listOf("investigate", "review"), "anthropic", at))
        agent.reportedSkills = ""
        assertThat(ReportedSkills.of(agent)?.names).describedAs("an engine alone").isEmpty()
    }
}
