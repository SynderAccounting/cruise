package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.time.Instant

/** A QA agent's question on the card: the round, what was asked, and whether and by whom it was answered. */
data class QaClarificationView(
    val round: Int,
    val phase: DeliveryPhase,
    val question: String,
    val askedAt: Instant,
    val answeredAt: Instant?,
    val answeredBy: String?,
    /** False when the question never reached the Jira issue — the card says so, since nobody will see it there. */
    val posted: Boolean,
)
