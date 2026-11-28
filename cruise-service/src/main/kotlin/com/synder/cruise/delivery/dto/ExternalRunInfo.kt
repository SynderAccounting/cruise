package com.synder.cruise.delivery.dto

/** The external run behind the card's chip: which phase, how far along, and whose it is. */
data class ExternalRunInfo(
    /** IMPLEMENT, or REVIEW_REWORK for a rework of review comments. */
    val kind: String,
    /** PENDING (nobody has taken it), CLAIMED (an agent is working), COMPLETED, FAILED, ABANDONED. */
    val state: String,
    /** The agent that claimed it; null while it is still queued. */
    val agent: String? = null,
    /** The agent it was assigned to, when a manager named one — null means whoever claims it first. */
    val requiredAgent: String? = null,
    val attempt: Int = 1,
    /** INITIAL, REQUEST_CHANGES or FULL_REWORK — what the run was asked to do with the work already there. */
    val mode: String = "INITIAL",
    /** A review round's origin — PR_COMMENTS, OPERATOR, BRIEF or CI; null for a phase run. */
    val source: String? = null,
)
