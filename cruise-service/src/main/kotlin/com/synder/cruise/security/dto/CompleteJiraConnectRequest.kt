package com.synder.cruise.security.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** Atlassian's return as the settings page posts it: the connection's `state` and the code. */
data class CompleteJiraConnectRequest(
    @field:NotBlank
    @field:Size(max = 300)
    val state: String = "",
    @field:NotBlank
    @field:Size(max = 4000)
    val code: String = "",
)
