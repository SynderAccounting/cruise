package com.synder.cruise.sources

/**
 * The custom fields the portal reads, by what it uses each one for. Every Jira numbers its own; an empty id is a field this
 * Jira does not have, which an issue is not read with ([com.synder.cruise.integration.jira.JiraClient]).
 */
data class JiraFieldIds(
    /** The issue's QA people. */
    val qa: String,
    val score: String,
    /** Jira's Flagged field: an impediment on the issue. */
    val flagged: String,
    val affectedProducts: String,
    /** The repositories a task is created with. */
    val affectedProjects: String,
    /** The QA environment a ticket names. */
    val testServer: String,
    val teamEffort: String,
    val migrationConfig: String,
) {
    internal fun toJson(): Map<String, Any> =
        linkedMapOf(
            "qa" to qa,
            "score" to score,
            "flagged" to flagged,
            "affectedProducts" to affectedProducts,
            "affectedProjects" to affectedProjects,
            "testServer" to testServer,
            "teamEffort" to teamEffort,
            "migrationConfig" to migrationConfig,
        )
}
