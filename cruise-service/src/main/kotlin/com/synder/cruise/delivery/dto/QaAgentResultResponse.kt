package com.synder.cruise.delivery.dto

/** What the portal did with the report — so the agent's own log can say whether it closed the task. */
data class QaAgentResultResponse(
    /**
     * What the portal recorded — `NEED_HUMAN` when a `NEED_CLARIFICATION` past the round limit was turned into
     * a hand-over; read `handedOver`.
     */
    val resolution: String,
    /**
     * The report was filed — in the document store when one is configured, otherwise in the task's
     * working copy. Never "committed": a QA report is not part of the change under review.
     */
    val documentSaved: Boolean,
    val taskClosed: Boolean,
    val mode: String,
    /** This report handed the task to people: a NEED_HUMAN, or a question past the round limit. */
    val handedOver: Boolean = false,
    /** The question reached the Jira issue as a comment. False when Jira refused — the question is still on the card. */
    val questionPosted: Boolean = false,
    /** The round this question opened; null for every other verdict. */
    val clarificationRound: Int? = null,
)
