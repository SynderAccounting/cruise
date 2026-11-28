package com.synder.cruise.delivery.engine

import org.springframework.stereotype.Component

/** Holds every available [AgentEngine] keyed by its stable id. Spring injects all engine beans. */
@Component
class AgentEngineRegistry(
    engines: List<AgentEngine>,
) {
    private val byId = engines.associateBy { it.id }

    fun byId(id: String?): AgentEngine? = id?.let { byId[it] }

    fun all(): List<AgentEngine> = byId.values.toList()
}
