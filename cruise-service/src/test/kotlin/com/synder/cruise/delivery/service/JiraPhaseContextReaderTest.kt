package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraComment
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.sources.canonicalSourceSettings
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/** Kotlin-safe anyList(): a matcher that hands back null would NPE on a non-null parameter. */
private fun anyIds(): List<String> = anyList<String>() ?: emptyList()

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class JiraPhaseContextReaderTest {
    @Mock
    lateinit var jiraClient: JiraClient

    @Mock
    lateinit var jiraImageStore: JiraImageStore

    @Mock
    lateinit var settings: DeliverySettingsResolver

    private lateinit var reader: JiraPhaseContextReader

    @BeforeEach
    fun setUp() {
        reader = JiraPhaseContextReader(jiraClient, jiraImageStore, noFigma(), settings, canonicalSourceSettings())
        `when`(settings.getStringMap(DeliverySettingKeys.JIRA_CONTEXT_FIELDS, emptyMap())).thenReturn(emptyMap())
        `when`(jiraImageStore.download(anyString(), anyString(), anyString()))
            .thenReturn(JiraImages(paths = emptyList(), listed = 0, listFailed = false))
    }

    private fun withContextFields(map: Map<String, String>) {
        `when`(settings.getStringMap(DeliverySettingKeys.JIRA_CONTEXT_FIELDS, emptyMap())).thenReturn(map)
    }

    private fun task(phase: DeliveryPhase = DeliveryPhase.RESEARCH) =
        DeliveryTask(issueKey = "ACME-668", phase = phase, summary = "Short one-line title", issueType = "Task")

    private fun issue(description: String?) =
        JiraIssue(
            key = "ACME-668",
            summary = "Short one-line title",
            status = "In Progress",
            issueType = "Task",
            assignee = null,
            qaUsers = emptyList(),
            score = null,
            flagged = false,
            flagComment = null,
            parentKey = null,
            fixVersions = emptyList(),
            migrationConfigChanges = null,
            subtasks = emptyList(),
            timeSpentSeconds = null,
            aggregateTimeSpentSeconds = null,
            affectedProducts = emptyList(),
            affectedProjects = emptyList(),
            customFields = emptyMap(),
            description = description,
        )

    /**
     * The regression this whole change exists for: the context used to carry `issue.summary` in the
     * description slot, so every phase ran on the ticket's one-line title and the body was never seen.
     */
    @Test
    fun `the context carries the ticket description, not its summary`() {
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("As a user I want the Amazon report to show refunds, because ..."))

        val ctx = reader.read(task())!!

        assertThat(ctx.description).isEqualTo("As a user I want the Amazon report to show refunds, because ...")
        assertThat(ctx.description).isNotEqualTo("Short one-line title")
    }

    @Test
    fun `how much of the description was read is stated`() {
        val body = "x".repeat(1843)
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue(body))

        val ctx = reader.read(task())!!

        assertThat(ctx.sourceNotes).anyMatch { it.contains("1843 characters") && it.contains("complete") }
    }

    @Test
    fun `an oversized description is truncated and says so`() {
        val body = "y".repeat(JiraPhaseContextReader.MAX_DESCRIPTION_CHARS + 500)
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue(body))

        val ctx = reader.read(task())!!

        assertThat(ctx.description).hasSize(JiraPhaseContextReader.MAX_DESCRIPTION_CHARS)
        assertThat(ctx.sourceNotes).anyMatch { it.contains("TRUNCATED") }
    }

    @Test
    fun `an empty description is reported as empty rather than filled with the summary`() {
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("   "))

        val ctx = reader.read(task())!!

        assertThat(ctx.description).isNull()
        assertThat(ctx.sourceNotes).anyMatch { it.contains("EMPTY") }
    }

    /** A phase that ran on nothing must not look like one that read the whole ticket. */
    @Test
    fun `a Jira failure still yields a context that says Jira could not be read`() {
        `when`(jiraClient.getIssue("ACME-668")).thenThrow(RuntimeException("502 Bad Gateway"))

        val ctx = reader.read(task())!!

        assertThat(ctx.description).isNull()
        assertThat(ctx.sourceNotes).anyMatch { it.contains("could not be read") && it.contains("502") }
    }

    // ── Extra context fields (delivery.jira-context-fields) ─────────────────────

    @Test
    fun `configured extra fields become sections, in the map's order, and the notes account for them`() {
        withContextFields(linkedMapOf("customfield_10002" to "Technical details", "customfield_10003" to "Checklist"))
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("body"))
        `when`(jiraClient.getContextFields("ACME-668", listOf("customfield_10002", "customfield_10003")))
            .thenReturn(mapOf("customfield_10002" to "Use the bulk export API.", "customfield_10003" to "step 1"))

        val ctx = reader.read(task())!!

        assertThat(ctx.customSections).containsExactly(
            JiraContextSection("Technical details", "Use the bulk export API."),
            JiraContextSection("Checklist", "step 1"),
        )
        assertThat(ctx.sourceNotes).anyMatch { it.contains("Technical details") && it.contains("complete") }
    }

    @Test
    fun `a configured field that is empty in Jira is said to be empty, not silently skipped`() {
        withContextFields(mapOf("customfield_10002" to "Technical details"))
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("body"))
        `when`(jiraClient.getContextFields("ACME-668", listOf("customfield_10002"))).thenReturn(emptyMap())

        val ctx = reader.read(task())!!

        assertThat(ctx.customSections).isEmpty()
        assertThat(ctx.sourceNotes).anyMatch { it.contains("Technical details") && it.contains("EMPTY") }
    }

    @Test
    fun `an oversized extra field is truncated like the description`() {
        withContextFields(mapOf("customfield_10002" to "Technical details"))
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("body"))
        `when`(jiraClient.getContextFields("ACME-668", listOf("customfield_10002")))
            .thenReturn(mapOf("customfield_10002" to "z".repeat(JiraPhaseContextReader.MAX_DESCRIPTION_CHARS + 1)))

        val ctx = reader.read(task())!!

        assertThat(ctx.customSections.single().text).hasSize(JiraPhaseContextReader.MAX_DESCRIPTION_CHARS)
        assertThat(ctx.sourceNotes).anyMatch { it.contains("Technical details") && it.contains("TRUNCATED") }
    }

    @Test
    fun `a failed extra-fields read costs the sections, not the description, and is said out loud`() {
        withContextFields(mapOf("customfield_10002" to "Technical details"))
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("body"))
        `when`(jiraClient.getContextFields(anyString(), anyIds())).thenThrow(RuntimeException("503"))

        val ctx = reader.read(task())!!

        assertThat(ctx.description).isEqualTo("body")
        assertThat(ctx.customSections).isEmpty()
        assertThat(ctx.sourceNotes).anyMatch { it.contains("Technical details") && it.contains("could not be read") }
    }

    @Test
    fun `nothing configured — the extra-fields request is never made`() {
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("body"))

        reader.read(task())!!

        verify(jiraClient, never()).getContextFields(anyString(), anyIds())
    }

    // ── Description links ───────────────────────────────────────────────────────

    /**
     * The cheap half of reading a linked resource: the portal names the links and says whose job it is to
     * open them. A URL sitting mid-paragraph reads as decoration; a section headed by an instruction does not.
     */
    @Test
    fun `the links in the body become a section that tells the agent to fetch them`() {
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("The contract is at https://docs.example.com/api/refunds — follow it."))

        val ctx = reader.read(task())!!

        val section = ctx.customSections.single { it.label == "Description links" }
        assertThat(section.text).contains("https://docs.example.com/api/refunds")
        assertThat(section.text).contains("WebFetch")
        assertThat(ctx.sourceNotes).anyMatch { it.startsWith("Description links:") && it.contains("1") }
    }

    /** Designs keep their own path: fetched by the portal with its token, not by an agent over plain HTTP. */
    @Test
    fun `a Figma link is not repeated as a link for the agent to fetch`() {
        `when`(jiraClient.getIssue("ACME-668"))
            .thenReturn(issue("mock: https://www.figma.com/design/AbCdEf123456/Checkout?node-id=1-23"))

        val ctx = reader.read(task())!!

        assertThat(ctx.customSections.map { it.label }).doesNotContain("Description links")
        assertThat(ctx.sourceNotes).noneMatch { it.startsWith("Description links:") }
    }

    @Test
    fun `a body that links nothing gets no section and no note`() {
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("Refunds must be excluded from the total."))

        val ctx = reader.read(task())!!

        assertThat(ctx.customSections.map { it.label }).doesNotContain("Description links")
        assertThat(ctx.sourceNotes).noneMatch { it.startsWith("Description links:") }
    }

    /** A body that links a hundred pages would spend the phase fetching them; the cut is stated, never silent. */
    @Test
    fun `more links than a phase can usefully fetch are capped and the cut is stated`() {
        val many = (1..JiraPhaseContextReader.MAX_DESCRIPTION_LINKS + 5).joinToString(" ") { "https://docs.example.com/page/$it" }
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue(many))

        val ctx = reader.read(task())!!

        val listed =
            ctx.customSections
                .single { it.label == "Description links" }
                .text
                .lines()
                .filter { it.startsWith("- ") }
        assertThat(listed).hasSize(JiraPhaseContextReader.MAX_DESCRIPTION_LINKS)
        assertThat(ctx.sourceNotes).anyMatch {
            it.startsWith("Description links:") &&
                it.contains("${JiraPhaseContextReader.MAX_DESCRIPTION_LINKS + 5}") &&
                it.contains("${JiraPhaseContextReader.MAX_DESCRIPTION_LINKS}")
        }
    }

    @Test
    fun `image attachment paths are carried into the context`() {
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("body"))
        `when`(jiraImageStore.download(anyString(), anyString(), anyString()))
            .thenReturn(JiraImages(paths = listOf("/repos/.jira-scratch/ACME-668/0-mock.png"), listed = 1, listFailed = false))

        val ctx = reader.read(task())!!

        assertThat(ctx.attachmentPaths).containsExactly("/repos/.jira-scratch/ACME-668/0-mock.png")
        assertThat(ctx.sourceNotes).anyMatch { it.contains("1 fetched") }
    }

    /** REVIEW renders no Jira block, so reading Jira (and downloading megabytes) there is pure waste. */
    @Test
    fun `a phase with no Jira block reads nothing at all`() {
        assertThat(reader.read(task(DeliveryPhase.REVIEW))).isNull()

        verify(jiraClient, never()).getIssue(anyString())
        verify(jiraClient, never()).getComments(anyString(), anyInt())
        verify(jiraImageStore, never()).download(anyString(), anyString(), anyString())
    }

    private fun comment(
        text: String,
        author: String = "Anna (QA)",
    ) = JiraComment(author = author, created = Instant.parse("2026-08-01T10:00:00Z"), text = text)

    /** Requirements keep arriving as comments; a phase that never sees them plans against a stale ticket. */
    @Test
    fun `the ticket's comments are carried into the context`() {
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("body"))
        `when`(jiraClient.getComments(anyString(), anyInt()))
            .thenReturn(listOf(comment("Refunds must be excluded from the total"), comment("Agreed, ship it that way")))

        val ctx = reader.read(task())!!

        assertThat(ctx.comments.map { it.text })
            .containsExactly("Refunds must be excluded from the total", "Agreed, ship it that way")
    }

    /** The portal comments on every PR it opens; feeding those back to the agent is noise, not context. */
    @Test
    fun `the portal's own bot comments are dropped`() {
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("body"))
        `when`(jiraClient.getComments(anyString(), anyInt()))
            .thenReturn(
                listOf(
                    comment("Refunds must be excluded from the total"),
                    comment("Cruise Developer: PR created in backend — https://github.com/x/y/pull/1", author = "Cruise Developer"),
                ),
            )

        val ctx = reader.read(task())!!

        assertThat(ctx.comments.map { it.text }).containsExactly("Refunds must be excluded from the total")
    }

    @Test
    fun `how many comments were read is stated`() {
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("body"))
        `when`(jiraClient.getComments(anyString(), anyInt()))
            .thenReturn(listOf(comment("one"), comment("two")))

        val ctx = reader.read(task())!!

        assertThat(ctx.sourceNotes).anyMatch { it.startsWith("Comments:") && it.contains("2") }
    }

    /** "No comments" and "comments not given to me" must not look the same to the agent. */
    @Test
    fun `a ticket without comments says so`() {
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("body"))
        `when`(jiraClient.getComments(anyString(), anyInt())).thenReturn(emptyList())

        val ctx = reader.read(task())!!

        assertThat(ctx.comments).isEmpty()
        assertThat(ctx.sourceNotes).anyMatch { it.startsWith("Comments:") && it.contains("NONE") }
    }

    /**
     * A chat can sit on any phase, including REVIEW and QA, and renders no phase prompt — so the
     * phase gate above must not decide whether it gets the ticket. It also runs on every turn, which is why
     * it never downloads attachments: megabytes per message for images nobody asked for.
     */
    @Test
    fun `a chat read ignores the phase gate and downloads no attachments`() {
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("As a user I want refunds in the report"))
        `when`(jiraClient.getComments(anyString(), anyInt())).thenReturn(listOf(comment("Exclude refunds from the total")))

        val ctx = reader.readForChat("ACME-668")

        assertThat(ctx.description).isEqualTo("As a user I want refunds in the report")
        assertThat(ctx.comments.map { it.text }).containsExactly("Exclude refunds from the total")
        assertThat(ctx.attachmentPaths).isEmpty()
        verify(jiraImageStore, never()).download(anyString(), anyString(), anyString())
    }

    @Test
    fun `a chat read that Jira refuses says so rather than looking like an empty ticket`() {
        `when`(jiraClient.getIssue("ACME-668")).thenThrow(RuntimeException("502 Bad Gateway"))

        val ctx = reader.readForChat("ACME-668")

        assertThat(ctx.description).isNull()
        assertThat(ctx.sourceNotes).anyMatch { it.contains("could not be read") && it.contains("502") }
    }

    @Test
    fun `a comment read failure keeps the description and is stated`() {
        `when`(jiraClient.getIssue("ACME-668")).thenReturn(issue("body"))
        `when`(jiraClient.getComments(anyString(), anyInt())).thenThrow(RuntimeException("403 Forbidden"))

        val ctx = reader.read(task())!!

        assertThat(ctx.description).isEqualTo("body")
        assertThat(ctx.comments).isEmpty()
        assertThat(ctx.sourceNotes).anyMatch { it.startsWith("Comments:") && it.contains("could not be read") && it.contains("403") }
    }
}
