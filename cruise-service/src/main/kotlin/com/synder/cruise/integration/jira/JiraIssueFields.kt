package com.synder.cruise.integration.jira

/**
 * An issue's fields as the settings inspector shows them, from `GET /issue/{key}?expand=names`.
 *
 * This replaced a create-meta read of a PROJECT's fields, which only ever showed what a project's
 * CREATE screen offers — the fields people actually hunt for (the "Technical details" tab and its
 * neighbours) are filled in after creation and were invisible there.
 */
data class JiraIssueFields(
    val key: String,
    val summary: String?,
    val fields: List<JiraIssueField>,
)
