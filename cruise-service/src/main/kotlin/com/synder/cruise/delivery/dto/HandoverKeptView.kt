package com.synder.cruise.delivery.dto

/**
 * A QA hand-over field left as a person wrote it on the Jira issue: which one ([field], `QA_NOTES` or `MIGRATION_CONFIG`, and
 * its [label]) and Cruise's own [text] for it, which Replace in Jira writes over the person's.
 */
data class HandoverKeptView(
    val field: String,
    val label: String,
    val text: String,
)
