package com.synder.cruise.delivery.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** Replace token: the organization's new Claude token and whose account it is. */
data class ReplaceClaudeSubscriptionRequest(
    @field:NotBlank
    @field:Size(max = 2000)
    val token: String,
    @field:NotBlank
    @field:Size(max = 200)
    val owner: String,
)
