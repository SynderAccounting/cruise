package com.synder.cruise.security.dto

/**
 * An organization without local sessions: its first project's active agents serve every phase it runs on them — REVIEW by
 * one that serves IMPLEMENT too.
 */
data class AgentsStep(
    override val missing: List<String>,
    override val counted: Boolean = true,
) : ChecklistStep {
    override val id = "agents"
    override val done: Boolean get() = missing.isEmpty()
}
