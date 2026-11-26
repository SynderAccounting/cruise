package com.synder.cruise.delivery.dto

/** Fill in by hand's texts, one per field the form had. A blank one says there is nothing to add. */
data class JiraHandoverByHandRequest(
    val qaNotes: String? = null,
    val migrationConfig: String? = null,
)
