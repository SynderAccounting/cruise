package com.synder.cruise.delivery.github.webhook.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** GitHub's return as the settings page posts it: the connection's `state` and the code. */
data class CompleteGitHubAppConnectRequest(
    @field:NotBlank
    @field:Size(max = 300)
    val state: String = "",
    @field:NotBlank
    @field:Size(max = 1000)
    val code: String = "",
)
