package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.config.HandoverFields
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverState
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.integration.jira.JiraClient
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/**
 * Which hand-over fields are written and which stay as a person wrote them: an empty field or Cruise's own last text is written
 * — whitespace aside — anything else is kept, text filled in by hand included; a field Cruise has no text for is not read.
 */
class HandoverFieldKeeperTest {
    private val jira = mock(JiraClient::class.java)
    private val handovers = mock(JiraHandoverRepository::class.java)
    private val keeper = HandoverFieldKeeper(jira, handovers)
    private val taskId = UUID.randomUUID()
    private val fields = HandoverFields(mapOf(HandoverField.QA_NOTES to NOTES, HandoverField.MIGRATION_CONFIG to MIGRATION))

    @Test
    fun `an empty field and one still holding Cruise's last text are written, a person's text is kept`() {
        given(attempt(notes = "What to test:\n- the export", migration = "None"))
        `when`(jira.getContextFields("ACM-1", listOf(NOTES, MIGRATION)))
            .thenReturn(mapOf(NOTES to "What to test:  - the export ", MIGRATION to "Run the group backfill first"))

        val decision = keeper.decide(taskId, "ACM-1", fields, JiraHandoverTexts(notes = "New notes", migration = "New column"))

        assertThat(decision.kept).containsExactly(HandoverField.MIGRATION_CONFIG)
        assertThat(decision.values).isEqualTo(mapOf(NOTES to JiraClient.adfDocMultiline("New notes")))

        `when`(jira.getContextFields("ACM-1", listOf(NOTES, MIGRATION))).thenReturn(emptyMap())
        val empty = keeper.decide(taskId, "ACM-1", fields, JiraHandoverTexts(notes = "New notes", migration = "New column"))
        assertThat(empty.kept).isEmpty()
        assertThat(empty.values.keys).containsExactlyInAnyOrder(NOTES, MIGRATION)
    }

    @Test
    fun `text filled in by hand counts as a person's, and a kept text is never what Cruise wrote`() {
        val byHand = attempt(notes = "Mine", migration = "Mine too", by = "kate@acme.example${JiraHandoverService.BY_HAND}")
        val kept = attempt(notes = null, migration = "Cruise's, kept").apply { migrationConfigKept = true }
        given(byHand, kept)
        `when`(jira.getContextFields("ACM-2", listOf(NOTES, MIGRATION))).thenReturn(mapOf(NOTES to "Mine", MIGRATION to "Cruise's, kept"))

        val decision = keeper.decide(taskId, "ACM-2", fields, JiraHandoverTexts(notes = "New notes", migration = "New column"))

        assertThat(decision.kept).containsExactlyInAnyOrder(HandoverField.QA_NOTES, HandoverField.MIGRATION_CONFIG)
        assertThat(decision.values).isEmpty()
    }

    @Test
    fun `a field Cruise has no text for is not read, and with no text at all nothing is`() {
        given()
        `when`(jira.getContextFields("ACM-3", listOf(NOTES))).thenReturn(emptyMap())

        keeper.decide(taskId, "ACM-3", fields, JiraHandoverTexts(notes = "Notes", migration = null))
        verify(jira).getContextFields("ACM-3", listOf(NOTES))

        val nothing = keeper.decide(taskId, "ACM-3", fields, JiraHandoverTexts(notes = null, migration = null))
        assertThat(nothing.values).isEmpty()
        assertThat(nothing.kept).isEmpty()
    }

    private fun given(vararg attempts: JiraHandover) {
        `when`(handovers.findByTaskIdAndStateOrderByStartedAtDesc(taskId, JiraHandoverState.WRITTEN)).thenReturn(attempts.toList())
    }

    private fun attempt(
        notes: String?,
        migration: String?,
        by: String = JiraHandoverService.LOCAL,
    ) = JiraHandover(taskId, DeliveryPhase.REVIEW, JiraHandoverTrigger.APPROVE, "kate@acme.example").apply { written(notes, migration, by) }

    private companion object {
        const val NOTES = "customfield_10009"
        const val MIGRATION = "customfield_10008"
    }
}
