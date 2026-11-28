package com.synder.cruise.delivery.dto

import java.time.Instant
import java.util.UUID

data class AgentExecutionStatus(
    val executionId: UUID,
    val state: String,
    val attempt: Int,
    val leaseExpiresAt: Instant?,
)
