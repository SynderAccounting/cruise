package com.synder.cruise.delivery.dto

/** What the portal did with a terminal result — so the agent's own log can say what landed. */
data class AgentResultResponse(
    /** "core/implement.md" for each document that was filed, in the order sent. */
    val documentsSaved: List<String>,
    /** WAITING_APPROVAL on success, FAILED otherwise — what the card now shows. */
    val phaseStatus: String,
    /** Whether the autopilot moved the task on to the next phase — on a QA hand-over, whether the task moved on to QA. */
    val taskAdvanced: Boolean,
    /** On a QA hand-over: whether the fields landed in Jira, the issue's status then, and what was left out. */
    val handover: AgentHandoverOutcome? = null,
)
