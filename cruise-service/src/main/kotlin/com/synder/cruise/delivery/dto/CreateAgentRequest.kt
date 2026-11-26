package com.synder.cruise.delivery.dto

data class CreateAgentRequest(
    val name: String,
    val ownerEmail: String,
    val phases: List<String>,
)
