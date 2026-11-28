package com.synder.cruise.sources.collector

/** A link in a ticket that is a source: what kind it is, what loads it, which source it is, and where the ticket has it. */
data class TicketLink(
    val kind: String,
    /** What the loader is given: the issue key for `jira`, the link itself for `figma`. */
    val ref: String,
    /** One per source: `jira:ACME-2`, `figma:<file>:<node>` — a source linked twice is one. */
    val sourceId: String,
    /** The ticket.md section it was found in: "Description", "Comments", "Linked issues". */
    val where: String,
)
