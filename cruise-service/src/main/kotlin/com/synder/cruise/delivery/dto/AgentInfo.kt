package com.synder.cruise.delivery.dto

import java.time.Instant
import java.util.UUID

data class AgentInfo(
    val id: UUID,
    val name: String,
    val ownerEmail: String,
    val phases: List<String>,
    val status: String,
    val lastSeenAt: Instant?,
    val createdAt: Instant?,
    /** What it says it has against what the project gives the phases it serves. */
    val skills: AgentSkillsInfo,
)
