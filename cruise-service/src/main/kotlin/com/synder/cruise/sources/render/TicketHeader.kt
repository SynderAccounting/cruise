package com.synder.cruise.sources.render

import java.time.Instant

/** Where a ticket.md came from: which snapshot, when, and where its links point. */
data class TicketHeader(
    val snapshot: Int,
    val collectedAt: Instant,
    /** Jira's browse base, `https://x.atlassian.net/browse`. */
    val browseUrl: String,
    /** The task's card on the portal, under its project's address; null when FRONTEND_URL is not set, and the Cruise row is left out. */
    val taskUrl: String?,
)
