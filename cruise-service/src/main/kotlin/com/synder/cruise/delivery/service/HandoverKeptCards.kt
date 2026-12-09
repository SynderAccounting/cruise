package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverState
import com.synder.cruise.delivery.dto.HandoverKeptView
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * The hand-over fields each card of a list shows as left on the issue as a person wrote them ([HandoverFieldKeeper]): those of
 * the task's latest attempt, when it wrote and kept some — read in one statement for the whole list. A newer attempt decides
 * again; Replace in Jira or Keep as it is ([HandoverKeptService]) ends what a card shows.
 */
@Component
class HandoverKeptCards(
    private val handovers: JiraHandoverRepository,
) {
    /** The kept fields of each of [tasks] that has some, by task id. */
    fun of(tasks: List<DeliveryTask>): Map<UUID, List<HandoverKeptView>> {
        val ids = tasks.mapNotNull { it.id }
        if (ids.isEmpty()) return emptyMap()
        return handovers
            .findLatestByTaskIdIn(ids)
            .mapNotNull { attempt -> keptOf(attempt).takeIf { it.isNotEmpty() }?.let { attempt.taskId to it } }
            .toMap()
    }

    companion object {
        /** What [attempt] kept for the card: nothing unless it wrote its fields. */
        fun keptOf(attempt: JiraHandover): List<HandoverKeptView> {
            if (attempt.state != JiraHandoverState.WRITTEN) return emptyList()
            return listOfNotNull(
                attempt.qaNotes?.takeIf { attempt.qaNotesKept }?.let { view(HandoverField.QA_NOTES, it) },
                attempt.migrationConfig?.takeIf { attempt.migrationConfigKept }?.let { view(HandoverField.MIGRATION_CONFIG, it) },
            )
        }

        private fun view(
            field: HandoverField,
            text: String,
        ) = HandoverKeptView(field.name, field.label, text)
    }
}
