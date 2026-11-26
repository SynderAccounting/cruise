package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase

/** What a relayed Approve did — the card's own Approve, credited to the person. */
data class QaAgentApproveResponse(
    /** The phase approved: the one named in the path. */
    val approved: DeliveryPhase,
    /** Where the task is now: its next QA phase, or DONE when that was its last. */
    val phase: DeliveryPhase,
    /** The approval closed the task — the phase approved was its last. */
    val taskClosed: Boolean,
    /** Who the approval is credited to, as their portal account has the email. */
    val approvedBy: String,
)
