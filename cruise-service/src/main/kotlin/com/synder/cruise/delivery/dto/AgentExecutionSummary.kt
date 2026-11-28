package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.ExecutionMode
import java.time.Instant
import java.util.UUID

data class AgentExecutionSummary(
    val executionId: UUID,
    val issueKey: String,
    val summary: String,
    val repos: List<String>,
    val attempt: Int,
    val createdAt: Instant?,
    /** INITIAL, REQUEST_CHANGES or FULL_REWORK — what the run asks of the work already there. */
    val mode: String = ExecutionMode.INITIAL.name,
)
