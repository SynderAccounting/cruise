package com.synder.cruise.sources.collector.service

/** What an agent — or a person on the card — asks the collector for: a [kind] of source, which one ([ref]), and why it matters ([reason]). */
data class SourceRequestBody(
    /** One of the kinds the index lists under `requests.kinds`: `jira`, `figma`, and those of the connectors that are on. */
    val kind: String? = null,
    /** What the kind's entry says: an issue key for `jira`, a link for `figma`. */
    val ref: String? = null,
    val reason: String? = null,
)
