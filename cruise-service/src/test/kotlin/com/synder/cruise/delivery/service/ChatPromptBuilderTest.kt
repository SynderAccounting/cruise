package com.synder.cruise.delivery.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatPromptBuilderTest {
    @Test
    fun `preamble states read-only, lists repos, and points at the docs dir`() {
        val preamble =
            ChatPromptBuilder.buildContextPreamble(
                issueKey = "ACME-42",
                summary = "Add CSV export",
                phase = "PLAN",
                repos = listOf("backend", "web"),
            )

        assertTrue(preamble.contains("read-only", ignoreCase = true), "must declare read-only")
        assertTrue(preamble.contains("web"), "must list every repo")
        assertTrue(preamble.contains("ACME-42"), "must include the issue key")
        assertTrue(preamble.contains("docs/ACME-42"), "must point at the docs dir for prior phase outputs")
        assertTrue(preamble.contains("PLAN"), "must mention the current phase")
    }

    @Test
    fun `standalone preamble omits issue-specific lines but stays read-only`() {
        val preamble =
            ChatPromptBuilder.buildContextPreamble(
                issueKey = null,
                summary = null,
                phase = null,
                repos = listOf("backend"),
            )

        assertTrue(preamble.contains("read-only", ignoreCase = true))
        assertTrue(preamble.contains("backend"))
    }

    @Test
    fun `edit-mode preamble grants write access to the primary repo and forbids shell`() {
        val preamble =
            ChatPromptBuilder.buildContextPreamble(
                issueKey = "ACME-42",
                summary = "Tweak CLAUDE.md",
                phase = "PLAN",
                repos = listOf("backend", "web"),
                editMode = true,
                primaryRepo = "backend",
            )

        assertTrue(preamble.contains("EDIT MODE"), "must announce edit mode")
        assertTrue(preamble.contains("Edit/Write"), "must grant the write tools")
        assertTrue(preamble.contains("'backend'"), "must scope writes to the primary repo")
        assertTrue(preamble.contains("no Bash", ignoreCase = true), "must forbid shell")
        assertFalse(preamble.contains("READ-ONLY access"), "must not tell the agent it is read-only")
    }

    private fun jira() =
        JiraContext(
            description = "As a user I want refunds in the Amazon report",
            acceptanceCriteria = null,
            issueType = "Task",
            affectedProducts = null,
            priority = null,
            comments =
                listOf(
                    com.synder.cruise.integration.jira.JiraComment(
                        author = "Anna (QA)",
                        created = java.time.Instant.parse("2026-08-01T09:30:00Z"),
                        text = "Exclude refunds from the total",
                    ),
                ),
            sourceNotes = listOf("Description: 44 characters, complete.", "Comments: 1 read, complete."),
        )

    /** The agent has no Jira of its own, so a chat on a task knew only its key and title. */
    @Test
    fun `a task chat is given the ticket body and its discussion`() {
        val preamble =
            ChatPromptBuilder.buildContextPreamble(
                issueKey = "ACME-42",
                summary = "Add CSV export",
                phase = "PLAN",
                repos = listOf("backend"),
                jira = jira(),
            )

        assertTrue(preamble.contains("As a user I want refunds in the Amazon report"), "the description reaches the chat")
        assertTrue(preamble.contains("Exclude refunds from the total"), "so does the discussion")
        assertTrue(preamble.contains("Anna (QA)"), "with who said it")
        assertTrue(preamble.contains("Comments: 1 read, complete."), "and a plain account of what was read")
    }

    /** Same anti-guessing rule as the phases: silence must not pass for an empty ticket. */
    @Test
    fun `a chat told nothing about Jira makes no claim about it`() {
        val preamble =
            ChatPromptBuilder.buildContextPreamble(
                issueKey = "ACME-42",
                summary = "Add CSV export",
                phase = "PLAN",
                repos = listOf("backend"),
                jira = null,
            )

        assertFalse(preamble.contains("DESCRIPTION"), "no Jira block at all")
        assertFalse(preamble.contains("JIRA COMMENTS"))
    }

    private fun comment(
        text: String,
        at: String,
    ) = com.synder.cruise.integration.jira.JiraComment(
        author = "Anna (QA)",
        created = java.time.Instant.parse(at),
        text = text,
    )

    /**
     * The preamble reaches the agent on the first turn only — afterwards the CLI session is resumed and the
     * message is just what the operator typed. Without a delta, a comment posted mid-conversation would never
     * arrive, however often the portal re-read Jira.
     */
    @Test
    fun `a resumed turn is told only the comments posted since its last reply`() {
        val jira =
            jira().copy(
                comments =
                    listOf(
                        comment("Exclude refunds from the total", "2026-08-01T09:30:00Z"),
                        comment("Also drop test companies", "2026-08-02T15:00:00Z"),
                    ),
            )

        val update = ChatPromptBuilder.buildTicketUpdate(jira, since = java.time.Instant.parse("2026-08-02T10:00:00Z"))

        assertTrue(update.contains("Also drop test companies"), "the new comment is passed on")
        assertFalse(update.contains("Exclude refunds"), "what it was already told is not repeated")
    }

    @Test
    fun `a resumed turn with nothing new on the ticket gets no update`() {
        val update = ChatPromptBuilder.buildTicketUpdate(jira(), since = java.time.Instant.parse("2026-08-05T00:00:00Z"))

        assertTrue(update.isEmpty(), "no new comments, nothing to say")
    }

    @Test
    fun `a first turn has no update to make — the preamble already carries the ticket`() {
        assertTrue(ChatPromptBuilder.buildTicketUpdate(jira(), since = null).isEmpty())
    }

    @Test
    fun `a fresh session is handed the preamble, a resumed one only the update`() {
        val fresh =
            ChatPromptBuilder.composeTurnMessage(
                resume = false,
                contextPreamble = "PREAMBLE",
                ticketUpdate = "UPDATE",
                userContent = "hi",
            )
        val resumed =
            ChatPromptBuilder.composeTurnMessage(
                resume = true,
                contextPreamble = "PREAMBLE",
                ticketUpdate = "UPDATE",
                userContent = "hi",
            )
        val resumedQuiet =
            ChatPromptBuilder.composeTurnMessage(
                resume = true,
                contextPreamble = "PREAMBLE",
                ticketUpdate = "",
                userContent = "hi",
            )

        assertTrue(fresh.startsWith("PREAMBLE") && fresh.endsWith("hi"))
        assertFalse(fresh.contains("UPDATE"), "the preamble already has the ticket in it")
        assertTrue(resumed.startsWith("UPDATE") && resumed.endsWith("hi"))
        assertFalse(resumed.contains("PREAMBLE"), "the session already has the preamble")
        assertEquals("hi", resumedQuiet)
    }

    /**
     * Codex's and Gemini's CLI keeps no conversation: every turn is handed all of it — the preamble, what was said, and the
     * new message, told apart — and told how it reads here.
     */
    @Test
    fun `a turn that carries the conversation holds the preamble, what was said so far and the new message`() {
        val prompt =
            ChatPromptBuilder.composeWholeConversation(
                "PREAMBLE",
                listOf(true to "Where are refunds netted?", false to "In SettlementReport.", true to "  "),
                "And partial ones?",
            )

        assertEquals(
            """
            PREAMBLE

            You read and search by running commands — cat, rg, git log, git diff. The repositories are mounted read-only: a write fails, and nothing here can commit or push. Do not try to change a file; say what you would change.

            You keep no memory between messages. THE CONVERSATION SO FAR is below, then THE NEW MESSAGE, which is the one to answer.

            THE CONVERSATION SO FAR:
            [USER]
            Where are refunds netted?

            [YOU]
            In SettlementReport.

            THE NEW MESSAGE:
            And partial ones?
            """.trimIndent(),
            prompt,
        )
    }

    @Test
    fun `a first message has no conversation before it`() {
        val prompt = ChatPromptBuilder.composeWholeConversation("PREAMBLE", emptyList(), "Where are refunds netted?")

        assertTrue(prompt.endsWith("THE MESSAGE TO ANSWER:\nWhere are refunds netted?"), prompt)
        assertFalse(prompt.contains("THE CONVERSATION SO FAR"), prompt)
        assertTrue(prompt.startsWith("PREAMBLE\n\nYou read and search by running commands"), prompt)
    }

    /** A long conversation is handed by its newest part: whole messages, the cut one by its end, and a count of the rest. */
    @Test
    fun `a conversation over the budget keeps its newest messages and says how many were left out`() {
        val long = "x".repeat(ChatPromptBuilder.HISTORY_BUDGET - 10)
        val prompt =
            ChatPromptBuilder.composeWholeConversation(
                null,
                listOf(true to "the oldest question", false to "an old answer that ends HERE", true to long),
                "the new one",
            )

        assertTrue(prompt.contains("its 1 oldest message left out"), prompt.take(400))
        assertFalse(prompt.contains("the oldest question"))
        assertTrue(prompt.contains("[YOU]\n[…] ends HERE"), prompt.take(600))
        assertTrue(prompt.contains("[USER]\n$long"))
        assertTrue(prompt.endsWith("THE NEW MESSAGE:\nthe new one"))
    }
}
