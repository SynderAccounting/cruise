package com.synder.cruise.delivery.dto

data class SyncResult(
    val created: Int,
    val skipped: Int,
    /** Matched the search but is not the pipeline's to own — see DeliveryJiraSyncService.exclusionReason. */
    val excluded: Int = 0,
    val total: Int,
    /** What the search actually looked for — without it, "0 in Jira" gives the operator nothing to act on. */
    val projectKey: String,
    val readyStatus: String,
    /** The label the search required (delivery.jira-sync-label), null when no label filter is set. */
    val syncLabel: String? = null,
    /** Issues that turned out to be a GitHub task's work and were linked to it instead of becoming tasks. */
    val linked: Int = 0,
    /** What the sync left for a person: an issue several tasks claim. */
    val warnings: List<String> = emptyList(),
)
