package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.config.HandoverFields
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The QA hand-over prompt asks for content; [JiraHandoverComposer] owns the shape. What ties the two together — the
 * keys and the item limits — is pinned here, so neither can drift from the other unnoticed.
 */
class PhasePromptBuilderJiraHandoverTest {
    private val jira =
        JiraContext(
            description = "Put the refund reason into the credit memo's memo.",
            acceptanceCriteria = "A refund with a reason shows it in the memo.",
            issueType = "Task",
            affectedProducts = null,
            priority = "Medium",
        )

    private fun repo(docs: Map<String, String> = mapOf("implement.md" to "# Executive Summary\nDone.")) =
        PhasePromptBuilder.JiraHandoverRepo(
            repo = "core",
            prNumber = 7602,
            baseBranch = "production",
            diffFile = "core.diff",
            diffTruncated = false,
            codeDir = "/opt/repos/.worktrees/ACME-1310-AI-x/core",
            docs = docs,
        )

    private val bothFields =
        HandoverFields(mapOf(HandoverField.QA_NOTES to "customfield_10002", HandoverField.MIGRATION_CONFIG to "customfield_10003"))

    private fun prompt(
        jiraContext: JiraContext? = jira,
        repos: List<PhasePromptBuilder.JiraHandoverRepo> = listOf(repo()),
        fields: HandoverFields = bothFields,
        readsByShell: Boolean = false,
        qaFollows: Boolean = true,
    ) = PhasePromptBuilder.buildJiraHandoverPrompt(
        "ACME-1310",
        "Amazon refunds: reason in the memo",
        jiraContext,
        repos,
        fields,
        readsByShell = readsByShell,
        qaFollows = qaFollows,
    )

    @Test
    fun `the session is told it can only read, and given the ticket, the changes and the code`() {
        val p = prompt()

        assertThat(p).contains("You can read files and nothing else")
        assertThat(p).contains("JIRA ISSUE: ACME-1310", "Put the refund reason into the credit memo's memo.", "ACCEPTANCE CRITERIA:")
        assertThat(p).contains("- core: pull request #7602, base production. Change: core.diff. Code: /opt/repos/.worktrees/ACME-1310-AI-x/core")
        assertThat(p).contains("=== core/implement.md ===\n# Executive Summary\nDone.")
    }

    /** Codex and Gemini read by their shell, in repositories the sandbox shows read-only: "you cannot run commands" is not theirs. */
    @Test
    fun `a session that reads by its shell is told so, and still told to change nothing`() {
        val p = prompt(readsByShell = true)

        assertThat(
            p,
        ).contains("You may read and nothing else: you read", "by running commands — cat, rg, git log, git diff — in repositories mounted read-only")
        assertThat(p).contains("Do not try to change a file, commit or push, and do not write to GitHub or Jira.")
        assertThat(p).doesNotContain("you cannot run commands")
        assertThat(p.substringAfter("THE TICKET")).describedAs("the rest is the same prompt").isEqualTo(prompt().substringAfter("THE TICKET"))
    }

    @Test
    fun `the rules are the user's - facts not how-to, product words, an empty list for nothing`() {
        val p = prompt()

        assertThat(p).contains("never HOW to test it", "No class, file, method, table or field names", "no links")
        assertThat(p).contains("Nothing to say: an empty list.", "the field then says \"None\"")
    }

    @Test
    fun `the item limits are the composer's`() {
        val p = prompt()

        assertThat(p).contains("whatToTestOnTopOfTheTicket — 0-${JiraHandoverComposer.MAX_TEST_ITEMS} items")
        assertThat(p).contains("whatElseCouldBeAffected — 0-${JiraHandoverComposer.MAX_AFFECTED_ITEMS} items")
        assertThat(p).contains("migrationConfig — 0-${JiraHandoverComposer.MAX_MIGRATION_ITEMS} items")
    }

