package com.synder.cruise.delivery.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** Set or replace key: the organization's new Anthropic API key. */
data class ReplaceClaudeApiKeyRequest(
    @field:NotBlank
    @field:Size(max = 2000)
    val key: String,
)
