package com.synder.cruise.delivery.dto

/** One change the release needs, and the repository it is in (named in the field when the task has several). */
data class JiraHandoverMigration(
    val repo: String? = null,
    val change: String = "",
)
