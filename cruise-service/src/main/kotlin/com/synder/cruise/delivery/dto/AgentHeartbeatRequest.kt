package com.synder.cruise.delivery.dto

/** A heartbeat of a claimed run: its [claimToken], and — optional — what the agent has ([AgentSkillsReport]). */
data class AgentHeartbeatRequest(
    val claimToken: String,
    val skills: List<String?>? = null,
    val engine: String? = null,
) {
    /** What the heartbeat says the agent has. */
    fun report(): AgentSkillsReport = AgentSkillsReport(skills, engine)
}
