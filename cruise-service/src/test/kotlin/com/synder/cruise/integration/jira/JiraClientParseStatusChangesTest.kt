package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.noAtlassian
import com.synder.cruise.integration.unguardedHttp
import com.synder.cruise.sources.canonicalSourceSettings
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/**
 * When an issue entered a status exists only in its changelog — the issue itself says where it is now,
 * not when it got there. The rework triage needs that time to know which comments explain the move, and
 * the name to say who to ask when nothing explains it.
 */
class JiraClientParseStatusChangesTest {
    private val mapper = ObjectMapper()
    private val client = JiraClient(Mockito.mock(CredentialResolver::class.java), mapper, unguardedHttp(), canonicalSourceSettings(), noAtlassian())

    private fun changelog(body: String) = mapper.readTree(body)

    @Test
    fun `status moves are read oldest first, with who made them`() {
        val json =
            changelog(
                """
                {"changelog":{"histories":[
                  {"created":"2026-08-19T10:00:00.000+0000","author":{"displayName":"Bot"},
                   "items":[{"field":"status","toString":"In Review"}]},
                  {"created":"2026-08-19T12:30:00.000+0000","author":{"displayName":"Jane QA"},
                   "items":[{"field":"status","toString":"Rework"}]}
                ]}}
                """,
            )

        val changes = client.parseStatusChanges(json)

        assertThat(changes.map { it.to }).containsExactly("In Review", "Rework")
        assertThat(changes.last().author).isEqualTo("Jane QA")
        assertThat(changes.last().at.toString()).startsWith("2026-08-19T12:30")
    }

    @Test
    fun `entries that are not status changes are ignored`() {
        // One history entry carries several field changes; only the status one is a transition.
        val json =
            changelog(
                """
                {"changelog":{"histories":[
                  {"created":"2026-08-19T10:00:00.000+0000","author":{"displayName":"Jane QA"},
                   "items":[{"field":"assignee","toString":"Kate"},{"field":"status","toString":"Rework"}]}
                ]}}
                """,
            )

        assertThat(client.parseStatusChanges(json).map { it.to }).containsExactly("Rework")
    }

    @Test
    fun `histories out of order are sorted, so the newest move is the last one`() {
        val json =
            changelog(
                """
                {"changelog":{"histories":[
                  {"created":"2026-08-19T15:00:00.000+0000","items":[{"field":"status","toString":"Rework"}]},
                  {"created":"2026-08-19T09:00:00.000+0000","items":[{"field":"status","toString":"Rework"}]}
                ]}}
                """,
            )

        val changes = client.parseStatusChanges(json)

        assertThat(changes).hasSize(2)
        assertThat(changes.last().at.toString()).startsWith("2026-08-19T15:00")
    }

    @Test
    fun `an issue that never moved has no changelog to read`() {
        assertThat(client.parseStatusChanges(changelog("""{"changelog":{"histories":[]}}"""))).isEmpty()
        assertThat(client.parseStatusChanges(changelog("""{"key":"ACME-1"}"""))).isEmpty()
    }

    @Test
    fun `a history with no timestamp is dropped rather than guessed at`() {
        val json = changelog("""{"changelog":{"histories":[{"items":[{"field":"status","toString":"Rework"}]}]}}""")

        assertThat(client.parseStatusChanges(json)).isEmpty()
    }
}
