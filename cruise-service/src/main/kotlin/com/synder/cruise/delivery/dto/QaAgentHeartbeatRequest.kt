package com.synder.cruise.delivery.dto

/**
 * A QA agent's heartbeat: the [phase] it is working on — required, as a log chunk's is — and a short status, [note], the
 * card shows next to the agent.
 */
data class QaAgentHeartbeatRequest(
    val phase: String? = null,
    val note: String? = null,
)
