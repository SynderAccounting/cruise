package com.synder.cruise.delivery.dto

data class AgentResultRequest(
    val claimToken: String,
    val status: String,
    val repos: List<AgentResultRepo> = emptyList(),
    /**
     * The run's phase document per repository — implement.md on IMPLEMENT, review.md on a review round. Read on
     * COMPLETED only, and filed wherever Settings keeps phase documents.
     */
    val documents: List<AgentDocument> = emptyList(),
    /** One line for the task's log — what the run concluded. */
    val summary: String? = null,
    val error: String? = null,
    val logTail: String? = null,
    /** A QA_HANDOVER's answer: the lists its work order names, which the Jira fields are composed from. Required on its COMPLETED result. */
    val handover: JiraHandoverAnswer? = null,
)
