package com.synder.cruise.delivery.dto

/** The plaintext token appears here exactly once — on create and on regenerate. */
data class AgentCreatedResponse(
    val agent: AgentInfo,
    val token: String,
)
