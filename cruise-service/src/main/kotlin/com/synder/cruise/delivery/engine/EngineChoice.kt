package com.synder.cruise.delivery.engine

/** Resolved engine + model + auth for one session. */
data class EngineChoice(
    val engine: AgentEngine,
    val model: String?,
    val authMethod: AuthMethod,
)
