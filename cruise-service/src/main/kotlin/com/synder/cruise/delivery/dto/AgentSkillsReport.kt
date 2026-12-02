package com.synder.cruise.delivery.dto

/**
 * What an external agent says it has, on a claim or a heartbeat, both optional: the names of its [skills] — personal and
 * project skills by name, a plugin's as `plugin:skill` — and the [engine] id it runs on (`anthropic`, `openai`, `google`).
 * Either one alone is a report; neither, none.
 */
data class AgentSkillsReport(
    val skills: List<String?>? = null,
    val engine: String? = null,
)
