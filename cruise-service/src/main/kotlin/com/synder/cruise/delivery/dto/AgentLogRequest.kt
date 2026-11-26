package com.synder.cruise.delivery.dto

data class AgentLogRequest(
    val claimToken: String,
    val seq: Long,
    val chunk: String,
)
