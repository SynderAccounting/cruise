package com.synder.cruise.delivery.dto

import java.time.Instant

/**
 * An agent's skills as Settings → Agents shows them: when it last said what it has ([reportedAt], null until it did) and the
 * [engine] id it runs on, how many distinct usable skills the project gives the phases it serves ([used]), and per such
 * phase the ones it did not report ([missing]; none until it reports).
 */
data class AgentSkillsInfo(
    val reportedAt: Instant?,
    val engine: String?,
    val used: Int,
    val missing: List<MissingSkills>,
)
