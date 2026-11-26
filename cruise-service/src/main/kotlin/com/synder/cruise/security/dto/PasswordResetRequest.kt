package com.synder.cruise.security.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** A new password, with the reset link's token that allows it. */
data class PasswordResetRequest(
    @field:NotBlank(message = "The link carries no token")
    @field:Size(max = 100, message = "The link's token is too long")
    val token: String,
    @field:Size(min = 12, max = 64, message = "At least 12 characters, at most 64")
    val password: String,
)
