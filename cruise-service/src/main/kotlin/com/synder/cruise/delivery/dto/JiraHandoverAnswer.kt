package com.synder.cruise.delivery.dto

/**
 * What a QA hand-over comes back with — an agent's `handover`, or a local session's last message. Lists, not text: the
 * portal composes the two Jira fields from them ([com.synder.cruise.delivery.service.JiraHandoverComposer]).
 */
data class JiraHandoverAnswer(
    /** Behaviour of the change the ticket does not already describe. */
    val whatToTestOnTopOfTheTicket: List<String> = emptyList(),
    /** Other features, screens, integrations, reports or jobs that use what changed. */
    val whatElseCouldBeAffected: List<String> = emptyList(),
    /** What the release needs: migrations, settings, environment variables, flags, manual steps. */
    val migrationConfig: List<JiraHandoverMigration> = emptyList(),
)
