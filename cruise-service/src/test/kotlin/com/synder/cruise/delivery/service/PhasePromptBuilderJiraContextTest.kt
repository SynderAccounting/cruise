package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.jira.JiraComment
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PhasePromptBuilderJiraContextTest {
    private fun task(
        phase: DeliveryPhase,
        phases: String = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW",
    ) = DeliveryTask(issueKey = "ACME-668", phase = phase, summary = "Amazon report is missing refunds").apply {
        this.phases = phases
    }

    private fun target() = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "backend", branch = "ACME-668-AI-amazon")

    private fun context(
        description: String? = "Full ticket body: the Amazon report must include refunded orders.",
        attachments: List<String> = emptyList(),
        notes: List<String> = listOf("Description: 61 characters, complete."),
        comments: List<JiraComment> = emptyList(),
        customSections: List<JiraContextSection> = emptyList(),
    ) = JiraContext(
        description = description,
        acceptanceCriteria = null,
        issueType = "Task",
        affectedProducts = null,
        priority = null,
        customSections = customSections,
        attachmentPaths = attachments,
        sourceNotes = notes,
        comments = comments,
    )

    private fun prompt(
        phase: DeliveryPhase,
        ctx: JiraContext = context(),
        phases: String = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW",
    ) = PhasePromptBuilder.buildPrompt(task = task(phase, phases), target = target(), jiraContext = ctx, commitDocuments = true)

    @Test
    fun `the ticket body reaches the agent, not just the one-line summary`() {
        val p = prompt(DeliveryPhase.RESEARCH)

        assertThat(p).contains("DESCRIPTION:")
        assertThat(p).contains("the Amazon report must include refunded orders")
    }

    /** The issue view's other tabs are just fields; a mapped field renders like the first-class text it is. */
    @Test
    fun `a configured extra field renders under its own heading, next to the description`() {
        val p =
            prompt(
                DeliveryPhase.RESEARCH,
                context(customSections = listOf(JiraContextSection("Technical details", "Use the bulk export API, batch size 500."))),
            )

        assertThat(p).contains("TECHNICAL DETAILS:")
        assertThat(p).contains("Use the bulk export API, batch size 500.")
        // Requirements text belongs with the description, before the ticket's discussion.
        assertThat(p.indexOf("TECHNICAL DETAILS:")).isGreaterThan(p.indexOf("DESCRIPTION:"))
    }

    @Test
    fun `downloaded attachment paths are handed over as absolute paths to open`() {
        val p = prompt(DeliveryPhase.DESIGN, context(attachments = listOf("/opt/repos/.jira-scratch/ACME-668/0-mock.png")))

        assertThat(p).contains("/opt/repos/.jira-scratch/ACME-668/0-mock.png")
        assertThat(p.lowercase()).contains("attachment")
    }

    /** The anti-guessing device: the agent is told exactly what the portal read, so it never reports on
     *  Jira's contents from imagination. */
    @Test
    fun `what the portal read is stated in the prompt`() {
        val p =
            prompt(
                DeliveryPhase.RESEARCH,
                context(notes = listOf("Description: 1843 characters, complete.", "Image attachments: 2 fetched and saved to disk.")),
            )

        assertThat(p).contains("Description: 1843 characters, complete.")
        assertThat(p).contains("Image attachments: 2 fetched and saved to disk.")
        assertThat(p).contains("no direct access to Jira")
    }

    @Test
    fun `the first phase of the task is told to record the Jira input it got`() {
        val p = prompt(DeliveryPhase.RESEARCH)

        assertThat(p).contains("## Jira Input")
    }

    @Test
    fun `a later phase is not told to record it again`() {
        val p = prompt(DeliveryPhase.IMPLEMENT)

        assertThat(p).doesNotContain("## Jira Input")
    }

    /** The first phase is per-issue-type, not always RESEARCH — the instruction follows the snapshot. */
    @Test
    fun `the first phase is read from the task's own phase list`() {
        val p = prompt(DeliveryPhase.IMPLEMENT, phases = "IMPLEMENT,REVIEW")

        assertThat(p).contains("## Jira Input")
    }

    @Test
    fun `REVIEW carries no Jira context block at all`() {
        val p = prompt(DeliveryPhase.REVIEW)

        assertThat(p).doesNotContain("DESCRIPTION:")
        assertThat(p).doesNotContain("## Jira Input")
    }

    /** Half of a ticket's requirements live in its discussion — the phase must read them too. */
    @Test
    fun `the ticket's discussion reaches the agent`() {
        val p =
            prompt(
                DeliveryPhase.PLAN,
                context(
                    comments =
                        listOf(
                            JiraComment(
                                author = "Anna (QA)",
                                created = Instant.parse("2026-08-01T09:30:00Z"),
                                text = "Refunds must be excluded from the total",
                            ),
                        ),
                ),
            )

        assertThat(p).contains("JIRA COMMENTS")
        assertThat(p).contains("Anna (QA)")
        assertThat(p).contains("Refunds must be excluded from the total")
        assertThat(p).contains("2026-08-01 09:30")
    }

    @Test
    fun `a ticket without comments renders no comments section`() {
        val p = prompt(DeliveryPhase.PLAN)

        assertThat(p).doesNotContain("JIRA COMMENTS")
    }

    // ── The links the ticket points at ──────────────────────────────────────────

    private fun linkedContext() =
        context(
            customSections =
                listOf(
                    JiraContextSection(
                        PhasePromptBuilder.DESCRIPTION_LINKS_LABEL,
                        "- https://docs.example.com/api/refunds",
                    ),
                ),
        )

    /**
     * Listing the links only makes them visible; a phase that writes its document without opening them is
     * indistinguishable from one that opened them and learnt nothing. So the fetch is a step, and its
     * outcome is a section of the deliverable.
     */
    @Test
    fun `a phase that was given links is told to fetch them before writing, and to record each outcome`() {
        val p = prompt(DeliveryPhase.RESEARCH, linkedContext())

        assertThat(p).contains("WebFetch")
        assertThat(p).contains("docs/ACME-668/research.md")
        assertThat(p).contains("## Linked Sources")
        assertThat(p).contains("COULD NOT READ")
    }

    @Test
    fun `the instruction names the document of the phase that is running`() {
        assertThat(prompt(DeliveryPhase.DESIGN, linkedContext())).contains("docs/ACME-668/design.md")
        assertThat(prompt(DeliveryPhase.PLAN, linkedContext())).contains("docs/ACME-668/plan.md")
    }

    @Test
    fun `a ticket that links nothing is not told to fetch anything`() {
        val p = prompt(DeliveryPhase.RESEARCH)

        assertThat(p).doesNotContain("## Linked Sources")
    }

    /** IMPLEMENT writes code, not a document: the links were read and recorded by the phases before it. */
    @Test
    fun `IMPLEMENT is not asked to read the links again`() {
        val p = prompt(DeliveryPhase.IMPLEMENT, linkedContext())

        assertThat(p).contains(PhasePromptBuilder.DESCRIPTION_LINKS_LABEL.uppercase())
        assertThat(p).doesNotContain("## Linked Sources")
    }

    @Test
    fun `usesJiraContext marks exactly the phases whose prompt renders the block`() {
        assertThat(PhasePromptBuilder.usesJiraContext(DeliveryPhase.RESEARCH)).isTrue()
        assertThat(PhasePromptBuilder.usesJiraContext(DeliveryPhase.DESIGN)).isTrue()
        assertThat(PhasePromptBuilder.usesJiraContext(DeliveryPhase.PLAN)).isTrue()
        assertThat(PhasePromptBuilder.usesJiraContext(DeliveryPhase.IMPLEMENT)).isTrue()
        assertThat(PhasePromptBuilder.usesJiraContext(DeliveryPhase.REVIEW)).isFalse()
        assertThat(PhasePromptBuilder.usesJiraContext(DeliveryPhase.TESTING)).isFalse()
        assertThat(PhasePromptBuilder.usesJiraContext(DeliveryPhase.DONE)).isFalse()
    }
}
