package com.synder.cruise.delivery.dto

data class AnalystResultRequest(
    val claimToken: String,
    /** COMPLETED or FAILED. */
    val status: String,
    val documents: List<AgentDocument> = emptyList(),
    /** One line for the task's log — what the analysis concluded. */
    val summary: String? = null,
    val error: String? = null,
    val logTail: String? = null,
)
