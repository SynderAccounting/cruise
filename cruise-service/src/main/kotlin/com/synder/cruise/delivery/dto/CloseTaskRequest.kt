package com.synder.cruise.delivery.dto

import jakarta.validation.constraints.Size

/**
 * Body of POST /{id}/close. [moveJira] moves a Jira task's issue to the project's done status; [closePullRequests] closes the
 * task's open pull requests and deletes their branches; [reason] is required.
 */
data class CloseTaskRequest(
    val moveJira: Boolean = false,
    val closePullRequests: Boolean = false,
    @field:Size(max = 2000, message = "A reason of 2,000 characters at most")
    val reason: String? = null,
)
