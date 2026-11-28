package com.synder.cruise.delivery.dto

data class UpdateAgentRequest(
    val ownerEmail: String? = null,
    val phases: List<String>? = null,
    val status: String? = null,
)
