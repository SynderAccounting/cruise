package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.dto.JiraHandoverAnswer
import com.synder.cruise.delivery.dto.JiraHandoverMigration
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * What the two Jira fields can say. The answer comes as lists; the headings, the order, the empty-section text and the
 * clean-up are the portal's, so neither a prompt nor an agent on an old brief can change the shape QA reads.
 */
class JiraHandoverComposerTest {
    private val mapper = ObjectMapper()

    private fun compose(
        test: List<String> = emptyList(),
        affected: List<String> = emptyList(),
        migration: List<JiraHandoverMigration> = emptyList(),
        multiRepo: Boolean = false,
    ) = JiraHandoverComposer.compose(JiraHandoverAnswer(test, affected, migration), multiRepo)

    // ── Notes for QA ─────────────────────────────────────────────────────────────

    @Test
    fun `both sections are always there, in their order, one line per item`() {
        val composed =
            compose(
                test = listOf("A refund with no reason gets the memo \"Refund\"", "A reason over 4,000 characters is cut"),
                affected = listOf("Memos of Shopify refunds, built by the same logic"),
            )

        assertThat(composed.qaNotes).isEqualTo(
            """
            What to test on top of the ticket:
            - A refund with no reason gets the memo "Refund"
            - A reason over 4,000 characters is cut

            What else could be affected:
            - Memos of Shopify refunds, built by the same logic
            """.trimIndent(),
        )
        assertThat(composed.dropped).isEmpty()
    }

    @Test
    fun `an empty section says Nothing to add, and no migrations say None`() {
        val composed = compose()

        assertThat(composed.qaNotes).isEqualTo(
            "What to test on top of the ticket:\nNothing to add.\n\nWhat else could be affected:\nNothing to add.",
        )
        assertThat(composed.migration).isEqualTo("None")
    }

    @Test
    fun `an item with code, a link, a path or a dev-tools step is dropped whole, and the reason is kept`() {
        val composed =
            compose(
                test =
                    listOf(
                        "Open DevTools and check the refunds request",
                        "Check that RefundMemoBuilder.kt handles a null reason",
                        "See https://github.com/acme-org/core/pull/7602",
                        "Run `syncRefunds` twice",
                        "A refund with no reason gets the memo \"Refund\"",
                    ),
            )

        assertThat(composed.qaNotes).startsWith("What to test on top of the ticket:\n- A refund with no reason gets the memo \"Refund\"\n\n")
        assertThat(composed.dropped).hasSize(4)
        assertThat(composed.dropped.joinToString("\n"))
            .contains("dev-tools", "a file name or path", "a link", "code")
    }

    /** Product names are prose: Node.js is not a file name, so it is not taken for one. */
    @Test
    fun `a product name that looks like a file stays`() {
        assertThat(compose(affected = listOf("The Node.js connector's retries")).qaNotes).contains("- The Node.js connector's retries")
    }

    @Test
    fun `an item that only says there is nothing is no item at all`() {
        val composed = compose(test = listOf("None"), affected = listOf("N/A", "Nothing to add."))

        assertThat(composed.qaNotes).isEqualTo(
            "What to test on top of the ticket:\nNothing to add.\n\nWhat else could be affected:\nNothing to add.",
        )
    }

    @Test
    fun `items are trimmed to one line, their own bullets dropped, and repeats kept once`() {
        val composed =
            compose(
                test =
                    listOf(
                        "- Pausing   keeps\nthe other integrations syncing",
                        "* pausing keeps the other integrations syncing",
                        "1. A second point",
                    ),
            )

        assertThat(composed.qaNotes).startsWith(
            "What to test on top of the ticket:\n- Pausing keeps the other integrations syncing\n- A second point\n\n",
        )
    }

    @Test
    fun `past the limit the last items go, and the log says so`() {
        val composed = compose(test = (1..8).map { "Point $it" }, affected = (1..6).map { "Area $it" })

        assertThat(composed.qaNotes.lines().count { it.startsWith("- Point") }).isEqualTo(6)
        assertThat(composed.qaNotes.lines().count { it.startsWith("- Area") }).isEqualTo(5)
        assertThat(composed.dropped).hasSize(3).allMatch { it.contains("over the limit") }
    }

    @Test
    fun `a runaway item is cut at a word, not dropped`() {
        val long = (1..80).joinToString(" ") { "word$it" }

        val line = compose(test = listOf(long)).qaNotes.lines()[1]

        assertThat(line.length).isLessThanOrEqualTo(JiraHandoverComposer.MAX_ITEM_CHARS + 2)
        assertThat(line).startsWith("- word1 word2").endsWith("…")
    }

    // ── Migration config ─────────────────────────────────────────────────────────

    @Test
    fun `a migration line names its repository only when the task has several`() {
        val items = listOf(JiraHandoverMigration("core", "DB migration adds the column sync_paused, default false"))

        assertThat(
            compose(migration = items, multiRepo = true).migration,
        ).isEqualTo("- core: DB migration adds the column sync_paused, default false")
        assertThat(compose(migration = items).migration).isEqualTo("- DB migration adds the column sync_paused, default false")
    }

    /** Losing a migration line would write "None" over a real migration: it is cleaned, never dropped for a name. */
    @Test
    fun `a migration line keeps its table and file names, losing only backticks and links`() {
        val composed =
            compose(
                migration =
                    listOf(
                        JiraHandoverMigration(
                            "core",
                            "Liquibase 055-jira-handover.xml adds `jira_handover_state` (see https://example.com/x)",
                        ),
                    ),
            )

        assertThat(composed.migration).isEqualTo("- Liquibase 055-jira-handover.xml adds jira_handover_state")
    }

    @Test
    fun `a migration list that only says there is nothing is None`() {
        val composed = compose(migration = listOf(JiraHandoverMigration("core", "No DB changes"), JiraHandoverMigration(null, "none.")))

        assertThat(composed.migration).isEqualTo("None")
    }

    // ── Reading a session's answer ───────────────────────────────────────────────

    @Test
    fun `a session's answer is read from plain JSON`() {
        val answer =
            JiraHandoverComposer.parseAnswer(
                """{"whatToTestOnTopOfTheTicket":["a"],"whatElseCouldBeAffected":[],"migrationConfig":[{"repo":"core","change":"x"}]}""",
                mapper,
            )

        assertThat(answer).isEqualTo(JiraHandoverAnswer(listOf("a"), emptyList(), listOf(JiraHandoverMigration("core", "x"))))
    }

    @Test
    fun `a session's answer is found inside a fence and around prose, and plain-string migrations are read too`() {
        val text =
            """
            Here is the hand-over.
            ```json
            {"whatToTestOnTopOfTheTicket": [], "whatElseCouldBeAffected": ["b"], "migrationConfig": ["New setting X"]}
            ```
            """.trimIndent()

        val answer = JiraHandoverComposer.parseAnswer(text, mapper)

        assertThat(answer.whatElseCouldBeAffected).containsExactly("b")
        assertThat(answer.migrationConfig).containsExactly(JiraHandoverMigration(null, "New setting X"))
    }

    @Test
    fun `an answer that is no JSON object, or none of the three lists, is refused with what came back`() {
        assertThatThrownBy { JiraHandoverComposer.parseAnswer("I could not read the pull request.", mapper) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("I could not read the pull request.")
        assertThatThrownBy { JiraHandoverComposer.parseAnswer("""{"answer":"ok"}""", mapper) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
