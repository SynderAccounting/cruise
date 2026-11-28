package com.synder.cruise.delivery.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** Link… on a task's card: a GitHub issue (`org/repo#123` or its address) or a Jira issue key. */
data class LinkItemRequest(
    @field:NotBlank(message = "Name the GitHub issue or Jira issue to link")
    @field:Size(max = 200, message = "200 characters at most")
    val item: String,
)
