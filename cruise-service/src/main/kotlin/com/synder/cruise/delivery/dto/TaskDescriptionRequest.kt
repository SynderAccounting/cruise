package com.synder.cruise.delivery.dto

import jakarta.validation.constraints.Size

/** A task made in Cruise gets its text edited by hand; a Jira task's text is edited in Jira. */
data class TaskDescriptionRequest(
    @field:Size(max = 50_000, message = "A description of 50,000 characters at most")
    val description: String? = null,
)
