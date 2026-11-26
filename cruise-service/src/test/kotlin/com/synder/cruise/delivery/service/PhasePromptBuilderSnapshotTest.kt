package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.config.HandoverFields
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.Integration
import com.synder.cruise.integration.jira.JiraComment
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A phase reading the snapshot of its task's sources keeps the Jira excerpt as it is and reads the snapshot besides it. */
class PhasePromptBuilderSnapshotTest {
    private fun task(phase: DeliveryPhase) =
        DeliveryTask(issueKey = "ACME-668", phase = phase, summary = "Amazon report is missing refunds").apply {
            phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW"
        }

    private fun target() = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "backend", branch = "ACME-668-AI-amazon")

    private val excerpt =
        JiraContext(
            description = "Full ticket body: the Amazon report must include refunded orders.",
            acceptanceCriteria = null,
            issueType = "Task",
            affectedProducts = null,
            priority = null,
            customSections = listOf(JiraContextSection(PhasePromptBuilder.DESCRIPTION_LINKS_LABEL, "- https://example.com/spec")),
            attachmentPaths = listOf("/opt/repos/.jira-scratch/ACME-668/0-mock.png"),
            comments =
                listOf(
                    JiraComment(author = "kate", created = Instant.parse("2026-10-17T12:00:00Z"), text = "Refunds must show as negative lines."),
                ),
            sourceNotes = listOf("Description: 61 characters, complete."),
        )

    private fun snapshot(staleSince: Instant? = null) =
        PhaseSnapshot(
            number = 3,
            status = SnapshotStatus.READY,
            dir = Path.of("/opt/repos/.sources/ACME-668/snap-3"),
            collectedAt = Instant.parse("2026-10-18T09:00:00Z"),
            staleSince = staleSince,
        )

    private fun prompt(
        phase: DeliveryPhase,
        snapshot: PhaseSnapshot? = snapshot(),
    ) = PhasePromptBuilder.buildPrompt(task = task(phase), target = target(), jiraContext = excerpt, snapshot = snapshot, commitDocuments = true)

    @Test
    fun `a phase reading the snapshot keeps the excerpt as it is and adds the sources after it`() {
        for (phase in listOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT)) {
            val p = prompt(phase)

            assertThat(p).`as`("phase $phase").contains(
                "JIRA ISSUE: ACME-668",
                "DESCRIPTION:",
                "the Amazon report must include refunded orders",
                "RECENT JIRA COMMENTS",
                "WHAT THE PORTAL READ FROM JIRA",
                "TASK SOURCES — beyond the excerpt above, everything the portal collected about ACME-668, in snapshot 3 " +
                    "(collected 2026-10-18 09:00 UTC):",
                "/opt/repos/.sources/ACME-668/snap-3/ticket.md",
                "where the two differ, the excerpt is the newer",
            )
            assertThat(p).`as`("phase $phase").doesNotContain("OPEN THE LINKS THE TICKET GAVE YOU")
        }
    }

    @Test
    fun `the first phase reading the snapshot records the Jira input and names the snapshot`() {
        val first = prompt(DeliveryPhase.RESEARCH)

        assertThat(first).contains(
            "RECORD THE JIRA INPUT YOU WERE GIVEN",
            "## Jira Input",
            "Repeat, verbatim, the lines from \"WHAT THE PORTAL READ FROM JIRA\" above.",
            "Name the snapshot you read (TASK SOURCES above)",
        )
        assertThat(first).doesNotContain("RECORD THE SOURCES YOU WERE GIVEN")
        assertThat(prompt(DeliveryPhase.PLAN)).doesNotContain("RECORD THE JIRA INPUT YOU WERE GIVEN", "## Jira Input")
    }

    @Test
    fun `Research reading the snapshot is asked for the conflicts section`() {
        val research = prompt(DeliveryPhase.RESEARCH)

        assertThat(research).contains(
            "NAME THE CONFLICTS BETWEEN THE SOURCES",
            "## Open questions and conflicts",
            "- Conflict: <A> (<source>) vs <B> (<source>) — <what it changes> — proceeding with: <reading>",
            "None found.",
        )
        assertThat(prompt(DeliveryPhase.DESIGN)).doesNotContain("NAME THE CONFLICTS BETWEEN THE SOURCES")
        assertThat(prompt(DeliveryPhase.RESEARCH, snapshot = null)).doesNotContain("NAME THE CONFLICTS BETWEEN THE SOURCES")
    }

    @Test
    fun `the excerpt's everything is the live read alone, and which links are fetched is said plainly`() {
        assertThat(prompt(DeliveryPhase.DESIGN)).contains(
            "\"Everything\" in the excerpt above means that live read alone: this snapshot was given to you too",
            "What the ticket links to on Jira, Figma, Confluence or the data API is here, not on the web",
            "Any other link, such as a public web page, is not in the snapshot: fetch it (WebFetch) when the work needs it.",
        )
        assertThat(prompt(DeliveryPhase.RESEARCH)).contains(
            "Never write a Conflict line to say there is none",
            "A newer comment that deliberately changes the description settles it",
        )
        // The line that names Jira Input does not read as a heading once the template is trimmed.
        assertThat(prompt(DeliveryPhase.RESEARCH).lines()).noneMatch { it.startsWith("## Jira Input when") }
    }

    /** The data API is restricted: an organization it is not available to is told nothing of it. */
    @Test
    fun `the sources named are the connectors the organization may use`() {
        val withoutDataApi = snapshot().copy(connectors = Integration.SNAPSHOT_CONNECTORS - Integration.DATA_API)
        val onlyFigma = snapshot().copy(connectors = setOf(Integration.FIGMA))

        assertThat(prompt(DeliveryPhase.DESIGN, withoutDataApi))
            .contains(
                "the Jira issues, Figma designs, Confluence pages and log lines the ticket links to",
                "What the ticket links to on Jira, Figma or Confluence is here, not on the web",
            ).doesNotContain("API data", "data API")
        assertThat(prompt(DeliveryPhase.REVIEW, onlyFigma))
            .contains("the Jira issues and Figma designs the ticket links to", "You have no access to Jira or Figma yourself")
        assertThat(prompt(DeliveryPhase.DESIGN))
            .contains("the Jira issues, Figma designs, Confluence pages, API data and log lines the ticket links to")
    }

    /** The data API's section names the product whose data it reads: the prompts call its sources after it. */
    @Test
    fun `the data API's sources are named after the product its section names`() {
        val named = snapshot().copy(dataApiName = "Acme")

        assertThat(prompt(DeliveryPhase.DESIGN, named))
            .contains(
                "the Jira issues, Figma designs, Confluence pages, Acme data and log lines the ticket links to",
                "What the ticket links to on Jira, Figma, Confluence or Acme is here, not on the web",
            ).doesNotContain("API data", "the data API")
    }

    @Test
    fun `a stale snapshot says the excerpt is current`() {
        assertThat(prompt(DeliveryPhase.RESEARCH, snapshot(staleSince = Instant.parse("2026-10-18T10:30:00Z"))))
            .contains(
                "Jira changed after this snapshot was collected (noticed 2026-10-18 10:30 UTC)",
                "the excerpt above is current, but the snapshot's ticket.md and what it links to may be older",
            )
        assertThat(prompt(DeliveryPhase.RESEARCH)).doesNotContain("Jira changed after this snapshot")
    }

    @Test
    fun `Review still appends the sources block as before`() {
        val review = prompt(DeliveryPhase.REVIEW)

        assertThat(review).contains("TASK SOURCES — everything the portal collected about ACME-668")
        assertThat(review.indexOf("TASK SOURCES")).isGreaterThan(review.indexOf("starting the REVIEW phase for Jira issue ACME-668"))
    }

    @Test
    fun `with no Jira context the snapshot alone is read as before`() {
        val p =
            PhasePromptBuilder.buildPrompt(
                task = task(DeliveryPhase.RESEARCH),
                target = target(),
                jiraContext = null,
                snapshot = snapshot(),
                commitDocuments = true,
            )

        assertThat(p).contains(
            "TASK SOURCES — everything the portal collected about ACME-668, in snapshot 3 (collected 2026-10-18 09:00 UTC):",
            "RECORD THE SOURCES YOU WERE GIVEN",
        )
    }

    @Test
    fun `a session other than a phase's own is pointed at the snapshot of the task it works for`() {
        val pointer = PhasePromptBuilder.buildSourcesPointer("ACME-668", snapshot(staleSince = Instant.parse("2026-10-18T10:30:00Z")))

        assertThat(pointer).startsWith(
            "TASK SOURCES — everything the portal collected about ACME-668, the task this work belongs to, in snapshot 3 " +
                "(collected 2026-10-18 09:00 UTC); open it when the work needs the ticket in full:\n" +
                "- /opt/repos/.sources/ACME-668/snap-3/ticket.md — the whole Jira issue",
        )
        assertThat(pointer).contains("Read it; never write into it.", "Jira changed after this snapshot was collected (noticed 2026-10-18 10:30 UTC)")
    }

    @Test
    fun `the QA hand-over is pointed at the snapshot next to the ticket, and only when there is one`() {
        val repos = emptyList<PhasePromptBuilder.JiraHandoverRepo>()
        val fields =
            HandoverFields(
                mapOf(HandoverField.QA_NOTES to "customfield_10001"),
            )
        val with = PhasePromptBuilder.buildJiraHandoverPrompt("ACME-668", "Amazon refunds", excerpt, repos, fields, snapshot())
        val without = PhasePromptBuilder.buildJiraHandoverPrompt("ACME-668", "Amazon refunds", excerpt, repos, fields)

        assertThat(with.indexOf("TASK SOURCES")).isBetween(with.indexOf("THE TICKET"), with.indexOf("THE PULL REQUESTS"))
        assertThat(without).doesNotContain("TASK SOURCES")
        assertThat(with.replace("\n" + PhasePromptBuilder.buildSourcesPointer("ACME-668", snapshot()) + "\n", "")).isEqualTo(without)
    }

    @Test
    fun `without a snapshot the phase reads the excerpt, as before`() {
        val p = prompt(DeliveryPhase.RESEARCH, snapshot = null)

        assertThat(p).contains("DESCRIPTION:", "the Amazon report must include refunded orders", "## Jira Input")
        assertThat(p).doesNotContain("TASK SOURCES", "RECORD THE SOURCES YOU WERE GIVEN")
        assertThat(prompt(DeliveryPhase.REVIEW, snapshot = null)).doesNotContain("TASK SOURCES")
    }
}
