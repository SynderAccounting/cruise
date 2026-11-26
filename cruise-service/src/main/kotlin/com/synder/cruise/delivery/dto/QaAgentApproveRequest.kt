package com.synder.cruise.delivery.dto

/** A QA person's Approve of a QA phase, relayed by the QA agent: who decided. */
data class QaAgentApproveRequest(
    /** The email of the QA person who decided; required (400 without it). */
    val approvedBy: String? = null,
)
