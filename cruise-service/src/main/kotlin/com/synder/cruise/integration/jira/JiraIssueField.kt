package com.synder.cruise.integration.jira

data class JiraIssueField(
    val id: String,
    /** Jira's human label for the field, from the response's `names` block. */
    val name: String,
    val custom: Boolean,
    /** Whether this issue has anything in it — an empty field still exists and still has an id. */
    val hasValue: Boolean,
    /** The value flattened to text (ADF, options, users, arrays), truncated; null when empty. */
    val preview: String?,
)
