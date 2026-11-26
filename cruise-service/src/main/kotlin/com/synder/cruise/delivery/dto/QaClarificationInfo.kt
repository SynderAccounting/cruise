package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.time.Instant

/** One question a QA agent asked on the task and, once a person answered on the Jira issue, what they said. */
data class QaClarificationInfo(
    val round: Int,
    val phase: DeliveryPhase,
    val question: String,
    val askedAt: Instant,
    /**
     * The question reached the Jira issue. False when Jira refused it — then nobody was notified, and an
     * unanswered round may simply mean people never saw it.
     */
    val questionPosted: Boolean,
    val answeredAt: Instant?,
    val answeredBy: String?,
    /** The human comments newer than the question, as the sync captured them. Empty while unanswered. */
    val comments: List<QaClarificationCommentInfo>,
)
