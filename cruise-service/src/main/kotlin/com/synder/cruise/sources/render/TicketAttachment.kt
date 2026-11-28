package com.synder.cruise.sources.render

import com.fasterxml.jackson.databind.JsonNode

/** One attachment of the issue: Jira's record, and where the snapshot saved it — or why it did not. */
data class TicketAttachment(
    val meta: JsonNode,
    val path: String?,
    val problem: String?,
)
