package com.synder.cruise.sources

/**
 * The custom fields the portal reads, by what it uses each one for. Every Jira numbers its own; an empty id is a field this
 * Jira does not have, which an issue is not read with ([com.synder.cruise.integration.jira.JiraClient]).
 */
data class JiraFieldIds(
    /** The issue's QA people. */
    val qa: String,
    /** The issue's product owners; with none named, the reporter stands for them. */
    val po: String = "",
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
    /** The ids as a save stores them, in this order; a PO field none is named for is left out, as organizations made before it have it. */
    internal fun toJson(): Map<String, Any> =
        buildMap {
            put("qa", qa)
            if (po.isNotBlank()) put("po", po)
            put("score", score)
            put("flagged", flagged)
            put("affectedProducts", affectedProducts)
            put("affectedProjects", affectedProjects)
            put("testServer", testServer)
            put("teamEffort", teamEffort)
            put("migrationConfig", migrationConfig)
        }
}
