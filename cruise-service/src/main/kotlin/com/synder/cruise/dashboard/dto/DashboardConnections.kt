package com.synder.cruise.dashboard.dto

import java.time.Instant

/** The connections' states for the Dashboard, checked at [checkedAt] — at most a minute before the page asked. */
data class DashboardConnections(
    /** Name → UP or DOWN, in display order. */
    val integrations: Map<String, String>,
    /**
     * Why an integration of [integrations] is DOWN, by its name, where its check could say: GitHub's for every member — a
     * token nobody set, one GitHub refuses, no answer —, any other's for a manager, as Test connection tells it.
     */
    val integrationProblems: Map<String, String>,
    val checkedAt: Instant,
)
