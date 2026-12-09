package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.config.JiraHandoverSettings
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.exception.NotFoundException
import java.util.UUID
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * What a person decides about a hand-over field Cruise left as someone wrote it on the Jira issue ([HandoverFieldKeeper]):
 * Replace in Jira writes Cruise's own text over it, Keep as it is leaves it. Either ends what the card shows of it
 * ([HandoverKeptCards]) and says so in the task's log. Only the task's latest attempt counts: one decided again since is
 * not this field's any more, and the request is refused.
 */
@Service
class HandoverKeptService(
    private val tasks: DeliveryTaskRepository,
    private val handovers: JiraHandoverRepository,
    private val handoverSettings: JiraHandoverSettings,
    private val taskJiraStatusService: TaskJiraStatusService,
    private val jiraClient: JiraClient,
    private val taskLog: TaskLog,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    fun decide(
        taskId: UUID,
        field: HandoverField,
        replace: Boolean,
        person: String,
    ) {
        val task = tasks.findById(taskId).orElse(null) ?: throw NotFoundException("Delivery task not found: $taskId")
        val text = keptText(latest(taskId), field)
        if (replace) {
            val issueKey = taskJiraStatusService.jiraKeyOf(task) ?: throw IllegalStateException("${task.issueKey} has no Jira issue to write to")
            val id =
                handoverSettings.fields().ids[field]
                    ?: throw IllegalStateException("${field.label} is not a field the QA hand-over writes: see Settings → QA")
            jiraClient.updateFields(issueKey, mapOf(id to JiraClient.adfDocMultiline(text)))
        }
        transaction.executeWithoutResult {
            val attempt = latest(taskId)
            keptText(attempt, field)
            if (field == HandoverField.QA_NOTES) attempt.qaNotesKept = false else attempt.migrationConfigKept = false
            handovers.save(attempt)
        }
        val what = if (replace) "replaced on the issue with Cruise's version" else "kept as a person wrote it on the issue"
        taskLog.append(taskId, "\n[hand-over] ${field.label}: $what, by $person\n")
        AuditNote.set("${task.issueKey}: ${field.label} $what")
    }

    private fun latest(taskId: UUID): JiraHandover =
        handovers.findFirstByTaskIdOrderByStartedAtDesc(taskId) ?: throw IllegalStateException("The task has no QA hand-over")

    /** The text [attempt] kept for [field]; refused when it kept none — the card was out of date. */
    private fun keptText(
        attempt: JiraHandover,
        field: HandoverField,
    ): String =
        HandoverKeptCards.keptOf(attempt).firstOrNull { it.field == field.name }?.text
            ?: throw IllegalStateException("${field.label} is not waiting for a decision any more: refresh the task")
}