    /** The shape the prompt shows is the one the parser reads — the same three keys. */
    @Test
    fun `the answer the prompt asks for is the one the portal reads`() {
        val example = prompt().lines().first { it.startsWith("{\"whatToTestOnTopOfTheTicket\"") }

        val answer = JiraHandoverComposer.parseAnswer(example, ObjectMapper())

        assertThat(answer.whatToTestOnTopOfTheTicket).containsExactly("...")
        assertThat(answer.whatElseCouldBeAffected).containsExactly("...")
        assertThat(answer.migrationConfig.single().repo).isEqualTo("...")
    }

    /** A field Settings has switched off is neither asked for nor explained: its list would only be thrown away. */
    @Test
    fun `only the lists of the fields being written are asked for`() {
        val migrationOnly = prompt(fields = HandoverFields(mapOf(HandoverField.MIGRATION_CONFIG to "customfield_10003")))
        val notesOnly = prompt(fields = HandoverFields(mapOf(HandoverField.QA_NOTES to "customfield_10002")))

        assertThat(migrationOnly).contains("the Jira field Migration config,", "{\"migrationConfig\": [{\"repo\": \"...\", \"change\": \"...\"}]}")
        assertThat(migrationOnly).doesNotContain("whatToTestOnTopOfTheTicket", "whatElseCouldBeAffected")
        assertThat(notesOnly).contains("the Jira field Notes for QA,", "whatToTestOnTopOfTheTicket — 0-")
        assertThat(notesOnly).doesNotContain("migrationConfig")
        assertThat(prompt()).contains("the Jira fields Notes for QA and Migration config,")
    }

    /** A task that closes after review skips QA: the hand-over is the release's, read by whoever deploys it, and QA is not named as its reader. */
    @Test
    fun `a task that skips QA is told so, and its release hand-over asks for Migration config alone`() {
        val migrationOnly = HandoverFields(mapOf(HandoverField.MIGRATION_CONFIG to "customfield_10003"))

        val p = prompt(fields = migrationOnly, qaFollows = false)
        val byShell = prompt(fields = migrationOnly, qaFollows = false, readsByShell = true)

        assertThat(p).startsWith("You are writing the release hand-over for ACME-1310: what goes into the Jira field Migration config,")
        assertThat(p).contains("read by the person deploying the release. This change skips QA: it is released after this review. You can read files")
        assertThat(byShell).contains("This change skips QA: it is released after this review. You may read and nothing else")
        assertThat(p).doesNotContain("QA engineer", "QA hand-over", "whatToTestOnTopOfTheTicket")
        assertThat(prompt()).startsWith("You are writing the QA hand-over for ACME-1310")
    }

    @Test
    fun `an unreadable ticket and a cut diff are said, and a long document is cut`() {
        val p = prompt(jiraContext = null, repos = listOf(repo(mapOf("review.md" to "x".repeat(9_000))).copy(diffTruncated = true)))

        assertThat(p).contains("The portal could not read the issue from Jira")
        assertThat(p).contains("Change: core.diff (cut short — the rest of the change is in the code)")
        assertThat(p).contains("[… cut at 8000 characters]")
    }

    /** IMPLEMENT keeps the developer's own record of migrations; the notes for QA are the hand-over's now. */
    @Test
    fun `the IMPLEMENT document no longer asks for notes for QA`() {
        val implement =
            PhasePromptBuilder.buildPrompt(
                task =
                    DeliveryTask(issueKey = "ACME-1", summary = "s", phase = DeliveryPhase.IMPLEMENT).apply {
                        phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW"
                    },
                target = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "core", branch = "ACME-1-AI-x"),
                commitDocuments = true,
            )

        assertThat(implement).contains("# Migration/Config changes", "Write exactly \"None\" if there are none.")
        assertThat(implement).doesNotContain("# Notes for QA", "What you need to test it:", "copied onto the Jira issue")
    }
}
