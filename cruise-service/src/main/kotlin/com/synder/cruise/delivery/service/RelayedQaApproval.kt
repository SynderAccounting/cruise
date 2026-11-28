package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase

/**
 * A QA person's Approve of a QA phase, pressed for them by the QA agent [agent] ([DeliveryService.approveQaRelayed]). The
 * QA gate asks about [approver]'s roles in place of the agent's, and what the approval leaves behind names them.
 */
data class RelayedQaApproval(
    val approver: QaApprover,
    val agent: String,
) {
    /** Who approved, as the done comment on the Jira issue says it. */
    val credit: String get() = "${approver.name} (${approver.email}) via QA agent $agent"

    /** The line the task's log opens the next phase with. */
    val logLine: String get() = "Approved by ${approver.name} (${approver.email}) through QA agent $agent"

    /** The audit row's summary — a row that is the person's own ([com.synder.cruise.audit.AuditNote.actingFor]). */
    fun auditSummary(
        phase: DeliveryPhase,
        issueKey: String,
    ): String = "Approved $phase of $issueKey for ${approver.name} (${approver.email}) through QA agent $agent"
}
