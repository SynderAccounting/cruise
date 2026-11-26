package com.synder.cruise.delivery.dto

import java.time.Instant

data class AgentLeasePayload(
    val claimToken: String,
    val expiresAt: Instant,
    val heartbeatSeconds: Int,
)
