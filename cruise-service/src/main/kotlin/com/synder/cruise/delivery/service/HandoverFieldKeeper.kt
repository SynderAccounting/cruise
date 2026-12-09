package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.config.HandoverFields
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverState
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.integration.jira.JiraClient
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * Which QA hand-over fields Cruise writes and which it leaves as a person wrote them ([JiraHandoverService]). A field is
 * written when it is empty on the issue, or still holds exactly what Cruise's own hand-over wrote there last — compared as
 * plain text, whitespace aside, since Jira gives back the rich text Cruise sent. Anything else is a person's: left untouched,
 * with nothing appended, so a field another service reads holds Cruise's text or the person's, never a mix; Cruise's own text
 * is kept on the attempt for the card ([JiraHandover.migrationConfigKept]). Text filled in by hand is a person's too. A field
 * Cruise has no text for is not read. The issue is read once; a read that fails throws, as a write that fails does.
 */
@Component
class HandoverFieldKeeper(
    private val jiraClient: JiraClient,
    private val handovers: JiraHandoverRepository,
) {
    /** What to write — Jira's values by field id — and which fields to leave as they are. */
    data class Decision(
        val values: Map<String, Any>,
        val kept: Set<HandoverField>,
    )

    fun decide(
        taskId: UUID,
        issueKey: String,
        fields: HandoverFields,
        texts: JiraHandoverTexts,
    ): Decision {
        val ours =
            listOfNotNull(
                fields.ids[HandoverField.QA_NOTES]?.let { id -> texts.notes?.let { Ours(HandoverField.QA_NOTES, id, it) } },
                fields.ids[HandoverField.MIGRATION_CONFIG]?.let { id -> texts.migration?.let { Ours(HandoverField.MIGRATION_CONFIG, id, it) } },
            )
        if (ours.isEmpty()) return Decision(emptyMap(), emptySet())
        val onIssue = jiraClient.getContextFields(issueKey, ours.map { it.id })
        val lastWritten = lastWritten(taskId)
        val kept = ours.filter { field -> onIssue[field.id]?.let { !same(it, lastWritten[field.field]) } == true }.map { it.field }.toSet()
        val values = ours.filterNot { it.field in kept }.associate { it.id to JiraClient.adfDocMultiline(it.text) }
        return Decision(values, kept)
    }

    /** What Cruise's own hand-overs wrote last to each field of the task's issue: kept texts and texts filled in by hand are not. */
    private fun lastWritten(taskId: UUID): Map<HandoverField, String> {
        val own = handovers.findByTaskIdAndStateOrderByStartedAtDesc(taskId, JiraHandoverState.WRITTEN).filterNot(::byHand)
        return listOfNotNull(
            own.firstNotNullOfOrNull { attempt -> attempt.qaNotes?.takeUnless { attempt.qaNotesKept } }?.let { HandoverField.QA_NOTES to it },
            own
                .firstNotNullOfOrNull { attempt -> attempt.migrationConfig?.takeUnless { attempt.migrationConfigKept } }
                ?.let { HandoverField.MIGRATION_CONFIG to it },
        ).toMap()
    }

    private data class Ours(
        val field: HandoverField,
        val id: String,
        val text: String,
    )

    companion object {
        /** Whether [onIssue], a field's text as Jira gives it back, is [written] — whitespace aside. */
        internal fun same(
            onIssue: String,
            written: String?,
        ): Boolean = written != null && plain(onIssue) == plain(written)

        /** An attempt whose texts a person filled in by hand ([JiraHandoverService.writeByHand]). */
        internal fun byHand(attempt: JiraHandover): Boolean = attempt.workedBy?.endsWith(JiraHandoverService.BY_HAND) == true

        private val WHITESPACE = Regex("\\s+")

        private fun plain(text: String): String = text.replace(WHITESPACE, " ").trim()
    }
}
